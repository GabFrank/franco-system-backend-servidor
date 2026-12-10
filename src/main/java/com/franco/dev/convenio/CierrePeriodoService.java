package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Cierre de período de la red venta por venta (#746 F4 v2): una deuda CONVENIO por par y mes.
 * <ol>
 * <li>La VENDEDORA, a las 00:01 del día 1 y bajo el lock de la fila del par (el mismo de la emisión), marca el mes como
 * cerrado y emite CIERRE_PERIODO con las ventas VIGENTE, NO_DESCONTAR y PENDIENTE_VINCULO de períodos ≤ M que todavía no
 * entraron en un cierre, más los ajustes pendientes. EN_RECLAMO queda para el cierre siguiente.</li>
 * <li>La EMPLEADORA crea las ventas que le falten desde el cierre (estaban en tránsito), compara uuid, versión y monto y
 * responde CIERRE_CONFIRMADO o CIERRE_DESCUADRE (con el detalle).</li>
 * <li>Confirmado, la vendedora propone la deuda única con DEUDA_PROPUESTA (F2a); la empleadora la confirma sola si
 * coincide con un cierre confirmado por ese total.</li>
 * </ol>
 * Si cambia una venta del cierre antes de confirmarse, se reemite con version+1.
 */
@Service
public class CierrePeriodoService {

    private static final Logger log = LoggerFactory.getLogger(CierrePeriodoService.class);

    public static final String CIERRE_PERIODO = "CIERRE_PERIODO";
    public static final String CIERRE_CONFIRMADO = "CIERRE_CONFIRMADO";
    public static final String CIERRE_DESCUADRE = "CIERRE_DESCUADRE";
    public static final Set<String> TIPOS_MENSAJE = Set.of(CIERRE_PERIODO, CIERRE_CONFIRMADO, CIERRE_DESCUADRE);

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final DeudaEmpresaService deudas;
    private final String rucPropio;

    public CierrePeriodoService(JdbcTemplate jdbc, BandejaSalidaService bandeja, DeudaEmpresaService deudas,
                                @Value("${convenio.propio.ruc:}") String rucPropio) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.deudas = deudas;
        this.rucPropio = rucPropio;
    }

    /** uuid de la deuda de un cierre en una versión: el mismo en las dos empresas. */
    public static String deudaUuid(String cierreUuid, int version) {
        return UUID.nameUUIDFromBytes(("convenio-cierre-deuda:" + cierreUuid.toLowerCase() + ":" + version)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Mes anterior a hoy (Asunción): el que se cierra el día 1. */
    public static String mesAnterior() {
        return java.time.YearMonth.now(VentaRedHash.ZONA).minusMonths(1).toString();
    }

    /** Cierra (o reemite) el período del par. Devuelve el total, o null si no había nada que cerrar. */
    @Transactional
    public BigDecimal cerrar(Long par, String periodo) {
        Map<String, Object> p = jdbc.queryForMap("select id, ruc from convenio.empresa_par where id = ? for update", par);
        jdbc.update("insert into convenio.periodo_cerrado (empresa_par_id, periodo) values (?, ?) on conflict do nothing", par, periodo);
        List<Map<String, Object>> previo = jdbc.queryForList("select * from convenio.cierre_periodo where empresa_par_id = ? and rol = 'VENDEDORA'"
                + " and periodo = ? for update", par, periodo);
        if (!previo.isEmpty() && "CONFIRMADO".equals(previo.get(0).get("estado"))) return (BigDecimal) previo.get(0).get("total");
        // Ventas del cierre: las de períodos ≤ M sin cierre, o las que ya estaban en este; EN_RECLAMO y ANULADA quedan afuera.
        jdbc.update("update convenio.venta_red set cierre_periodo = null, monto_cerrado = null where empresa_par_id = ? and rol = 'VENDEDORA'"
                + " and cierre_periodo = ? and estado in ('EN_RECLAMO', 'ANULADA')", par, periodo);
        List<Map<String, Object>> ventas = jdbc.queryForList("select * from convenio.venta_red where empresa_par_id = ? and rol = 'VENDEDORA'"
                + " and periodo <= ? and estado in ('VIGENTE', 'NO_DESCONTAR', 'PENDIENTE_VINCULO')"
                + " and (cierre_periodo is null or cierre_periodo = ?) order by uuid for update", par, periodo, periodo);
        List<Map<String, Object>> ajustes = jdbc.queryForList("select a.*, a.uuid::text as uuid_txt from convenio.venta_red_ajuste a"
                + " join convenio.venta_red v on v.id = a.venta_red_id where v.empresa_par_id = ? and a.rol = 'VENDEDORA'"
                + " and (a.cierre_periodo is null or a.cierre_periodo = ?) for update of a", par, periodo);
        if (ventas.isEmpty() && ajustes.isEmpty() && previo.isEmpty()) return null;
        BigDecimal total = BigDecimal.ZERO;
        List<Map<String, Object>> lv = new ArrayList<>();
        for (Map<String, Object> v : ventas) {
            jdbc.update("update convenio.venta_red set cierre_periodo = ?, monto_cerrado = monto where id = ?", periodo, v.get("id"));
            total = total.add((BigDecimal) v.get("monto"));
            lv.add(lineaVenta(v));
        }
        List<Map<String, Object>> la = new ArrayList<>();
        for (Map<String, Object> a : ajustes) {
            jdbc.update("update convenio.venta_red_ajuste set cierre_periodo = ? where id = ?", periodo, a.get("id"));
            total = total.add((BigDecimal) a.get("monto"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ajusteUuid", String.valueOf(a.get("uuid_txt")));
            m.put("ventaUuid", jdbc.queryForObject("select uuid::text from convenio.venta_red where id = ?", String.class, a.get("venta_red_id")));
            m.put("monto", VentaRedHash.monto((BigDecimal) a.get("monto")));
            la.add(m);
        }
        String uuid = previo.isEmpty() ? UUID.randomUUID().toString() : String.valueOf(previo.get(0).get("uuid"));
        int version = previo.isEmpty() ? 1 : ((Number) previo.get(0).get("version")).intValue() + 1;
        String rucPar = String.valueOf(p.get("ruc"));
        String hash = VentaRedHash.cierre(uuid, version, rucPropio, rucPar, periodo, total, lv, la);
        if (previo.isEmpty())
            jdbc.update("insert into convenio.cierre_periodo (uuid, rol, empresa_par_id, periodo, version, total, hash_sha256, estado)"
                    + " values (cast(? as uuid), 'VENDEDORA', ?, ?, ?, ?, ?, 'PROPUESTO')", uuid, par, periodo, version, total, hash);
        else
            jdbc.update("update convenio.cierre_periodo set version = ?, total = ?, hash_sha256 = ?, estado = 'PROPUESTO', reemitir = false,"
                    + " detalle_descuadre = null, actualizado_en = now() where id = ?", version, total, hash, previo.get(0).get("id"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cierreUuid", uuid);
        m.put("version", version);
        m.put("rucVendedora", rucPropio);
        m.put("rucEmpleadora", rucPar);
        m.put("periodo", periodo);
        m.put("total", VentaRedHash.monto(total));
        m.put("ventas", lv);
        m.put("ajustes", la);
        m.put("huella", hash);
        bandeja.encolar(par, CIERRE_PERIODO, m);
        return total;
    }

    /** Cierres a reemitir (cambió una venta antes de la confirmación). */
    public List<Map<String, Object>> pendientesDeReemitir() {
        return jdbc.queryForList("select empresa_par_id, periodo from convenio.cierre_periodo where rol = 'VENDEDORA' and reemitir");
    }

    private Map<String, Object> lineaVenta(Map<String, Object> v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ventaUuid", String.valueOf(v.get("uuid")));
        m.put("version", ((Number) v.get("version")).intValue());
        m.put("estado", String.valueOf(v.get("estado")));
        m.put("monto", VentaRedHash.monto((BigDecimal) v.get("monto")));
        // Datos para crear la venta en la empleadora si todavía no le llegó.
        m.put("idRemotoFuncionario", v.get("id_remoto_funcionario"));
        m.put("tipoDoc", v.get("tipo_doc"));
        m.put("documentoCanonico", v.get("documento"));
        m.put("nombre", v.get("nombre"));
        m.put("ventaIdOrigen", v.get("venta_id_origen"));
        m.put("numeroComprobante", v.get("numero_comprobante"));
        m.put("sucursalId", v.get("sucursal_id"));
        m.put("fecha", VentaRedHash.fecha(((java.sql.Timestamp) v.get("fecha")).toInstant().atOffset(java.time.ZoneOffset.UTC)));
        m.put("periodo", v.get("periodo"));
        m.put("fueraTermino", v.get("fuera_termino"));
        return m;
    }

    // ---------------------------------------------------------------- recepción

    @Transactional(propagation = Propagation.MANDATORY)
    public void recibir(Long par, UUID mensajeUuid, String tipo, JsonNode p) {
        if (CIERRE_PERIODO.equals(tipo)) recibirCierre(par, p);
        else recibirRespuesta(par, tipo, p);
    }

    /** Empleadora: compara el cierre con su copia; crea las ventas que todavía no le llegaron. */
    private void recibirCierre(Long par, JsonNode p) {
        String uuid = VentaRedService.texto(p, "cierreUuid");
        int version = p.path("version").asInt();
        String periodo = VentaRedService.texto(p, "periodo");
        BigDecimal total = new BigDecimal(VentaRedService.texto(p, "total"));
        List<Map<String, Object>> lv = new ArrayList<>();
        p.path("ventas").forEach(n -> lv.add(mapa(n)));
        List<Map<String, Object>> la = new ArrayList<>();
        p.path("ajustes").forEach(n -> la.add(mapa(n)));
        String hash = VentaRedHash.cierre(uuid, version, VentaRedService.texto(p, "rucVendedora"), VentaRedService.texto(p, "rucEmpleadora"),
                periodo, total, lv, la);
        if (!hash.equals(VentaRedService.texto(p, "huella"))) throw new ConvenioErrorPermanente("La huella del cierre " + uuid + " no coincide");
        BigDecimal suma = BigDecimal.ZERO;
        for (Map<String, Object> v : lv) suma = suma.add(new BigDecimal(String.valueOf(v.get("monto"))));
        for (Map<String, Object> a : la) suma = suma.add(new BigDecimal(String.valueOf(a.get("monto"))));
        if (suma.compareTo(total) != 0) throw new ConvenioErrorPermanente("El total del cierre no es la suma de sus ventas y ajustes");

        List<Map<String, Object>> previo = jdbc.queryForList("select * from convenio.cierre_periodo where empresa_par_id = ? and rol = 'EMPLEADORA'"
                + " and periodo = ? for update", par, periodo);
        if (!previo.isEmpty() && ((Number) previo.get(0).get("version")).intValue() >= version) return;

        List<String> diferencias = new ArrayList<>();
        Set<String> enCierre = new TreeSet<>();
        for (Map<String, Object> v : lv) {
            String vu = String.valueOf(v.get("ventaUuid"));
            enCierre.add(vu);
            int ver = ((Number) v.get("version")).intValue();
            List<Map<String, Object>> nuestra = jdbc.queryForList("select id, version, estado, monto from convenio.venta_red where uuid = cast(? as uuid)"
                    + " and rol = 'EMPLEADORA' and empresa_par_id = ? for update", vu, par);
            if (nuestra.isEmpty()) {
                crearDesdeCierre(par, v);
                continue;
            }
            Map<String, Object> n = nuestra.get(0);
            int nv = ((Number) n.get("version")).intValue();
            BigDecimal nm = (BigDecimal) n.get("monto");
            String ne = String.valueOf(n.get("estado"));
            if (nv > ver && ("EN_RECLAMO".equals(ne) || "ANULADA".equals(ne))) {
                // Cambio nuestro todavía en tránsito: la vendedora reemite el cierre cuando lo reciba.
                diferencias.add(vu + ": acá " + ne + " v" + nv + ", en el cierre v" + ver);
                continue;
            }
            if (nv >= ver && "EN_RECLAMO".equals(ne) && !"EN_RECLAMO".equals(String.valueOf(v.get("estado")))) {
                // Reclamo nuestro que se cruzó con el cierre: no se confirma una venta reclamada; la vendedora reemite al recibirlo.
                diferencias.add(vu + ": acá EN_RECLAMO, en el cierre " + v.get("estado"));
                continue;
            }
            if (nv < ver) {
                // El cambio de la vendedora todavía no llegó: el cierre trae su versión (ella es la dueña del monto y del estado).
                jdbc.update("update convenio.venta_red set version = ?, estado = ?, monto = ? where id = ?", ver, v.get("estado"),
                        new BigDecimal(String.valueOf(v.get("monto"))), n.get("id"));
            } else if (nm.compareTo(new BigDecimal(String.valueOf(v.get("monto")))) != 0) {
                diferencias.add(vu + ": monto acá " + VentaRedHash.monto(nm) + ", en el cierre " + v.get("monto"));
            }
            jdbc.update("update convenio.venta_red set cierre_periodo = ?, monto_cerrado = monto where id = ?", periodo, n.get("id"));
        }
        String estado = diferencias.isEmpty() ? "CONFIRMADO" : "DESCUADRE";
        String detalle = diferencias.isEmpty() ? null : String.join("\n", diferencias);
        if (previo.isEmpty())
            jdbc.update("insert into convenio.cierre_periodo (uuid, rol, empresa_par_id, periodo, version, total, hash_sha256, estado,"
                    + " detalle_descuadre) values (cast(? as uuid), 'EMPLEADORA', ?, ?, ?, ?, ?, ?, ?)", uuid, par, periodo, version, total,
                    hash, estado, detalle);
        else
            jdbc.update("update convenio.cierre_periodo set version = ?, total = ?, hash_sha256 = ?, estado = ?, detalle_descuadre = ?,"
                    + " actualizado_en = now() where id = ?", version, total, hash, estado, detalle, previo.get(0).get("id"));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("cierreUuid", uuid);
        r.put("version", version);
        r.put("periodo", periodo);
        r.put("huella", hash);
        if (detalle != null) r.put("detalle", detalle);
        bandeja.encolar(par, diferencias.isEmpty() ? CIERRE_CONFIRMADO : CIERRE_DESCUADRE, r);
        if (detalle != null) log.warn("CONVENIO_CIERRE_DESCUADRE par={} periodo={} v{}: {}", par, periodo, version, detalle);
    }

    private void crearDesdeCierre(Long par, Map<String, Object> v) {
        Long funcionarioId = null;
        try {
            funcionarioId = Long.valueOf(String.valueOf(v.get("idRemotoFuncionario")));
        } catch (NumberFormatException ignored) {
        }
        Integer adh = funcionarioId == null ? 0 : jdbc.queryForObject("select count(*) from convenio.adhesion where funcionario_id = ?"
                + " and empresa_par_id = ? and activo", Integer.class, funcionarioId, par);
        boolean ok = adh != null && adh > 0;
        String estado = String.valueOf(v.get("estado"));
        if (!ok && "VIGENTE".equals(estado)) estado = "PENDIENTE_VINCULO";
        BigDecimal monto = new BigDecimal(String.valueOf(v.get("monto")));
        Object suc = v.get("sucursalId");
        jdbc.update("insert into convenio.venta_red (uuid, rol, empresa_par_id, funcionario_id, sucursal_id, id_remoto_funcionario, tipo_doc,"
                + " documento, nombre, venta_id_origen, numero_comprobante, fecha, periodo, fuera_termino, monto_original, monto, version, estado,"
                + " hash_sha256, cierre_periodo, monto_cerrado) values (cast(? as uuid), 'EMPLEADORA', ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as timestamptz),"
                + " ?, ?, ?, ?, ?, ?, ?, ?, ?)", v.get("ventaUuid"), par, ok ? funcionarioId : null,
                suc == null || "null".equals(String.valueOf(suc)) ? null : Long.valueOf(String.valueOf(suc)),
                v.get("idRemotoFuncionario"), v.get("tipoDoc"), v.get("documentoCanonico"), v.get("nombre"), v.get("ventaIdOrigen"),
                v.get("numeroComprobante"), v.get("fecha"), v.get("periodo"), Boolean.valueOf(String.valueOf(v.get("fueraTermino"))),
                monto, monto, ((Number) v.get("version")).intValue(), estado, "0".repeat(64), v.get("periodo"), monto);
    }

    /** Vendedora: respuesta de la empleadora. Confirmado → propone la deuda única del período. */
    private void recibirRespuesta(Long par, String tipo, JsonNode p) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.cierre_periodo where uuid = cast(? as uuid) and rol = 'VENDEDORA'"
                + " and empresa_par_id = ? for update", VentaRedService.texto(p, "cierreUuid"), par);
        if (l.isEmpty()) throw new ConvenioErrorPermanente("Cierre desconocido: " + VentaRedService.texto(p, "cierreUuid"));
        Map<String, Object> c = l.get(0);
        int ver = ((Number) c.get("version")).intValue();
        if (p.path("version").asInt() != ver) return; // respuesta a una versión vieja: ya se reemitió
        if (CIERRE_DESCUADRE.equals(tipo)) {
            jdbc.update("update convenio.cierre_periodo set estado = 'DESCUADRE', detalle_descuadre = ?, actualizado_en = now() where id = ?",
                    VentaRedService.texto(p, "detalle"), c.get("id"));
            log.warn("CONVENIO_CIERRE_DESCUADRE par={} periodo={}: {}", par, c.get("periodo"), VentaRedService.texto(p, "detalle"));
            return;
        }
        if (!String.valueOf(c.get("hash_sha256")).equals(VentaRedService.texto(p, "huella")))
            throw new ConvenioErrorPermanente("La confirmación no corresponde a la huella del cierre");
        String deuda = deudaUuid(String.valueOf(c.get("uuid")), ver);
        jdbc.update("update convenio.cierre_periodo set estado = 'CONFIRMADO', deuda_uuid = cast(? as uuid), actualizado_en = now() where id = ?",
                deuda, c.get("id"));
        BigDecimal total = (BigDecimal) c.get("total");
        if (total.signum() > 0)
            deudas.proponerDeCierre(par, deuda, total, LocalDate.now(VentaRedHash.ZONA), "CONSUMOS DE FUNCIONARIOS " + c.get("periodo"));
        else if (total.signum() < 0)
            log.warn("CONVENIO_CIERRE_NEGATIVO par={} periodo={} total={}: queda a favor de la empleadora (gestión manual)", par,
                    c.get("periodo"), total);
    }

    /** Empleadora: ¿esta deuda CONVENIO sale de un cierre confirmado acá por ese total? */
    public boolean deudaDeCierreConfirmado(Long par, String deudaUuid, BigDecimal monto) {
        for (Map<String, Object> r : jdbc.queryForList("select uuid::text as uuid, version, total from convenio.cierre_periodo"
                + " where empresa_par_id = ? and rol = 'EMPLEADORA' and estado = 'CONFIRMADO'", par)) {
            if (deudaUuid(String.valueOf(r.get("uuid")), ((Number) r.get("version")).intValue()).equals(deudaUuid)
                    && ((BigDecimal) r.get("total")).compareTo(monto) == 0) {
                jdbc.update("update convenio.cierre_periodo set deuda_uuid = cast(? as uuid) where uuid = cast(? as uuid) and rol = 'EMPLEADORA'",
                        deudaUuid, r.get("uuid"));
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> mapa(JsonNode n) {
        Map<String, Object> m = new HashMap<>();
        n.fields().forEachRemaining(e -> m.put(e.getKey(), e.getValue().isNumber() ? (Object) e.getValue().numberValue()
                : e.getValue().isNull() ? null : e.getValue().isBoolean() ? e.getValue().asBoolean() : e.getValue().asText()));
        return m;
    }
}
