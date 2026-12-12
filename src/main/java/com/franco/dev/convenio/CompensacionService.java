package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoCliente;
import com.franco.dev.domain.financiero.enums.MovimientoClienteTipo;
import com.franco.dev.service.financiero.ClienteCuentaService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Compensación bilateral de saldos cruzados entre dos empresas de la red de convenios (#746, F2c). Plan:
 * docs/convenios-f2c/plan.md.
 *
 * Cada empresa guarda su copia con el mismo uuid. La PROPONENTE arma la lista de deudas (las que debe y las que le
 * deben, misma moneda, mismo total de cada lado) y la ARBITRA la confirma o rechaza. Mientras no hay estado final las
 * deudas quedan reservadas: no se pagan, no se concilian ni se pasan a manual.
 *
 * Dos caminos de cancelación que no se mezclan: el retiro (antes del acuerdo, lo pide la proponente y decide la
 * árbitra) y la anulación (después del acuerdo, la pide cualquiera; decide quien la recibe y, si se cruzan, la
 * árbitra). Cada base revierte solo lo que asentó, por el importe exacto que asentó.
 *
 * Aplicar corre en su propia transacción, después de que se confirmó el acuerdo: si falla (falta configuración, o
 * algo inesperado) no se pierde el acuerdo ni el aviso a la otra empresa; queda CONFIRMADO con el error y se reintenta.
 */
@Service
public class CompensacionService {

    private static final Logger log = LoggerFactory.getLogger(CompensacionService.class);

    public static final String COMP_PROPUESTA = "COMP_PROPUESTA";
    public static final String COMP_CONFIRMADA = "COMP_CONFIRMADA";
    public static final String COMP_RECHAZADA = "COMP_RECHAZADA";
    public static final String COMP_RETIRO_PEDIDO = "COMP_RETIRO_PEDIDO";
    public static final String COMP_RETIRADA = "COMP_RETIRADA";
    public static final String COMP_ANULACION_PEDIDA = "COMP_ANULACION_PEDIDA";
    public static final String COMP_ANULADA = "COMP_ANULADA";
    public static final String COMP_ANULACION_RECHAZADA = "COMP_ANULACION_RECHAZADA";
    public static final Set<String> TIPOS_MENSAJE = new HashSet<>(Arrays.asList(COMP_PROPUESTA, COMP_CONFIRMADA,
            COMP_RECHAZADA, COMP_RETIRO_PEDIDO, COMP_RETIRADA, COMP_ANULACION_PEDIDA, COMP_ANULADA, COMP_ANULACION_RECHAZADA));

    /** Estados con las deudas reservadas. */
    static final Set<String> CON_RESERVA = new HashSet<>(Arrays.asList("PROPUESTO", "RETIRO_PENDIENTE", "CONFIRMADO",
            "DESCUADRE", "ANULACION_PENDIENTE"));
    private static final Set<String> ACORDADOS = new HashSet<>(Arrays.asList("CONFIRMADO", "APLICADO", "DESCUADRE"));

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final DeudaEmpresaService deudas;
    private final DeudaMovimientoService movimientos;
    private final ClienteCuentaService cuentaCliente;
    private final ConvenioConfig config;
    private final TransactionTemplate txNueva;
    private final String rucPropio;
    private final long horasRespuesta;

    public CompensacionService(JdbcTemplate jdbc, BandejaSalidaService bandeja, DeudaEmpresaService deudas,
                               DeudaMovimientoService movimientos, ClienteCuentaService cuentaCliente,
                               ConvenioConfig config, PlatformTransactionManager txManager,
                               @Value("${convenio.propio.ruc:}") String rucPropio,
                               @Value("${convenio.movimiento.horas-respuesta:72}") long horasRespuesta) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.deudas = deudas;
        this.movimientos = movimientos;
        this.cuentaCliente = cuentaCliente;
        this.config = config;
        this.txNueva = new TransactionTemplate(txManager);
        this.txNueva.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.rucPropio = rucPropio;
        this.horasRespuesta = horasRespuesta;
    }

    /** Un ítem pedido: la deuda (uuid compartido) y cuánto de ella se compensa, en su moneda. */
    public static class Item {
        public String deuda;
        public BigDecimal monto;

        public Item() {
        }

        public Item(String deuda, BigDecimal monto) {
            this.deuda = deuda;
            this.monto = monto;
        }
    }

    // ------------------------------------------------------------------ propuesta

    /**
     * La propuesta máxima con una empresa en una moneda: el menor de los dos totales abiertos, tomando de cada lado
     * las deudas más viejas primero (la última, parcial). No reserva nada.
     */
    public List<Item> sugerir(Long empresaParId, String monedaIso) {
        String iso = monedaIso == null ? "" : monedaIso.trim().toUpperCase();
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_empresa where empresa_par_id = ?"
                + " and moneda_iso = ? and estado = 'APLICADO' and manual_desde is null order by fecha_documento, id",
                empresaParId, iso);
        List<Map<String, Object>> debemos = new ArrayList<>(), nosDeben = new ArrayList<>();
        BigDecimal totDebemos = BigDecimal.ZERO, totNosDeben = BigDecimal.ZERO;
        Map<Long, BigDecimal> abierto = new HashMap<>();
        for (Map<String, Object> d : l) {
            Long id = largo(d.get("id"));
            if (movimientos.tieneMovimientosAbiertos(id) || reservada(id, null)) continue;
            BigDecimal s = movimientos.saldoAbierto(d);
            if (s.signum() <= 0) continue;
            abierto.put(id, s);
            if ("DEUDORA".equals(d.get("rol_propio"))) {
                debemos.add(d);
                totDebemos = totDebemos.add(s);
            } else {
                nosDeben.add(d);
                totNosDeben = totNosDeben.add(s);
            }
        }
        BigDecimal monto = totDebemos.min(totNosDeben);
        List<Item> r = new ArrayList<>();
        if (monto.signum() <= 0) return r;
        tomar(debemos, abierto, monto, r);
        tomar(nosDeben, abierto, monto, r);
        return r;
    }

    private static void tomar(List<Map<String, Object>> lado, Map<Long, BigDecimal> abierto, BigDecimal monto, List<Item> r) {
        BigDecimal falta = monto;
        for (Map<String, Object> d : lado) {
            if (falta.signum() <= 0) break;
            BigDecimal m = abierto.get(largo(d.get("id"))).min(falta);
            r.add(new Item(String.valueOf(d.get("uuid")), m));
            falta = falta.subtract(m);
        }
    }

    @Transactional
    public Map<String, Object> proponer(Long empresaParId, List<Item> items, Long usuarioId) {
        exigirRed();
        if (rucPropio == null || rucPropio.trim().isEmpty())
            throw new IllegalStateException("Falta convenio.propio.ruc en este servidor");
        Map<String, Object> par = jdbc.queryForList("select id, ruc, activo from convenio.empresa_par where id = ?", empresaParId)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Empresa par inexistente: " + empresaParId));
        if (!Boolean.TRUE.equals(par.get("activo"))) throw new IllegalArgumentException("La empresa par está inactiva");
        if (items == null || items.size() < 2) throw new IllegalArgumentException("Hacen falta deudas de los dos lados");
        List<Map<String, Object>> ds = bloquearDeudas(items);
        String iso = validarItems(empresaParId, items, ds, null);
        BigDecimal monto = totalLado(items, ds, "DEUDORA");
        String uuid = UUID.randomUUID().toString();
        String hash = hash(uuid, rucPropio, String.valueOf(par.get("ruc")), iso, monto, items);
        Long id = jdbc.queryForObject("insert into convenio.compensacion (uuid, empresa_par_id, rol_propio, moneda_iso, monto,"
                + " estado, hash_sha256, vence_en, usuario_id) values (cast(? as uuid),?,'PROPONENTE',?,?,'PROPUESTO',?,?,?)"
                + " returning id", Long.class, uuid, empresaParId, iso, monto, hash,
                LocalDateTime.now().plusHours(horasRespuesta), usuarioId);
        insertarItems(id, items, ds);
        evento(id, null, "PROPUESTO", "LOCAL", null, null, usuarioId);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", uuid);
        p.put("rucProponente", rucPropio);
        p.put("rucArbitra", String.valueOf(par.get("ruc")));
        p.put("monedaIso", iso);
        p.put("monto", monto.toPlainString());
        List<Map<String, String>> pi = new ArrayList<>();
        for (Item it : items) {
            Map<String, String> x = new LinkedHashMap<>();
            x.put("deuda", it.deuda.toLowerCase());
            x.put("monto", escala(it.monto).toPlainString());
            pi.add(x);
        }
        p.put("items", pi);
        p.put("hash", hash);
        bandeja.encolar(empresaParId, COMP_PROPUESTA, p);
        return buscar(uuid);
    }

    /** La árbitra confirma: queda el acuerdo y el aviso; aplicar va después, en su propia transacción. */
    @Transactional
    public Map<String, Object> confirmar(String uuid, Long usuarioId) {
        exigirRed();
        Map<String, Object> c = bloquear(uuid);
        if (!"ARBITRA".equals(c.get("rol_propio"))) throw new IllegalArgumentException("La confirma la otra empresa");
        if (!"PROPUESTO".equals(c.get("estado")))
            throw new IllegalArgumentException("Solo se confirma una compensación PROPUESTO (está " + c.get("estado") + ")");
        // Revalida: la reserva lo garantiza, pero si algo cambió por fuera, se rechaza en vez de confirmar.
        List<Item> items = itemsDe(largo(c.get("id")));
        validarItems(largo(c.get("empresa_par_id")), items, bloquearDeudas(items), largo(c.get("id")));
        cambiarEstado(c, "CONFIRMADO", "LOCAL", null, null, usuarioId);
        bandeja.encolar(largo(c.get("empresa_par_id")), COMP_CONFIRMADA, mensaje(c, null));
        aplicarDespuesDelCommit(uuid, usuarioId);
        return buscar(uuid);
    }

    @Transactional
    public Map<String, Object> rechazar(String uuid, String motivo, Long usuarioId) {
        exigirRed();
        Map<String, Object> c = bloquear(uuid);
        if (!"ARBITRA".equals(c.get("rol_propio"))) throw new IllegalArgumentException("La rechaza la otra empresa");
        if (!"PROPUESTO".equals(c.get("estado")))
            throw new IllegalArgumentException("Solo se rechaza una compensación PROPUESTO (está " + c.get("estado") + ")");
        if (motivo == null || motivo.trim().isEmpty()) throw new IllegalArgumentException("Indicá el motivo");
        cerrar(c, "RECHAZADO", "LOCAL", motivo.trim(), null, usuarioId);
        bandeja.encolar(largo(c.get("empresa_par_id")), COMP_RECHAZADA, mensaje(c, motivo.trim()));
        return buscar(uuid);
    }

    /** La proponente pide retirar una propuesta todavía no confirmada; decide la árbitra. */
    @Transactional
    public Map<String, Object> retirar(String uuid, String motivo, Long usuarioId) {
        exigirRed();
        Map<String, Object> c = bloquear(uuid);
        if (!"PROPONENTE".equals(c.get("rol_propio"))) throw new IllegalArgumentException("La retira la empresa que la propuso");
        if (!"PROPUESTO".equals(c.get("estado")))
            throw new IllegalArgumentException("Solo se retira una compensación PROPUESTO (está " + c.get("estado")
                    + "); si ya se confirmó, se anula");
        cambiarEstado(c, "RETIRO_PENDIENTE", "LOCAL", motivo, null, usuarioId);
        Map<String, Object> p = mensaje(c, motivo);
        p.put("hash", texto(c.get("hash_sha256")));
        bandeja.encolar(largo(c.get("empresa_par_id")), COMP_RETIRO_PEDIDO, p);
        return buscar(uuid);
    }

    /** Reintenta aplicar una CONFIRMADO que quedó con error. Es local: funciona también con la red apagada. */
    public Map<String, Object> aplicar(String uuid, Long usuarioId) {
        Map<String, Object> c = buscar(uuid);
        if (c == null) throw new IllegalArgumentException("No existe la compensación " + uuid);
        if (!"CONFIRMADO".equals(c.get("estado")))
            throw new IllegalArgumentException("Solo se aplica una compensación CONFIRMADO (está " + c.get("estado") + ")");
        aplicarEnTransaccionPropia(uuid, usuarioId);
        return buscar(uuid);
    }

    /** Anular lo acordado: la pide cualquiera de las dos desde CONFIRMADO, APLICADO o DESCUADRE. */
    @Transactional
    public Map<String, Object> pedirAnulacion(String uuid, String motivo, Long usuarioId) {
        exigirRed();
        if (motivo == null || motivo.trim().isEmpty()) throw new IllegalArgumentException("Indicá el motivo");
        Map<String, Object> c = bloquear(uuid);
        String estado = String.valueOf(c.get("estado"));
        if (!ACORDADOS.contains(estado))
            throw new IllegalArgumentException("Solo se anula una compensación CONFIRMADO, APLICADO o DESCUADRE (está " + estado + ")");
        Long id = largo(c.get("id"));
        String problema = problemaParaAnular(id);
        if (problema != null) throw new IllegalArgumentException(problema);
        jdbc.update("update convenio.compensacion set estado_previo = ?, anulacion_par_pendiente = false where id = ?", estado, id);
        reservar(id, true);
        cambiarEstado(c, "ANULACION_PENDIENTE", "LOCAL", motivo.trim(), null, usuarioId);
        bandeja.encolar(largo(c.get("empresa_par_id")), COMP_ANULACION_PEDIDA, mensaje(c, motivo.trim()));
        return buscar(uuid);
    }

    // ------------------------------------------------------------------ recepción

    public void recibir(Long empresaParId, UUID mensajeUuid, String tipo, JsonNode p) {
        String uuid = texto(p, "uuid");
        if (uuid == null) throw new ConvenioErrorPermanente("Falta el uuid de la compensación");
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.compensacion where uuid = cast(? as uuid) for update", uuid);
        Map<String, Object> c = l.isEmpty() ? null : new HashMap<>(l.get(0));
        if (c != null && !empresaParId.equals(largo(c.get("empresa_par_id"))))
            throw new ConvenioErrorPermanente("La compensación " + uuid + " no es de esta empresa");
        switch (tipo) {
            case COMP_PROPUESTA:
                recibirPropuesta(empresaParId, mensajeUuid, p, c);
                return;
            case COMP_RETIRO_PEDIDO:
                recibirRetiro(empresaParId, mensajeUuid, p, c);
                return;
            default:
                break;
        }
        if (c == null) throw new IllegalStateException("Todavía no tengo la compensación " + uuid + "; reintentar");
        String estado = String.valueOf(c.get("estado"));
        boolean proponente = "PROPONENTE".equals(c.get("rol_propio"));
        switch (tipo) {
            case COMP_CONFIRMADA:
                if (!proponente) throw new ConvenioErrorPermanente("La confirmación la manda la árbitra");
                if ("PROPUESTO".equals(estado) || "RETIRO_PENDIENTE".equals(estado)) {
                    cambiarEstado(c, "CONFIRMADO", "PAR", "RETIRO_PENDIENTE".equals(estado)
                            ? "retiro tardío: la otra empresa ya había confirmado" : null, mensajeUuid, null);
                    aplicarDespuesDelCommit(uuid, null);
                } else if ("RECHAZADO".equals(estado) || "RETIRADO".equals(estado)) {
                    marcarDescuadre(c, "Llegó una confirmación sobre una compensación " + estado, mensajeUuid);
                } else {
                    evento(largo(c.get("id")), estado, estado, "PAR", "confirmación duplicada", mensajeUuid, null);
                }
                return;
            case COMP_RECHAZADA:
            case COMP_RETIRADA:
                if (proponente && ("PROPUESTO".equals(estado) || "RETIRO_PENDIENTE".equals(estado)))
                    cerrar(c, COMP_RECHAZADA.equals(tipo) ? "RECHAZADO" : "RETIRADO", "PAR", texto(p, "motivo"), mensajeUuid, null);
                else evento(largo(c.get("id")), estado, estado, "PAR", tipo + " ignorado", mensajeUuid, null);
                return;
            case COMP_ANULACION_PEDIDA:
                recibirPedidoAnulacion(c, estado, proponente, mensajeUuid, texto(p, "motivo"));
                return;
            case COMP_ANULADA:
                if ("ANULACION_PENDIENTE".equals(estado)) {
                    revertirLocal(c, "anulación confirmada por la otra empresa");
                    cerrar(c, "ANULADO", "PAR", texto(p, "motivo"), mensajeUuid, null);
                } else if (!"ANULADO".equals(estado)) {
                    marcarDescuadre(c, "Llegó una anulación confirmada sobre una compensación " + estado, mensajeUuid);
                }
                return;
            case COMP_ANULACION_RECHAZADA:
                if ("ANULACION_PENDIENTE".equals(estado)) volverDeAnulacion(c, texto(p, "motivo"), mensajeUuid);
                else evento(largo(c.get("id")), estado, estado, "PAR", "rechazo de anulación ignorado", mensajeUuid, null);
                return;
            default:
                throw new ConvenioErrorPermanente("Tipo de envío no soportado: " + tipo);
        }
    }

    private void recibirPropuesta(Long empresaParId, UUID mensajeUuid, JsonNode p, Map<String, Object> existente) {
        String uuid = texto(p, "uuid");
        String hash = texto(p, "hash");
        if (existente != null) {
            if (Boolean.TRUE.equals(existente.get("lapida"))) {
                bandeja.encolar(empresaParId, COMP_RETIRADA, mensaje(existente, "la propuesta ya se había retirado"));
                return;
            }
            if (!texto(existente.get("hash_sha256")).equals(hash))
                throw new ConvenioErrorPermanente("Ya existe la compensación " + uuid + " con otros datos");
            reenviarRespuesta(existente);
            return;
        }
        Map<String, Object> par = jdbc.queryForMap("select ruc from convenio.empresa_par where id = ?", empresaParId);
        String rucP = texto(p, "rucProponente"), rucA = texto(p, "rucArbitra");
        if (!String.valueOf(par.get("ruc")).equals(rucP) || !rucPropio.equals(rucA))
            throw new ConvenioErrorPermanente("Los RUC de la compensación no son los de estas dos empresas");
        List<Item> items = new ArrayList<>();
        if (p.has("items")) for (JsonNode n : p.get("items")) items.add(new Item(texto(n, "deuda"), new BigDecimal(texto(n, "monto"))));
        String iso = String.valueOf(texto(p, "monedaIso")).toUpperCase();
        BigDecimal monto = new BigDecimal(texto(p, "monto"));
        if (!hash(uuid, rucP, rucA, iso, monto, items).equals(hash))
            throw new ConvenioErrorPermanente("El hash de la compensación no coincide con sus datos");
        String motivo = null;
        List<Map<String, Object>> ds = null;
        try {
            ds = bloquearDeudas(items);
            String isoLocal = validarItems(empresaParId, items, ds, null);
            if (!isoLocal.equals(iso)) motivo = "moneda distinta a la de las deudas";
            else if (totalLado(items, ds, "ACREEDORA").compareTo(monto) != 0) motivo = "el monto no coincide con los ítems";
        } catch (IllegalArgumentException e) {
            motivo = e.getMessage();
        }
        Long id = jdbc.queryForObject("insert into convenio.compensacion (uuid, empresa_par_id, rol_propio, moneda_iso, monto,"
                + " estado, hash_sha256, vence_en) values (cast(? as uuid),?,'ARBITRA',?,?,?,?,?) returning id", Long.class,
                uuid, empresaParId, iso, monto, motivo == null ? "PROPUESTO" : "RECHAZADO", hash,
                LocalDateTime.now().plusHours(horasRespuesta));
        if (motivo == null) {
            insertarItems(id, items, ds);
            evento(id, null, "PROPUESTO", "PAR", null, mensajeUuid, null);
        } else {
            evento(id, null, "RECHAZADO", "PAR", "rechazo automático: " + motivo, mensajeUuid, null);
            Map<String, Object> c = jdbc.queryForMap("select * from convenio.compensacion where id = ?", id);
            bandeja.encolar(empresaParId, COMP_RECHAZADA, mensaje(c, motivo));
        }
    }

    private void recibirRetiro(Long empresaParId, UUID mensajeUuid, JsonNode p, Map<String, Object> c) {
        String uuid = texto(p, "uuid");
        if (c == null) {
            // Nunca la guardé (hash inválido, RUC ajeno o no llegó): lápida para que un reintento no la procese.
            String hash = texto(p, "hash");
            Long id = jdbc.queryForObject("insert into convenio.compensacion (uuid, empresa_par_id, rol_propio, estado,"
                            + " hash_sha256, lapida) values (cast(? as uuid),?,'ARBITRA','RETIRADO',?,true) returning id", Long.class,
                    uuid, empresaParId, hash == null || hash.length() != 64 ? String.format("%064d", 0) : hash);
            evento(id, null, "RETIRADO", "PAR", "retiro de una propuesta que no se había registrado", mensajeUuid, null);
            bandeja.encolar(empresaParId, COMP_RETIRADA, mensaje(jdbc.queryForMap("select * from convenio.compensacion where id = ?", id), null));
            return;
        }
        if ("PROPONENTE".equals(c.get("rol_propio"))) throw new ConvenioErrorPermanente("El retiro lo pide la proponente");
        String estado = String.valueOf(c.get("estado"));
        if ("PROPUESTO".equals(estado)) {
            cerrar(c, "RETIRADO", "PAR", texto(p, "motivo"), mensajeUuid, null);
            bandeja.encolar(empresaParId, COMP_RETIRADA, mensaje(c, null));
        } else {
            evento(largo(c.get("id")), estado, estado, "PAR", "retiro tardío", mensajeUuid, null);
            reenviarRespuesta(c);
        }
    }

    /** Lo último que esta base (árbitra) le dijo a la proponente, para que converja. */
    private void reenviarRespuesta(Map<String, Object> c) {
        String estado = String.valueOf(c.get("estado"));
        Long par = largo(c.get("empresa_par_id"));
        switch (estado) {
            case "RECHAZADO":
                bandeja.encolar(par, COMP_RECHAZADA, mensaje(c, texto(c.get("motivo"))));
                break;
            case "RETIRADO":
                bandeja.encolar(par, COMP_RETIRADA, mensaje(c, null));
                break;
            case "CONFIRMADO":
            case "APLICADO":
            case "DESCUADRE":
            case "ANULACION_PENDIENTE":
                bandeja.encolar(par, COMP_CONFIRMADA, mensaje(c, null));
                break;
            case "ANULADO":
                bandeja.encolar(par, COMP_CONFIRMADA, mensaje(c, null));
                bandeja.encolar(par, COMP_ANULADA, mensaje(c, null));
                break;
            default:
                break; // PROPUESTO: todavía no hay respuesta
        }
    }

    private void recibirPedidoAnulacion(Map<String, Object> c, String estado, boolean proponente, UUID mensajeUuid, String motivo) {
        Long id = largo(c.get("id"));
        Long par = largo(c.get("empresa_par_id"));
        if (ACORDADOS.contains(estado)) {
            String problema = problemaParaAnular(id);
            if (problema != null) {
                evento(id, estado, estado, "PAR", "anulación rechazada: " + problema, mensajeUuid, null);
                bandeja.encolar(par, COMP_ANULACION_RECHAZADA, mensaje(c, problema));
                return;
            }
            revertirLocal(c, "anulación pedida por la otra empresa");
            cerrar(c, "ANULADO", "PAR", motivo, mensajeUuid, null);
            bandeja.encolar(par, COMP_ANULADA, mensaje(c, motivo));
        } else if ("ANULACION_PENDIENTE".equals(estado)) {
            if (proponente) {
                // Cruzado: decide la árbitra. Si después rechaza el mío, atiendo este como pedido simple.
                jdbc.update("update convenio.compensacion set anulacion_par_pendiente = true where id = ?", id);
                evento(id, estado, estado, "PAR", "pedido cruzado: decide la árbitra", mensajeUuid, null);
            } else {
                revertirLocal(c, "anulación cruzada (decide la árbitra)");
                cerrar(c, "ANULADO", "PAR", motivo, mensajeUuid, null);
                bandeja.encolar(par, COMP_ANULADA, mensaje(c, motivo));
            }
        } else if ("ANULADO".equals(estado)) {
            bandeja.encolar(par, COMP_ANULADA, mensaje(c, null));
        } else if (proponente && ("PROPUESTO".equals(estado) || "RETIRO_PENDIENTE".equals(estado))) {
            // La confirmación todavía no llegó (mensajes reordenados): reintentar más tarde.
            throw new IllegalStateException("La compensación " + c.get("uuid") + " todavía no está confirmada acá; reintentar");
        } else {
            log.error("CONVENIO_COMP_DESCUADRE pedido de anulación sobre una compensación {} en {}", c.get("uuid"), estado);
            throw new ConvenioErrorPermanente("No se puede anular una compensación " + estado + " (no hubo acuerdo)");
        }
    }

    private void volverDeAnulacion(Map<String, Object> c, String motivo, UUID mensajeUuid) {
        Long id = largo(c.get("id"));
        String previo = texto(c.get("estado_previo"));
        boolean parPendiente = Boolean.TRUE.equals(c.get("anulacion_par_pendiente"));
        if ("APLICADO".equals(previo)) reservar(id, false);
        cambiarEstado(c, previo, "PAR", "anulación rechazada por la otra empresa: " + motivo, mensajeUuid, null);
        log.warn("CONVENIO_COMP_ANULACION_RECHAZADA compensación {}: {}", c.get("uuid"), motivo);
        if (parPendiente) {
            // Había llegado el pedido cruzado de la árbitra: ahora se atiende como pedido simple.
            jdbc.update("update convenio.compensacion set anulacion_par_pendiente = false where id = ?", id);
            recibirPedidoAnulacion(c, previo, true, mensajeUuid, "pedido de la otra empresa recibido durante el cruce");
        }
    }

    // ------------------------------------------------------------------ aplicar

    private void aplicarDespuesDelCommit(String uuid, Long usuarioId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    aplicarEnTransaccionPropia(uuid, usuarioId);
                }
            });
        } else {
            aplicarEnTransaccionPropia(uuid, usuarioId);
        }
    }

    /** Aplica en su transacción (todos los ítems o ninguno). Si falla, deja el error y la compensación CONFIRMADO. */
    void aplicarEnTransaccionPropia(String uuid, Long usuarioId) {
        try {
            txNueva.executeWithoutResult(s -> aplicarInterno(uuid, usuarioId));
        } catch (DescuadreAlAplicar e) {
            txNueva.executeWithoutResult(s -> {
                Map<String, Object> c = bloquear(uuid);
                if ("CONFIRMADO".equals(c.get("estado"))) marcarDescuadre(c, e.getMessage(), null);
            });
        } catch (RuntimeException e) {
            log.warn("CONVENIO_COMP_SIN_APLICAR compensación {}: {}", uuid, e.getMessage());
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            txNueva.executeWithoutResult(s -> jdbc.update("update convenio.compensacion set error_aplicacion = ?,"
                    + " actualizado_en = now() where uuid = cast(? as uuid) and estado = 'CONFIRMADO'",
                    msg.substring(0, Math.min(500, msg.length())), uuid));
        }
    }

    static class DescuadreAlAplicar extends RuntimeException {
        DescuadreAlAplicar(String m) {
            super(m);
        }
    }

    private void aplicarInterno(String uuid, Long usuarioId) {
        Map<String, Object> c = bloquear(uuid);
        if (!"CONFIRMADO".equals(c.get("estado"))) return;
        Long id = largo(c.get("id"));
        List<Map<String, Object>> items = jdbc.queryForList("select i.*, d.uuid::text as deuda_uuid from convenio.compensacion_item i"
                + " join convenio.deuda_empresa d on d.id = i.deuda_id where i.compensacion_id = ? order by i.deuda_id", id);
        Map<String, Object> par = jdbc.queryForMap("select cliente_id, proveedor_id from convenio.empresa_par where id = ?",
                c.get("empresa_par_id"));
        // Fase 1: validar todo sin escribir.
        Map<Long, Map<String, Object>> deudaDe = new HashMap<>();
        for (Map<String, Object> it : items) {
            Map<String, Object> d = jdbc.queryForMap("select * from convenio.deuda_empresa where id = ? for update", it.get("deuda_id"));
            deudaDe.put(largo(it.get("id")), d);
            BigDecimal m = (BigDecimal) it.get("monto");
            if (m.compareTo(movimientos.saldoAbierto(d)) > 0)
                throw new DescuadreAlAplicar("La deuda " + d.get("uuid") + " ya no tiene saldo para compensar " + m.toPlainString());
            if ("ACREEDORA".equals(d.get("rol_propio"))) {
                if (par.get("cliente_id") == null)
                    throw new IllegalStateException("Falta el cliente de la empresa par (cliente_id): cargalo y aplicá de nuevo");
            } else {
                Long spId = largo(d.get("solicitud_pago_id"));
                if (spId == null) throw new IllegalStateException("La deuda " + d.get("uuid") + " no tiene solicitud de pago");
                List<Map<String, Object>> sp = jdbc.queryForList("select estado::text as estado, moneda_id from operaciones.solicitud_pago"
                        + " where id = ?", spId);
                if (sp.isEmpty()) throw new IllegalStateException("No existe la solicitud de pago " + spId);
                if ("CANCELADO".equals(sp.get(0).get("estado")) || "DEVUELTO".equals(sp.get(0).get("estado")))
                    throw new IllegalStateException("La solicitud de pago " + spId + " está " + sp.get(0).get("estado"));
                Moneda mon = deudas.resolverMoneda(String.valueOf(d.get("moneda_iso")));
                if (mon == null || !mon.getId().equals(largo(sp.get(0).get("moneda_id"))))
                    throw new IllegalStateException("La solicitud de pago " + spId + " no está en " + d.get("moneda_iso"));
            }
        }
        // Fase 2: escribir.
        for (Map<String, Object> it : items) {
            Map<String, Object> d = deudaDe.get(largo(it.get("id")));
            BigDecimal m = (BigDecimal) it.get("monto");
            if ("ACREEDORA".equals(d.get("rol_propio"))) {
                BigDecimal cot = d.get("cotizacion_aplicada") != null ? (BigDecimal) d.get("cotizacion_aplicada") : BigDecimal.ONE;
                BigDecimal gs = m.compareTo(movimientos.saldoAbierto(d)) == 0 ? restoExactoGs(d, cot)
                        : m.multiply(cot).setScale(0, RoundingMode.HALF_UP);
                MovimientoCliente plantilla = new MovimientoCliente();
                plantilla.setDescripcion(corto("Compensación convenio · comp " + uuid + " · deuda " + d.get("uuid")));
                plantilla.setCotizacion(cot);
                Long movId = cuentaCliente.registrar(largo(par.get("cliente_id")), MovimientoClienteTipo.PAGO, gs, plantilla, null).getId();
                jdbc.update("update convenio.compensacion_item set movimiento_cliente_id = ?, monto_gs_asentado = ? where id = ?",
                        movId, gs, it.get("id"));
            } else {
                Long spId = largo(d.get("solicitud_pago_id"));
                Map<String, Object> sp = jdbc.queryForMap("select estado::text as estado, coalesce(monto_pagado,0) as pagado,"
                        + " monto_total from operaciones.solicitud_pago where id = ? for update", spId);
                BigDecimal nuevo = ((BigDecimal) sp.get("pagado")).add(m);
                String est = nuevo.compareTo((BigDecimal) sp.get("monto_total")) >= 0 ? "CONCLUIDO" : "PARCIAL";
                jdbc.update("update operaciones.solicitud_pago set monto_pagado = ?, estado = cast(? as operaciones.solicitud_pago_estado),"
                        + " observaciones = coalesce(observaciones, '') || ? where id = ?", nuevo, est,
                        " · Compensación convenio " + m.toPlainString() + " (comp " + uuid + ")", spId);
                jdbc.update("update convenio.compensacion_item set solicitud_pago_id = ?, monto_pagado_aplicado = ?,"
                        + " estado_sp_previo = ? where id = ?", spId, m, sp.get("estado"), it.get("id"));
            }
            jdbc.update("update convenio.compensacion_item set aplicado_en = now(), reserva_activa = false where id = ?", it.get("id"));
        }
        jdbc.update("update convenio.compensacion set aplicado_en = now(), error_aplicacion = null where id = ?", id);
        cambiarEstado(c, "APLICADO", "LOCAL", null, null, usuarioId);
    }

    /**
     * Gs para dejar en cero la cuenta del cliente por esta deuda: el CARGO menos lo ya bajado por pagos conciliados
     * (netos de devoluciones vigentes) y compensaciones aplicadas, cada uno por el importe con que se asentó.
     */
    BigDecimal restoExactoGs(Map<String, Object> d, BigDecimal cot) {
        BigDecimal cargo = jdbc.queryForObject("select monto from financiero.movimiento_cliente where id = ?", BigDecimal.class,
                d.get("movimiento_cliente_id"));
        BigDecimal bajado = BigDecimal.ZERO;
        for (Map<String, Object> m : jdbc.queryForList("select v.monto, v.tipo, v.lado, v.estado, o.tipo as tipo_orig"
                + " from convenio.deuda_movimiento v left join convenio.deuda_movimiento o on o.id = v.devuelve_id"
                + " where v.deuda_id = ?", d.get("id"))) {
            BigDecimal gs = ((BigDecimal) m.get("monto")).multiply(cot).setScale(0, RoundingMode.HALF_UP);
            if ("PAGO".equals(m.get("tipo")) && "ARBITRO".equals(m.get("lado")) && "CONCILIADO".equals(m.get("estado")))
                bajado = bajado.add(gs);
            else if ("DEVOLUCION".equals(m.get("tipo")) && "EMISOR".equals(m.get("lado")) && "PAGO".equals(m.get("tipo_orig"))
                    && !"ANULADO".equals(m.get("estado")))
                bajado = bajado.subtract(gs);
        }
        bajado = bajado.add(jdbc.queryForObject("select coalesce(sum(monto_gs_asentado), 0) from convenio.compensacion_item"
                + " where deuda_id = ? and aplicado_en is not null and revertido_en is null", BigDecimal.class, d.get("id")));
        BigDecimal resto = cargo.subtract(bajado);
        if (resto.signum() <= 0) throw new DescuadreAlAplicar("La cuenta del cliente ya no tiene saldo por la deuda " + d.get("uuid"));
        return resto;
    }

    /** Revierte solo lo que esta base asentó (ítems aplicados y no revertidos), por el importe exacto. */
    private void revertirLocal(Map<String, Object> c, String motivo) {
        Long id = largo(c.get("id"));
        Map<String, Object> par = jdbc.queryForMap("select cliente_id from convenio.empresa_par where id = ?", c.get("empresa_par_id"));
        for (Map<String, Object> it : jdbc.queryForList("select * from convenio.compensacion_item where compensacion_id = ?"
                + " and aplicado_en is not null and revertido_en is null order by deuda_id", id)) {
            if (it.get("movimiento_cliente_id") != null) {
                BigDecimal cot = jdbc.queryForObject("select cotizacion from financiero.movimiento_cliente where id = ?",
                        BigDecimal.class, it.get("movimiento_cliente_id"));
                MovimientoCliente plantilla = new MovimientoCliente();
                plantilla.setDescripcion(corto("Reversión compensación convenio · comp " + c.get("uuid") + " · " + motivo));
                plantilla.setCotizacion(cot);
                // La compensación asentó un PAGO (baja la deuda del cliente): se revierte con AJUSTE_POSITIVO (la sube).
                cuentaCliente.registrar(largo(par.get("cliente_id")), MovimientoClienteTipo.AJUSTE_POSITIVO,
                        (BigDecimal) it.get("monto_gs_asentado"), plantilla, null);
            }
            if (it.get("solicitud_pago_id") != null) {
                BigDecimal m = (BigDecimal) it.get("monto_pagado_aplicado");
                String previo = texto(it.get("estado_sp_previo"));
                jdbc.update("update operaciones.solicitud_pago set monto_pagado = greatest(coalesce(monto_pagado, 0) - ?, 0),"
                                + " estado = cast(case when coalesce(monto_pagado, 0) - ? > 0 then 'PARCIAL' else ? end"
                                + " as operaciones.solicitud_pago_estado), observaciones = coalesce(observaciones, '') || ? where id = ?",
                        m, m, "PARCIAL".equals(previo) || "CONCLUIDO".equals(previo) || previo == null ? "PENDIENTE" : previo,
                        " · Compensación revertida (comp " + c.get("uuid") + ")", it.get("solicitud_pago_id"));
            }
            jdbc.update("update convenio.compensacion_item set revertido_en = now() where id = ?", it.get("id"));
        }
        jdbc.update("update convenio.compensacion set revertido_en = now() where id = ? and aplicado_en is not null", id);
    }

    // ------------------------------------------------------------------ vencidos y consultas

    /** Reenvía el último mensaje de lo que espera a la otra empresa y avisa una vez; reintenta aplicar las CONFIRMADO. */
    public int avisarVencidos() {
        if (!config.habilitada()) return 0;
        // Ventana del desvío 1 (aplicar después del commit del acuerdo): si el proceso cayó entre el acuerdo y el aplicar,
        // queda CONFIRMADO sin aplicar. Se reintenta en cada pasada, sin esperar el vencimiento.
        for (String u : jdbc.queryForList("select uuid::text from convenio.compensacion where estado = 'CONFIRMADO'"
                + " and actualizado_en < now() - interval '2 minutes'", String.class))
            aplicarEnTransaccionPropia(u, null);
        List<Map<String, Object>> l = jdbc.queryForList("select uuid::text as uuid from convenio.compensacion where estado in"
                + " ('PROPUESTO','RETIRO_PENDIENTE','CONFIRMADO','DESCUADRE','ANULACION_PENDIENTE') and vence_en < now()");
        int n = 0;
        for (Map<String, Object> x : l) {
            String uuid = String.valueOf(x.get("uuid"));
            Boolean avisado = txNueva.execute(s -> {
                Map<String, Object> c = bloquear(uuid);
                Long par = largo(c.get("empresa_par_id"));
                String est = String.valueOf(c.get("estado"));
                boolean prop = "PROPONENTE".equals(c.get("rol_propio"));
                if ("PROPUESTO".equals(est) && !prop) return false; // espera una decisión propia, no de la otra
                if ("PROPUESTO".equals(est)) bandeja.encolar(par, COMP_PROPUESTA, propuestaDe(c));
                else if ("RETIRO_PENDIENTE".equals(est)) {
                    Map<String, Object> p = mensaje(c, null);
                    p.put("hash", texto(c.get("hash_sha256")));
                    bandeja.encolar(par, COMP_RETIRO_PEDIDO, p);
                } else if ("ANULACION_PENDIENTE".equals(est)) bandeja.encolar(par, COMP_ANULACION_PEDIDA, mensaje(c, texto(c.get("motivo"))));
                if (c.get("avisado_en") == null) {
                    log.warn("CONVENIO_COMP_VENCIDA compensación {} en {} sin resolver", uuid, est);
                    jdbc.update("update convenio.compensacion set avisado_en = now() where id = ?", c.get("id"));
                }
                return true;
            });
            if ("CONFIRMADO".equals(buscar(uuid).get("estado"))) aplicarEnTransaccionPropia(uuid, null);
            if (Boolean.TRUE.equals(avisado)) n++;
        }
        return n;
    }

    /** Al arrancar: si la red está apagada y hay compensaciones sin estado final, alerta (sus deudas quedan congeladas). */
    public List<Map<String, Object>> pendientes() {
        return jdbc.queryForList("select c.uuid::text as uuid, c.empresa_par_id, c.rol_propio, c.estado, c.moneda_iso, c.monto,"
                + " c.error_aplicacion, c.creado_en from convenio.compensacion c where c.estado in"
                + " ('PROPUESTO','RETIRO_PENDIENTE','CONFIRMADO','DESCUADRE','ANULACION_PENDIENTE') order by c.id");
    }

    public void alertarSiRedApagada() {
        if (config.habilitada()) return;
        List<Map<String, Object>> p = pendientes();
        if (!p.isEmpty())
            log.error("CONVENIO_COMP_PENDIENTES_RED_APAGADA {} compensaciones sin resolver con la red apagada (deudas congeladas): {}",
                    p.size(), p);
    }

    public List<Map<String, Object>> listar(Long empresaParId, String estado) {
        return jdbc.queryForList("select id, uuid::text as uuid, empresa_par_id, rol_propio, moneda_iso, monto, estado,"
                + " estado_previo, error_aplicacion, aplicado_en, revertido_en, motivo, creado_en, actualizado_en"
                + " from convenio.compensacion where not lapida and (cast(? as bigint) is null or empresa_par_id = cast(? as bigint))"
                + " and (cast(? as varchar) is null or estado = cast(? as varchar)) order by id desc limit 500",
                empresaParId, empresaParId, estado, estado);
    }

    public Map<String, Object> buscar(String uuid) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.compensacion where uuid = cast(? as uuid)", uuid);
        if (l.isEmpty()) return null;
        Map<String, Object> c = new LinkedHashMap<>(l.get(0));
        c.put("uuid", String.valueOf(c.get("uuid")));
        c.put("items", jdbc.queryForList("select d.uuid::text as deuda, d.rol_propio, i.monto, i.reserva_activa, i.monto_gs_asentado,"
                + " i.monto_pagado_aplicado, i.aplicado_en, i.revertido_en from convenio.compensacion_item i"
                + " join convenio.deuda_empresa d on d.id = i.deuda_id where i.compensacion_id = ? order by i.id", c.get("id")));
        return c;
    }

    // ------------------------------------------------------------------ auxiliares

    /** Bloquea las deudas en orden de id (evita interbloqueos) y las devuelve en el orden de los ítems. */
    private List<Map<String, Object>> bloquearDeudas(List<Item> items) {
        List<String> uuids = new ArrayList<>();
        for (Item it : items) {
            if (it == null || it.deuda == null) throw new IllegalArgumentException("Ítem sin deuda");
            uuids.add(it.deuda.toLowerCase());
        }
        if (new HashSet<>(uuids).size() != uuids.size()) throw new IllegalArgumentException("Una deuda está repetida");
        Map<String, Map<String, Object>> por = new HashMap<>();
        List<String> ordenados = new ArrayList<>(uuids);
        Collections.sort(ordenados);
        for (String u : ordenados) {
            List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_empresa where uuid = cast(? as uuid) for update", u);
            if (l.isEmpty()) throw new IllegalArgumentException("No existe la deuda " + u);
            por.put(u, l.get(0));
        }
        List<Map<String, Object>> r = new ArrayList<>();
        for (String u : uuids) r.add(por.get(u));
        return r;
    }

    /** Reglas comunes al proponer, recibir y confirmar. Devuelve la moneda. compensacionId: la propia (no es «otra reserva»). */
    private String validarItems(Long empresaParId, List<Item> items, List<Map<String, Object>> ds, Long compensacionId) {
        String iso = null;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            Map<String, Object> d = ds.get(i);
            Long id = largo(d.get("id"));
            if (!empresaParId.equals(largo(d.get("empresa_par_id"))))
                throw new IllegalArgumentException("La deuda " + d.get("uuid") + " es de otra empresa");
            if (!"APLICADO".equals(d.get("estado")))
                throw new IllegalArgumentException("La deuda " + d.get("uuid") + " no está aplicada (" + d.get("estado") + ")");
            if (d.get("manual_desde") != null) throw new IllegalArgumentException("La deuda " + d.get("uuid") + " pasó a manual");
            String di = String.valueOf(d.get("moneda_iso"));
            if (iso == null) iso = di;
            else if (!iso.equals(di)) throw new IllegalArgumentException("Todas las deudas tienen que ser de la misma moneda");
            if (it.monto == null || it.monto.signum() <= 0) throw new IllegalArgumentException("Monto inválido en " + d.get("uuid"));
            DeudaHash.montoValido(it.monto, di);
            if (movimientos.tieneMovimientosAbiertos(id))
                throw new IllegalArgumentException("La deuda " + d.get("uuid") + " tiene un pago o desembolso sin resolver con la otra empresa");
            if (reservada(id, compensacionId))
                throw new IllegalArgumentException("La deuda " + d.get("uuid") + " ya está en otra compensación en curso");
            BigDecimal ab = movimientos.saldoAbierto(d);
            if (it.monto.compareTo(ab) > 0)
                throw new IllegalArgumentException("La deuda " + d.get("uuid") + " tiene " + ab.toPlainString() + " abiertos y se pide "
                        + it.monto.toPlainString());
        }
        BigDecimal deudora = totalLado(items, ds, "DEUDORA"), acreedora = totalLado(items, ds, "ACREEDORA");
        if (deudora.signum() <= 0 || deudora.compareTo(acreedora) != 0)
            throw new IllegalArgumentException("Lo que se compensa de cada lado tiene que ser igual (debemos "
                    + deudora.toPlainString() + ", nos deben " + acreedora.toPlainString() + ")");
        return iso;
    }

    private static BigDecimal totalLado(List<Item> items, List<Map<String, Object>> ds, String rol) {
        BigDecimal t = BigDecimal.ZERO;
        for (int i = 0; i < items.size(); i++) if (rol.equals(ds.get(i).get("rol_propio"))) t = t.add(items.get(i).monto);
        return escala(t);
    }

    private boolean reservada(Long deudaId, Long salvoCompensacion) {
        Integer n = jdbc.queryForObject("select count(*) from convenio.compensacion_item where deuda_id = ? and reserva_activa"
                + " and (cast(? as bigint) is null or compensacion_id <> cast(? as bigint))", Integer.class, deudaId,
                salvoCompensacion, salvoCompensacion);
        return n != null && n > 0;
    }

    private void insertarItems(Long compId, List<Item> items, List<Map<String, Object>> ds) {
        for (int i = 0; i < items.size(); i++)
            jdbc.update("insert into convenio.compensacion_item (compensacion_id, deuda_id, monto) values (?,?,?)",
                    compId, ds.get(i).get("id"), escala(items.get(i).monto));
    }

    private void reservar(Long compId, boolean activa) {
        jdbc.update("update convenio.compensacion_item set reserva_activa = ? where compensacion_id = ?", activa, compId);
    }

    /** Por qué no se puede anular en esta base (null si se puede). */
    private String problemaParaAnular(Long compId) {
        // FOR UPDATE sobre las deudas (mismo orden que pagar/desembolsar): un pago concurrente espera y después ve la reserva,
        // o la anulación espera y ve el movimiento abierto. Sin esto, los dos pasaban a la vez.
        for (Map<String, Object> d : jdbc.queryForList("select d.id, d.uuid::text as uuid, d.manual_desde from convenio.deuda_empresa d"
                + " where d.id in (select i.deuda_id from convenio.compensacion_item i where i.compensacion_id = ?) order by d.id for update", compId)) {
            if (d.get("manual_desde") != null) return "La deuda " + d.get("uuid") + " pasó a manual: se corrige a mano";
            if (movimientos.tieneMovimientosAbiertos(largo(d.get("id"))))
                return "La deuda " + d.get("uuid") + " tiene un pago o desembolso sin resolver";
            if (reservada(largo(d.get("id")), compId)) return "La deuda " + d.get("uuid") + " está en otra compensación en curso";
        }
        return null;
    }

    private List<Item> itemsDe(Long compId) {
        List<Item> r = new ArrayList<>();
        for (Map<String, Object> m : jdbc.queryForList("select d.uuid::text as deuda, i.monto from convenio.compensacion_item i"
                + " join convenio.deuda_empresa d on d.id = i.deuda_id where i.compensacion_id = ? order by i.id", compId))
            r.add(new Item(String.valueOf(m.get("deuda")), (BigDecimal) m.get("monto")));
        return r;
    }

    private Map<String, Object> propuestaDe(Map<String, Object> c) {
        Map<String, Object> par = jdbc.queryForMap("select ruc from convenio.empresa_par where id = ?", c.get("empresa_par_id"));
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", String.valueOf(c.get("uuid")));
        p.put("rucProponente", rucPropio);
        p.put("rucArbitra", String.valueOf(par.get("ruc")));
        p.put("monedaIso", c.get("moneda_iso"));
        p.put("monto", ((BigDecimal) c.get("monto")).toPlainString());
        List<Map<String, String>> pi = new ArrayList<>();
        for (Item it : itemsDe(largo(c.get("id")))) {
            Map<String, String> x = new LinkedHashMap<>();
            x.put("deuda", it.deuda.toLowerCase());
            x.put("monto", escala(it.monto).toPlainString());
            pi.add(x);
        }
        p.put("items", pi);
        p.put("hash", texto(c.get("hash_sha256")));
        return p;
    }

    private Map<String, Object> mensaje(Map<String, Object> c, String motivo) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", String.valueOf(c.get("uuid")));
        if (motivo != null) p.put("motivo", motivo);
        return p;
    }

    /** Estado final que libera las deudas. */
    private void cerrar(Map<String, Object> c, String estado, String origen, String motivo, UUID mensajeUuid, Long usuarioId) {
        reservar(largo(c.get("id")), false);
        cambiarEstado(c, estado, origen, motivo, mensajeUuid, usuarioId);
    }

    private void marcarDescuadre(Map<String, Object> c, String motivo, UUID mensajeUuid) {
        log.error("CONVENIO_COMP_DESCUADRE compensación {}: {}", c.get("uuid"), motivo);
        reservar(largo(c.get("id")), true);
        cambiarEstado(c, "DESCUADRE", mensajeUuid == null ? "LOCAL" : "PAR", motivo, mensajeUuid, null);
    }

    private void cambiarEstado(Map<String, Object> c, String nuevo, String origen, String detalle, UUID mensajeUuid, Long usuarioId) {
        Long id = largo(c.get("id"));
        String anterior = String.valueOf(c.get("estado"));
        jdbc.update("update convenio.compensacion set estado = ?, motivo = coalesce(?, motivo), version = version + 1,"
                + " actualizado_en = now(), vence_en = ? where id = ?", nuevo, detalle == null ? null : corto(detalle),
                LocalDateTime.now().plusHours(horasRespuesta), id);
        c.put("estado", nuevo);
        evento(id, anterior, nuevo, origen, detalle, mensajeUuid, usuarioId);
        log.info("CONVENIO_COMP {} {} -> {}", c.get("uuid"), anterior, nuevo);
    }

    private void evento(Long compId, String desde, String hasta, String origen, String detalle, UUID mensajeUuid, Long usuarioId) {
        jdbc.update("insert into convenio.compensacion_evento (compensacion_id, estado_desde, estado_hasta, origen, detalle,"
                + " mensaje_uuid, usuario_id) values (?,?,?,?,?,?,?)", compId, desde, hasta, origen,
                detalle == null ? null : corto(detalle), mensajeUuid, usuarioId);
    }

    private Map<String, Object> bloquear(String uuid) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.compensacion where uuid = cast(? as uuid) for update", uuid);
        if (l.isEmpty()) throw new IllegalArgumentException("No existe la compensación " + uuid);
        return new HashMap<>(l.get(0));
    }

    private void exigirRed() {
        if (!config.habilitada()) throw new IllegalStateException("La red de convenios está apagada");
    }

    /** Hash canónico: los dos lados lo recalculan. Ítems ordenados por uuid de deuda. */
    static String hash(String uuid, String rucProponente, String rucArbitra, String iso, BigDecimal monto, List<Item> items) {
        List<String> partes = new ArrayList<>();
        for (Item it : items) partes.add(it.deuda.toLowerCase() + ":" + escala(it.monto).toPlainString());
        Collections.sort(partes);
        String canon = uuid.toLowerCase() + "|" + rucProponente + "|" + rucArbitra + "|" + iso + "|" + escala(monto).toPlainString()
                + "|" + String.join(";", partes);
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(canon.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static BigDecimal escala(BigDecimal m) {
        return m.setScale(2, RoundingMode.HALF_UP);
    }

    private static String corto(String s) {
        return s.length() > 250 ? s.substring(0, 250) : s;
    }

    private static String texto(JsonNode p, String campo) {
        return p != null && p.hasNonNull(campo) ? p.get(campo).asText() : null;
    }

    private static String texto(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private static Long largo(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }
}
