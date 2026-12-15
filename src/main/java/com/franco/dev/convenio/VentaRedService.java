package com.franco.dev.convenio;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Red de convenios venta por venta (#746 F4 v2). Ver docs/convenios/contrato-venta.md.
 * <ul>
 * <li><b>Vendedora</b>: {@link #emitirPar} toma las ventas a crédito ya replicadas al central de clientes vinculados y
 * las encola (VENTA_CONVENIO) en la misma transacción que guarda su copia. El período lo fija esta copia, una sola vez,
 * bajo el lock de la fila del par que también toma el cierre: un período cerrado ya no recibe ventas (fuera de
 * término → primer mes abierto).</li>
 * <li><b>Empleadora</b>: guarda la copia recibida (VIGENTE o PENDIENTE_VINCULO) y opera los reclamos.</li>
 * </ul>
 * Cada mensaje de una venta lleva {@code version}; quien recibe descarta una versión menor o igual a la suya.
 */
@Service
public class VentaRedService {

    private static final Logger log = LoggerFactory.getLogger(VentaRedService.class);

    public static final String VENTA_CONVENIO = "VENTA_CONVENIO";
    public static final String VENTA_ANULADA = "VENTA_ANULADA";
    public static final String VENTA_CORREGIDA = "VENTA_CORREGIDA";
    public static final String RECLAMO_ABIERTO = "RECLAMO_ABIERTO";
    public static final String RECLAMO_RETIRADO = "RECLAMO_RETIRADO";
    public static final String RECLAMO_RECHAZADO = "RECLAMO_RECHAZADO";
    public static final String NO_DESCONTAR = "NO_DESCONTAR";
    public static final String LIMITE_ASIGNADO = "LIMITE_ASIGNADO";
    public static final Set<String> TIPOS_MENSAJE = Set.of(VENTA_CONVENIO, VENTA_ANULADA, VENTA_CORREGIDA, RECLAMO_ABIERTO,
            RECLAMO_RETIRADO, RECLAMO_RECHAZADO, NO_DESCONTAR, LIMITE_ASIGNADO, VentaRedDescuentos.DESCUENTO_APLICADO,
            VentaRedDescuentos.DESCUENTO_REVERTIDO);
    public static final Set<String> MOTIVOS_RECLAMO = Set.of("NO_RECONOCIDA", "MONTO", "NO_ES_FUNCIONARIO");

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final ObjectMapper objectMapper;
    private final VentaRedDescuentos descuentos;
    private final String rucPropio;

    public VentaRedService(JdbcTemplate jdbc, BandejaSalidaService bandeja, ObjectMapper objectMapper,
                           VentaRedDescuentos descuentos, @Value("${convenio.propio.ruc:}") String rucPropio) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.objectMapper = objectMapper;
        this.descuentos = descuentos;
        this.rucPropio = rucPropio;
    }

    // ---------------------------------------------------------------- vendedora: emisión

    /** Pares activos con inicio_red: los que emite el scheduler. */
    public List<Long> paresConRed() {
        return jdbc.queryForList("select id from convenio.empresa_par where activo and inicio_red is not null order by id", Long.class);
    }

    /**
     * Emite las ventas nuevas y las cancelaciones del par. Toma la fila del par con FOR UPDATE (el mismo lock que el
     * cierre del período). Devuelve cuántos mensajes encoló.
     */
    @Transactional
    public int emitirPar(Long par) {
        Map<String, Object> p = jdbc.queryForMap("select id, ruc, inicio_red from convenio.empresa_par where id = ? for update", par);
        int n = 0;
        List<Map<String, Object>> nuevas = jdbc.queryForList("select vc.id, vc.sucursal_id, vc.venta_id, vc.valor_total, vc.creado_en,"
                + " v.id as vinculo_id, v.id_remoto, v.tipo_doc, v.documento_canonico, v.nombre_remoto"
                + " from financiero.venta_credito vc join convenio.vinculo v on v.cliente_id = vc.cliente_id and v.empresa_par_id = ?"
                + " where vc.creado_en >= cast(? as date) and coalesce(cast(vc.estado as text), '') <> 'CANCELADO'"
                + "   and (v.estado = 'ACTIVO' or (v.estado = 'BAJA' and v.fecha_baja is not null and vc.creado_en <= v.fecha_baja))"
                + "   and not exists (select 1 from convenio.venta_red r where r.rol = 'VENDEDORA' and r.venta_credito_id = vc.id"
                + "     and r.sucursal_id = vc.sucursal_id)"
                + " order by vc.creado_en, vc.sucursal_id, vc.id limit 500", par, p.get("inicio_red"));
        for (Map<String, Object> vc : nuevas) {
            emitirVenta(par, String.valueOf(p.get("ruc")), vc);
            n++;
        }
        List<Map<String, Object>> canceladas = jdbc.queryForList("select r.id from convenio.venta_red r join financiero.venta_credito vc"
                + " on vc.id = r.venta_credito_id and vc.sucursal_id = r.sucursal_id where r.rol = 'VENDEDORA' and r.empresa_par_id = ?"
                + " and r.estado <> 'ANULADA' and cast(vc.estado as text) = 'CANCELADO'", par);
        for (Map<String, Object> c : canceladas) {
            anularVendedora(((Number) c.get("id")).longValue(), "venta cancelada", null);
            n++;
        }
        return n;
    }

    private void emitirVenta(Long par, String rucPar, Map<String, Object> vc) {
        OffsetDateTime fecha = ((Timestamp) vc.get("creado_en")).toLocalDateTime().atZone(VentaRedHash.ZONA).toOffsetDateTime();
        String periodo = VentaRedHash.periodoDe(fecha);
        boolean fuera = false;
        while (periodoCerrado(par, periodo)) {
            periodo = VentaRedHash.siguiente(periodo);
            fuera = true;
        }
        BigDecimal monto = new BigDecimal(String.valueOf(vc.get("valor_total"))).setScale(0, java.math.RoundingMode.HALF_UP);
        String uuid = UUID.randomUUID().toString();
        Long suc = ((Number) vc.get("sucursal_id")).longValue();
        String ventaOrigen = suc + "-" + vc.get("venta_id");
        String comprobante = String.valueOf(vc.get("venta_id"));
        String idRemoto = String.valueOf(vc.get("id_remoto"));
        String hash = VentaRedHash.venta(uuid, 1, rucPropio(), rucPar, idRemoto, str(vc.get("tipo_doc")),
                str(vc.get("documento_canonico")), str(vc.get("nombre_remoto")), ventaOrigen, comprobante, suc, fecha, periodo,
                fuera, "PYG", monto);
        Long id = jdbc.queryForObject("insert into convenio.venta_red (uuid, rol, empresa_par_id, vinculo_id, venta_credito_id, sucursal_id,"
                + " id_remoto_funcionario, tipo_doc, documento, nombre, venta_id_origen, numero_comprobante, fecha, periodo, fuera_termino,"
                + " monto_original, monto, estado, hash_sha256) values (cast(? as uuid), 'VENDEDORA', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                + " 'VIGENTE', ?) returning id", Long.class, uuid, par, vc.get("vinculo_id"), vc.get("id"), suc, idRemoto,
                vc.get("tipo_doc"), vc.get("documento_canonico"), vc.get("nombre_remoto"), ventaOrigen, comprobante, fecha, periodo,
                fuera, monto, monto, hash);
        evento(id, null, "VIGENTE", 1, "LOCAL", fuera ? "fuera de término → " + periodo : null, null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ventaUuid", uuid);
        m.put("version", 1);
        m.put("rucVendedora", rucPropio());
        m.put("rucEmpleadora", rucPar);
        m.put("idRemotoFuncionario", idRemoto);
        m.put("tipoDoc", vc.get("tipo_doc"));
        m.put("documentoCanonico", vc.get("documento_canonico"));
        m.put("nombre", vc.get("nombre_remoto"));
        m.put("ventaIdOrigen", ventaOrigen);
        m.put("numeroComprobante", comprobante);
        m.put("sucursalId", suc);
        m.put("fecha", VentaRedHash.fecha(fecha));
        m.put("periodo", periodo);
        m.put("fueraTermino", fuera);
        m.put("monedaIso", "PYG");
        m.put("monto", VentaRedHash.monto(monto));
        m.put("huella", hash);
        bandeja.encolar(par, VENTA_CONVENIO, m);
    }

    boolean periodoCerrado(Long par, String periodo) {
        Integer n = jdbc.queryForObject("select count(*) from convenio.periodo_cerrado where empresa_par_id = ? and periodo = ?",
                Integer.class, par, periodo);
        return n != null && n > 0;
    }

    // ---------------------------------------------------------------- acciones (GraphQL)

    /** Empleadora: reclamo sobre una venta VIGENTE o PENDIENTE_VINCULO. No revierte lo ya descontado. */
    @Transactional
    public Map<String, Object> reclamar(String uuid, String motivo, String nota, Long usuarioId) {
        if (!MOTIVOS_RECLAMO.contains(motivo)) throw new IllegalArgumentException("Motivo de reclamo no válido: " + motivo);
        Map<String, Object> v = bloquear(uuid, "EMPLEADORA");
        String e = estado(v);
        if (!"VIGENTE".equals(e) && !"PENDIENTE_VINCULO".equals(e))
            throw new IllegalArgumentException("Solo se reclama una venta vigente o sin vincular (está " + e + ")");
        int ver = cambiar(v, "EN_RECLAMO", e, motivo, nota, null, "LOCAL", usuarioId);
        enviar(v, RECLAMO_ABIERTO, ver, "motivo", motivo, "nota", nota);
        return buscar(uuid, "EMPLEADORA");
    }

    @Transactional
    public Map<String, Object> retirarReclamo(String uuid, Long usuarioId) {
        Map<String, Object> v = bloquear(uuid, "EMPLEADORA");
        if (!"EN_RECLAMO".equals(estado(v))) throw new IllegalArgumentException("La venta no está en reclamo");
        int ver = cambiar(v, previo(v), null, null, null, null, "LOCAL", usuarioId);
        enviar(v, RECLAMO_RETIRADO, ver);
        return buscar(uuid, "EMPLEADORA");
    }

    /** Empleadora: la empresa asume la venta; la deuda se mantiene y se repone el crédito sin descontarle al funcionario. */
    @Transactional
    public Map<String, Object> noDescontar(String uuid, String motivo, Long usuarioId) {
        Map<String, Object> v = bloquear(uuid, "EMPLEADORA");
        if (!"VIGENTE".equals(estado(v))) throw new IllegalArgumentException("Solo una venta vigente se marca «no descontar»");
        Integer desc = jdbc.queryForObject("select count(*) from convenio.venta_red_descuento where venta_red_id = ? and rol = 'EMPLEADORA'"
                + " and vigente and descontado_al_funcionario", Integer.class, v.get("id"));
        if (desc != null && desc > 0) throw new IllegalArgumentException("Ya descontada: reclamala");
        int ver = cambiar(v, "NO_DESCONTAR", null, null, motivo, null, "LOCAL", usuarioId);
        enviar(v, NO_DESCONTAR, ver, "motivo", motivo);
        descuentos.noDescontar(largo(v.get("id")), uuid, largo(v.get("empresa_par_id")), str(v.get("periodo")), (BigDecimal) v.get("monto"));
        return buscar(uuid, "EMPLEADORA");
    }

    /** Empleadora: vincula a mano una venta PENDIENTE_VINCULO con un funcionario propio adherido a ese par. */
    @Transactional
    public Map<String, Object> vincular(String uuid, Long funcionarioId, Long usuarioId) {
        Map<String, Object> v = bloquear(uuid, "EMPLEADORA");
        if (!"PENDIENTE_VINCULO".equals(estado(v))) throw new IllegalArgumentException("La venta no está pendiente de vínculo");
        if (!adherido(funcionarioId, largo(v.get("empresa_par_id"))))
            throw new IllegalArgumentException("Ese funcionario no tiene adhesión activa con esta empresa");
        jdbc.update("update convenio.venta_red set funcionario_id = ? where id = ?", funcionarioId, v.get("id"));
        cambiar(v, "VIGENTE", null, null, "vinculada a funcionario " + funcionarioId, null, "LOCAL", usuarioId);
        return buscar(uuid, "EMPLEADORA");
    }

    /** Vendedora: corrige el monto (versión nueva con su huella). */
    @Transactional
    public Map<String, Object> corregir(String uuid, BigDecimal montoNuevo, String motivo, Long usuarioId) {
        if (montoNuevo == null || montoNuevo.signum() <= 0) throw new IllegalArgumentException("El monto tiene que ser mayor a cero");
        if (motivo == null || motivo.trim().length() < 5) throw new IllegalArgumentException("Falta el motivo");
        Map<String, Object> v = bloquear(uuid, "VENDEDORA");
        String e = estado(v);
        if ("ANULADA".equals(e)) throw new IllegalArgumentException("La venta está anulada");
        BigDecimal m = montoNuevo.setScale(0, java.math.RoundingMode.UNNECESSARY);
        ajusteVendedora(v, m, motivo);
        jdbc.update("update convenio.venta_red set monto = ? where id = ?", m, v.get("id"));
        v.put("monto", m);
        String destino = "EN_RECLAMO".equals(e) ? previo(v) : e;
        int ver = cambiar(v, destino, null, null, "corregida: " + motivo, null, "LOCAL", usuarioId);
        String hash = huella(v, ver);
        jdbc.update("update convenio.venta_red set hash_sha256 = ? where id = ?", hash, v.get("id"));
        enviar(v, VENTA_CORREGIDA, ver, "montoNuevo", VentaRedHash.monto(m), "motivo", motivo, "huella", hash);
        return buscar(uuid, "VENDEDORA");
    }

    /** Vendedora: rechaza un reclamo con evidencia (ticket, firma). */
    @Transactional
    public Map<String, Object> rechazarReclamo(String uuid, String evidencia, Long usuarioId) {
        if (evidencia == null || evidencia.trim().length() < 5) throw new IllegalArgumentException("Falta la evidencia");
        Map<String, Object> v = bloquear(uuid, "VENDEDORA");
        if (!"EN_RECLAMO".equals(estado(v))) throw new IllegalArgumentException("La venta no está en reclamo");
        int ver = cambiar(v, previo(v), null, null, null, evidencia, "LOCAL", usuarioId);
        enviar(v, RECLAMO_RECHAZADO, ver, "evidencia", evidencia);
        return buscar(uuid, "VENDEDORA");
    }

    /** Vendedora: anula su copia (venta cancelada) y avisa. */
    @Transactional(propagation = Propagation.MANDATORY)
    void anularVendedora(Long id, String motivo, Long usuarioId) {
        Map<String, Object> v = jdbc.queryForMap("select * from convenio.venta_red where id = ? for update", id);
        if ("ANULADA".equals(estado(v))) return;
        ajusteVendedora(v, BigDecimal.ZERO, motivo);
        int ver = cambiar(v, "ANULADA", null, null, motivo, null, "LOCAL", usuarioId);
        enviar(v, VENTA_ANULADA, ver, "motivo", motivo);
    }

    /** Empleadora: límite de este funcionario en esa empresa; la suma de todos no pasa de lo descontable. */
    @Transactional
    public void asignarLimite(Long par, Long funcionarioId, BigDecimal limite, BigDecimal descontable, Long usuarioId) {
        if (limite == null || limite.signum() < 0) throw new IllegalArgumentException("Límite no válido");
        if (!adherido(funcionarioId, par)) throw new IllegalArgumentException("El funcionario no tiene adhesión activa con esa empresa");
        BigDecimal otros = jdbc.queryForObject("select coalesce(sum(cast(l.limite as numeric)), 0) from convenio.limite_empleadora l"
                + " where l.funcionario_id = ? and l.empresa_par_id <> ?", BigDecimal.class, funcionarioId, par);
        if (descontable != null && otros.add(limite).compareTo(descontable) > 0)
            throw new IllegalArgumentException("La suma de los límites (" + VentaRedHash.monto(otros.add(limite))
                    + ") pasa de lo descontable del sueldo (" + VentaRedHash.monto(descontable) + ")");
        jdbc.update("insert into convenio.limite_empleadora (funcionario_id, empresa_par_id, limite, usuario_id) values (?, ?, ?, ?)"
                + " on conflict (funcionario_id, empresa_par_id) do update set limite = excluded.limite, usuario_id = excluded.usuario_id,"
                + " actualizado_en = now()", funcionarioId, par, limite, usuarioId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("idRemotoFuncionario", String.valueOf(funcionarioId));
        m.put("limite", VentaRedHash.monto(limite.setScale(0, java.math.RoundingMode.DOWN)));
        m.put("vigenteDesde", java.time.LocalDate.now(VentaRedHash.ZONA).toString());
        bandeja.encolar(par, LIMITE_ASIGNADO, m);
    }

    // ---------------------------------------------------------------- recepción

    @Transactional(propagation = Propagation.MANDATORY)
    public void recibir(Long par, UUID mensajeUuid, String tipo, JsonNode p) {
        switch (tipo) {
            case VENTA_CONVENIO: recibirVenta(par, p); return;
            case LIMITE_ASIGNADO: recibirLimite(par, p); return;
            case VentaRedDescuentos.DESCUENTO_APLICADO: recibirDescuento(par, p); return;
            case VentaRedDescuentos.DESCUENTO_REVERTIDO: recibirReversion(par, p); return;
            default: recibirCambio(par, tipo, p);
        }
    }

    private void recibirVenta(Long par, JsonNode p) {
        String uuid = texto(p, "ventaUuid");
        int ver = p.path("version").asInt();
        Map<String, Object> parRow = jdbc.queryForMap("select ruc from convenio.empresa_par where id = ?", par);
        if (!String.valueOf(parRow.get("ruc")).equals(texto(p, "rucVendedora")) || !rucPropio().equals(texto(p, "rucEmpleadora")))
            throw new ConvenioErrorPermanente("Los RUC de la venta no son los de estas dos empresas");
        OffsetDateTime fecha = OffsetDateTime.parse(texto(p, "fecha"));
        BigDecimal monto = new BigDecimal(texto(p, "monto"));
        Long suc = p.path("sucursalId").isNull() ? null : p.path("sucursalId").asLong();
        String hash = VentaRedHash.venta(uuid, ver, texto(p, "rucVendedora"), texto(p, "rucEmpleadora"), texto(p, "idRemotoFuncionario"),
                texto(p, "tipoDoc"), texto(p, "documentoCanonico"), texto(p, "nombre"), texto(p, "ventaIdOrigen"),
                texto(p, "numeroComprobante"), suc, fecha, texto(p, "periodo"), p.path("fueraTermino").asBoolean(), texto(p, "monedaIso"), monto);
        if (!hash.equals(texto(p, "huella"))) throw new ConvenioErrorPermanente("La huella de la venta " + uuid + " no coincide");
        List<Map<String, Object>> ya = jdbc.queryForList("select * from convenio.venta_red where uuid = cast(? as uuid) and rol = 'EMPLEADORA'"
                + " for update", uuid);
        if (!ya.isEmpty()) return; // ya la tenemos (por la venta o por el cierre): las versiones siguientes llegan por cambios
        Long funcionarioId = null;
        try {
            funcionarioId = Long.valueOf(texto(p, "idRemotoFuncionario"));
        } catch (NumberFormatException ignored) {
        }
        boolean ok = funcionarioId != null && adherido(funcionarioId, par);
        Long id = jdbc.queryForObject("insert into convenio.venta_red (uuid, rol, empresa_par_id, funcionario_id, sucursal_id,"
                + " id_remoto_funcionario, tipo_doc, documento, nombre, venta_id_origen, numero_comprobante, fecha, periodo, fuera_termino,"
                + " monto_original, monto, version, estado, hash_sha256) values (cast(? as uuid), 'EMPLEADORA', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                + " ?, ?, ?, ?, ?, ?, ?) returning id", Long.class, uuid, par, ok ? funcionarioId : null, suc,
                texto(p, "idRemotoFuncionario"), texto(p, "tipoDoc"), texto(p, "documentoCanonico"), texto(p, "nombre"),
                texto(p, "ventaIdOrigen"), texto(p, "numeroComprobante"), fecha, texto(p, "periodo"), p.path("fueraTermino").asBoolean(),
                monto, monto, ver, ok ? "VIGENTE" : "PENDIENTE_VINCULO", hash);
        evento(id, null, ok ? "VIGENTE" : "PENDIENTE_VINCULO", ver, "PAR", ok ? null : "funcionario sin adhesión activa con esta empresa", null);
        if (!ok) log.warn("CONVENIO_VENTA_PENDIENTE_VINCULO par={} venta={} idRemoto={}", par, uuid, texto(p, "idRemotoFuncionario"));
    }

    /** Cambios de estado entre las dos copias, con control de versión. */
    private void recibirCambio(Long par, String tipo, JsonNode p) {
        String uuid = texto(p, "ventaUuid");
        int ver = p.path("version").asInt();
        boolean somosEmpleadora = VENTA_ANULADA.equals(tipo) || VENTA_CORREGIDA.equals(tipo) || RECLAMO_RECHAZADO.equals(tipo);
        String rol = somosEmpleadora ? "EMPLEADORA" : "VENDEDORA";
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.venta_red where uuid = cast(? as uuid) and rol = ?"
                + " and empresa_par_id = ? for update", uuid, rol, par);
        if (l.isEmpty()) throw new IllegalStateException("Venta " + uuid + " todavía no recibida: se reintenta");
        Map<String, Object> v = new LinkedHashMap<>(l.get(0));
        // Cada lado numera sus propios cambios: la vendedora en version (monto, anulación, rechazo) y la empleadora en
        // version_empleadora (reclamos, no descontar). Se descarta lo viejo o repetido de ese lado.
        if (ver <= ((Number) v.get(somosEmpleadora ? "version" : "version_empleadora")).intValue()) return;
        // Cambio cruzado: la vendedora corrigió o rechazó sin haber visto un reclamo nuevo de la empleadora → el reclamo sigue abierto.
        boolean reclamoNoVisto = somosEmpleadora && p.has("vistoDelPar")
                && ((Number) v.get("version_empleadora")).intValue() > p.path("vistoDelPar").asInt();
        String e = estado(v);
        if ("ANULADA".equals(e)) {
            // Anulada es final: un reclamo o «no descontar» que se cruzó con la anulación no la reabre.
            jdbc.update("update convenio.venta_red set " + (somosEmpleadora ? "version" : "version_empleadora") + " = ? where id = ?", ver, v.get("id"));
            return;
        }
        if (!somosEmpleadora && v.get("cierre_periodo") != null)
            jdbc.update("update convenio.cierre_periodo set reemitir = true where empresa_par_id = ? and rol = 'VENDEDORA' and periodo = ?"
                    + " and estado <> 'CONFIRMADO'", par, v.get("cierre_periodo"));
        switch (tipo) {
            case VENTA_ANULADA:
                ajusteSiDescontada(v, BigDecimal.ZERO, texto(p, "motivo"));
                aplicarRemoto(v, "ANULADA", ver, null, texto(p, "motivo"), null);
                break;
            case VENTA_CORREGIDA: {
                BigDecimal nuevo = new BigDecimal(texto(p, "montoNuevo"));
                ajusteSiDescontada(v, nuevo, texto(p, "motivo"));
                jdbc.update("update convenio.venta_red set monto = ?, hash_sha256 = ? where id = ?", nuevo, texto(p, "huella"), v.get("id"));
                aplicarRemoto(v, "EN_RECLAMO".equals(e) && !reclamoNoVisto ? previo(v) : e, ver, null, "corregida: " + texto(p, "motivo"), null);
                break;
            }
            case RECLAMO_RECHAZADO:
                aplicarRemoto(v, "EN_RECLAMO".equals(e) && !reclamoNoVisto ? previo(v) : e, ver, null, null, texto(p, "evidencia"));
                break;
            case RECLAMO_ABIERTO:
                aplicarRemoto(v, "EN_RECLAMO", ver, texto(p, "motivo"), texto(p, "nota"), null);
                break;
            case RECLAMO_RETIRADO:
                aplicarRemoto(v, "EN_RECLAMO".equals(e) ? previo(v) : e, ver, null, null, null);
                break;
            case NO_DESCONTAR:
                aplicarRemoto(v, "NO_DESCONTAR", ver, null, texto(p, "motivo"), null);
                break;
            default:
                throw new ConvenioErrorPermanente("Tipo de envío no soportado: " + tipo);
        }
    }

    /** Vendedora: cambio de una venta que ya entró en un cierre confirmado → ajuste al cierre siguiente; si el cierre no se confirmó, se reemite. */
    private void ajusteVendedora(Map<String, Object> v, BigDecimal montoNuevo, String motivo) {
        if (v.get("cierre_periodo") == null) return;
        String estadoCierre = jdbc.queryForList("select estado from convenio.cierre_periodo where empresa_par_id = ? and rol = 'VENDEDORA'"
                + " and periodo = ?", String.class, v.get("empresa_par_id"), v.get("cierre_periodo")).stream().findFirst().orElse(null);
        if (!"CONFIRMADO".equals(estadoCierre)) {
            jdbc.update("update convenio.cierre_periodo set reemitir = true where empresa_par_id = ? and rol = 'VENDEDORA' and periodo = ?",
                    v.get("empresa_par_id"), v.get("cierre_periodo"));
            return;
        }
        BigDecimal dif = montoNuevo.subtract((BigDecimal) v.get("monto_cerrado"));
        if (dif.signum() == 0) return;
        jdbc.update("insert into convenio.venta_red_ajuste (uuid, rol, venta_red_id, monto, motivo) values (cast(? as uuid), 'VENDEDORA', ?, ?, ?)",
                UUID.randomUUID().toString(), v.get("id"), dif, motivo);
        jdbc.update("update convenio.venta_red set monto_cerrado = ? where id = ?", montoNuevo, v.get("id"));
    }

    /** Venta ya descontada al funcionario que se anula o baja de monto: el exceso vuelve como reintegro y ajuste del cierre. */
    private void ajusteSiDescontada(Map<String, Object> v, BigDecimal montoNuevo, String motivo) {
        BigDecimal desc = jdbc.queryForObject("select coalesce(sum(monto_descontado), 0) from convenio.venta_red_descuento"
                + " where venta_red_id = ? and rol = 'EMPLEADORA' and vigente and descontado_al_funcionario", BigDecimal.class, v.get("id"));
        BigDecimal exceso = desc.subtract(montoNuevo);
        if (exceso.signum() <= 0) return;
        jdbc.update("insert into convenio.venta_red_ajuste (uuid, rol, venta_red_id, monto, motivo) values (cast(? as uuid), 'EMPLEADORA', ?, ?, ?)",
                UUID.randomUUID().toString(), v.get("id"), exceso.negate(), motivo);
    }

    private void recibirLimite(Long par, JsonNode p) {
        BigDecimal limite = new BigDecimal(texto(p, "limite"));
        List<Map<String, Object>> l = jdbc.queryForList("select id, cliente_id from convenio.vinculo where empresa_par_id = ? and id_remoto = ?"
                + " for update", par, texto(p, "idRemotoFuncionario"));
        if (l.isEmpty()) throw new IllegalStateException("Vínculo " + texto(p, "idRemotoFuncionario") + " todavía no recibido: se reintenta");
        jdbc.update("update convenio.vinculo set limite_asignado = ?, limite_vigente_desde = cast(? as date) where id = ?",
                limite, texto(p, "vigenteDesde"), l.get(0).get("id"));
        if (l.get(0).get("cliente_id") != null)
            jdbc.update("update personas.cliente set credito = ? where id = ?", limite.doubleValue(), l.get(0).get("cliente_id"));
    }

    private void recibirDescuento(Long par, JsonNode p) {
        List<Map<String, Object>> v = jdbc.queryForList("select id from convenio.venta_red where uuid = cast(? as uuid) and rol = 'VENDEDORA'"
                + " and empresa_par_id = ?", texto(p, "ventaUuid"), par);
        if (v.isEmpty()) throw new ConvenioErrorPermanente("Descuento de una venta que no es nuestra: " + texto(p, "ventaUuid"));
        // Si la reversión llegó antes (los envíos no garantizan orden), el descuento entra ya revertido.
        jdbc.update("insert into convenio.venta_red_descuento (uuid, rol, venta_red_id, periodo, monto_descontado, remanente,"
                + " descontado_al_funcionario, vigente, revertido_en)"
                + " select cast(? as uuid), 'VENDEDORA', ?, coalesce(?, ''), ?, ?, ?, r.recibido_en is null, r.recibido_en"
                + " from (select 1) x left join convenio.venta_red_descuento_revertido r on r.uuid = cast(? as uuid) and r.empresa_par_id = ?"
                + " on conflict (uuid, rol) do nothing", texto(p, "descuentoUuid"), v.get(0).get("id"), texto(p, "periodo"),
                new BigDecimal(texto(p, "montoDescontado")), new BigDecimal(texto(p, "remanente")),
                p.path("descontadoAlFuncionario").asBoolean(true), texto(p, "descuentoUuid"), par);
    }

    /**
     * DESCUENTO_REVERTIDO. Si el descuento todavía no llegó, queda la marca en venta_red_descuento_revertido para que el
     * DESCUENTO_APLICADO que llegue después entre ya revertido; si no, ese descuento quedaría vigente para siempre.
     */
    private void recibirReversion(Long par, JsonNode p) {
        String d = texto(p, "descuentoUuid");
        jdbc.update("update convenio.venta_red_descuento set vigente = false, revertido_en = now() where uuid = cast(? as uuid)"
                + " and rol = 'VENDEDORA' and vigente and venta_red_id in (select id from convenio.venta_red where empresa_par_id = ?)", d, par);
        Integer existe = jdbc.queryForObject("select count(*) from convenio.venta_red_descuento where uuid = cast(? as uuid)"
                + " and rol = 'VENDEDORA'", Integer.class, d);
        if (existe == null || existe == 0) {
            jdbc.update("insert into convenio.venta_red_descuento_revertido (uuid, empresa_par_id) values (cast(? as uuid), ?)"
                    + " on conflict do nothing", d, par);
        }
    }

    // ---------------------------------------------------------------- consultas

    public Map<String, Object> buscar(String uuid, String rol) {
        List<Map<String, Object>> l = jdbc.queryForList("select v.*, v.uuid::text as uuid_txt, ep.nombre as empresa from convenio.venta_red v"
                + " join convenio.empresa_par ep on ep.id = v.empresa_par_id where v.uuid = cast(? as uuid) and v.rol = ?", uuid, rol);
        return l.isEmpty() ? null : l.get(0);
    }

    /** Lista para la pantalla de convenios: ventas de la red con empresa, estado y período (filtros opcionales). */
    public List<Map<String, Object>> listar(String rol, Long par, String estado, String periodo, Long funcionarioId, int limite, int offset) {
        return jdbc.queryForList("select v.uuid::text as uuid, v.rol, ep.nombre as empresa, v.empresa_par_id, v.funcionario_id,"
                + " v.nombre, v.documento, v.fecha, v.periodo, v.fuera_termino, v.monto, v.monto_original, v.estado, v.motivo, v.nota,"
                + " v.evidencia, v.numero_comprobante, v.sucursal_id, v.version,"
                + " coalesce((select sum(d.monto_descontado) from convenio.venta_red_descuento d where d.venta_red_id = v.id and d.rol = v.rol"
                + "   and d.vigente), 0) as descontado"
                + " from convenio.venta_red v join convenio.empresa_par ep on ep.id = v.empresa_par_id"
                + " where v.rol = ? and (cast(? as bigint) is null or v.empresa_par_id = cast(? as bigint)) and (cast(? as varchar) is null or v.estado = cast(? as varchar)) and (cast(? as varchar) is null or v.periodo = cast(? as varchar))"
                + " and (cast(? as bigint) is null or v.funcionario_id = cast(? as bigint)) order by v.fecha desc, v.uuid limit ? offset ?",
                rol, par, par, estado, estado, periodo, periodo, funcionarioId, funcionarioId, Math.min(Math.max(limite, 1), 500), Math.max(offset, 0));
    }

    // ---------------------------------------------------------------- auxiliares

    private Map<String, Object> bloquear(String uuid, String rol) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.venta_red where uuid = cast(? as uuid) and rol = ? for update", uuid, rol);
        if (l.isEmpty()) throw new IllegalArgumentException("Venta de la red inexistente: " + uuid);
        return new LinkedHashMap<>(l.get(0));
    }

    /** Cambio local: sube la versión, guarda el estado previo al entrar en reclamo y deja el evento. Devuelve la versión nueva. */
    private int cambiar(Map<String, Object> v, String hasta, String previoAlReclamo, String motivo, String nota, String evidencia,
                        String origen, Long usuarioId) {
        String col = columnaVersion(v);
        int ver = ((Number) v.get(col)).intValue() + 1;
        jdbc.update("update convenio.venta_red set estado = ?, " + col + " = ?, estado_previo = coalesce(?, estado_previo),"
                + " motivo = coalesce(?, motivo), nota = coalesce(?, nota), evidencia = coalesce(?, evidencia), usuario_id = ?,"
                + " actualizado_en = now() where id = ?", hasta, ver, previoAlReclamo, motivo, nota, evidencia, usuarioId, v.get("id"));
        evento(largo(v.get("id")), estado(v), hasta, ver, origen, nota != null ? nota : motivo, usuarioId);
        v.put(col, ver);
        v.put("estado", hasta);
        return ver;
    }

    /** La columna de versión de los cambios propios de este lado. */
    private static String columnaVersion(Map<String, Object> v) {
        return "EMPLEADORA".equals(v.get("rol")) ? "version_empleadora" : "version";
    }

    private void aplicarRemoto(Map<String, Object> v, String hasta, int ver, String motivo, String nota, String evidencia) {
        String e = estado(v);
        // La versión recibida es la del otro lado: la empleadora guarda la de la vendedora (version) y al revés.
        String col = "EMPLEADORA".equals(v.get("rol")) ? "version" : "version_empleadora";
        jdbc.update("update convenio.venta_red set estado = ?, " + col + " = ?, estado_previo = case when ? = 'EN_RECLAMO' and estado <> 'EN_RECLAMO'"
                + " then estado else estado_previo end, motivo = coalesce(?, motivo), nota = coalesce(?, nota), evidencia = coalesce(?, evidencia),"
                + " actualizado_en = now() where id = ?", hasta, ver, hasta, motivo, nota, evidencia, v.get("id"));
        evento(largo(v.get("id")), e, hasta, ver, "PAR", nota != null ? nota : (motivo != null ? motivo : evidencia), null);
    }

    private void enviar(Map<String, Object> v, String tipo, int ver, Object... extra) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ventaUuid", String.valueOf(v.get("uuid")));
        m.put("version", ver);
        // Lo último que este lado ya vio del otro: resuelve los cambios cruzados (ver recibirCambio).
        m.put("vistoDelPar", ((Number) v.get("EMPLEADORA".equals(v.get("rol")) ? "version" : "version_empleadora")).intValue());
        for (int i = 0; i + 1 < extra.length; i += 2) m.put(String.valueOf(extra[i]), extra[i + 1]);
        bandeja.encolar(largo(v.get("empresa_par_id")), tipo, m);
    }

    private String huella(Map<String, Object> v, int ver) {
        Map<String, Object> par = jdbc.queryForMap("select ruc from convenio.empresa_par where id = ?", v.get("empresa_par_id"));
        OffsetDateTime f = ((Timestamp) v.get("fecha")).toInstant().atOffset(java.time.ZoneOffset.UTC);
        return VentaRedHash.venta(String.valueOf(v.get("uuid")), ver, rucPropio(), String.valueOf(par.get("ruc")),
                str(v.get("id_remoto_funcionario")), str(v.get("tipo_doc")), str(v.get("documento")), str(v.get("nombre")),
                str(v.get("venta_id_origen")), str(v.get("numero_comprobante")),
                v.get("sucursal_id") == null ? null : largo(v.get("sucursal_id")), f, str(v.get("periodo")),
                Boolean.TRUE.equals(v.get("fuera_termino")), str(v.get("moneda_iso")), (BigDecimal) v.get("monto"));
    }

    private boolean adherido(Long funcionarioId, Long par) {
        Integer n = jdbc.queryForObject("select count(*) from convenio.adhesion where funcionario_id = ? and empresa_par_id = ? and activo",
                Integer.class, funcionarioId, par);
        return n != null && n > 0;
    }

    void evento(Long id, String desde, String hasta, int version, String origen, String detalle, Long usuarioId) {
        jdbc.update("insert into convenio.venta_red_evento (venta_red_id, estado_desde, estado_hasta, version, origen, detalle, usuario_id)"
                + " values (?, ?, ?, ?, ?, ?, ?)", id, desde, hasta, version, origen,
                detalle == null ? null : detalle.substring(0, Math.min(500, detalle.length())), usuarioId);
    }

    private String rucPropio() {
        if (rucPropio == null || rucPropio.trim().isEmpty()) throw new IllegalStateException("Falta convenio.propio.ruc en este servidor");
        return rucPropio.trim();
    }

    private static String estado(Map<String, Object> v) {
        return String.valueOf(v.get("estado"));
    }

    private static String previo(Map<String, Object> v) {
        Object p = v.get("estado_previo");
        return p == null ? "VIGENTE" : String.valueOf(p);
    }

    static String texto(JsonNode p, String campo) {
        JsonNode n = p.get(campo);
        return n == null || n.isNull() ? null : n.asText();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long largo(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }

    String json(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
