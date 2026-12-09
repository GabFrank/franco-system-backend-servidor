package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.*;

/**
 * Cierre mensual por lote de la red de convenios (#746 F4).
 *
 * ACREEDORA (vendió a crédito a funcionarios de la empleadora): {@link #proponer} junta el remanente de las cuotas
 * de los vinculados del par, con venta en [inicio_red, corte) y anterior a la baja, que no estén en otro lote
 * vigente; lo manda (LOTE_PROPUESTO). La EMPLEADORA lo revisa: observa ítems (LOTE_OBSERVADO) o lo confirma con el
 * hash (LOTE_CONFIRMADO). Al recibir la confirmación, la acreedora revalida cada ítem y aplica en una transacción:
 * deuda CONVENIO (F2a, la empleadora la confirma sola), cuotas dadas por cobradas (reconciliar estado de la venta) y
 * LOTE_APLICADO. Si algo cambió entre la propuesta y la confirmación, saca esos ítems, sube la versión y vuelve a
 * pedir confirmación. Un lote cerrado nunca se edita: las correcciones van como AJUSTE en el lote siguiente.
 */
@Service
public class CierreConvenioService {

    private static final Logger log = LoggerFactory.getLogger(CierreConvenioService.class);

    public static final String LOTE_PROPUESTO = "LOTE_PROPUESTO";
    public static final String LOTE_OBSERVADO = "LOTE_OBSERVADO";
    public static final String LOTE_CONFIRMADO = "LOTE_CONFIRMADO";
    public static final String LOTE_APLICADO = "LOTE_APLICADO";
    public static final String LOTE_ANULACION_PEDIDA = "LOTE_ANULACION_PEDIDA";
    public static final String LOTE_ANULACION_RECHAZADA = "LOTE_ANULACION_RECHAZADA";
    public static final String LOTE_ANULADO = "LOTE_ANULADO";
    public static final Set<String> TIPOS_MENSAJE = new HashSet<>(Arrays.asList(LOTE_PROPUESTO, LOTE_OBSERVADO,
            LOTE_CONFIRMADO, LOTE_APLICADO, LOTE_ANULACION_PEDIDA, LOTE_ANULACION_RECHAZADA, LOTE_ANULADO));

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final DeudaEmpresaService deudas;
    private final ConvenioConfig config;
    private final String rucPropio;
    private final com.franco.dev.service.financiero.VentaCreditoService ventasCredito;

    public CierreConvenioService(JdbcTemplate jdbc, BandejaSalidaService bandeja, DeudaEmpresaService deudas,
                                 ConvenioConfig config, @Value("${convenio.propio.ruc:}") String rucPropio,
                                 com.franco.dev.service.financiero.VentaCreditoService ventasCredito) {
        this.ventasCredito = ventasCredito;
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.deudas = deudas;
        this.config = config;
        this.rucPropio = rucPropio;
    }

    /** uuid de la deuda CONVENIO de un lote: derivado, las dos empresas lo calculan igual. */
    public static String deudaUuid(String loteUuid, int version) {
        return UUID.nameUUIDFromBytes(("convenio-lote-deuda:" + loteUuid + ":" + version).getBytes(StandardCharsets.UTF_8)).toString();
    }

    // ================================================================== ACREEDORA

    /**
     * Arma y envía el lote MENSUAL del período. Idempotente: si ya hay uno vigente lo devuelve. Dos llamadas a la vez
     * se serializan con el lock del par. Devuelve el uuid, o null si no hay nada para cobrar.
     */
    @Transactional
    public String proponer(Long empresaParId, String periodo, boolean forzarReplica, String motivo, Long usuarioId) {
        exigirRed();
        YearMonth.parse(periodo);
        bloquearPar(empresaParId);
        Map<String, Object> par = par(empresaParId);
        List<Map<String, Object>> vigente = jdbc.queryForList("select uuid::text as uuid from convenio.lote where empresa_par_id = ?"
                + " and rol_propio = 'ACREEDORA' and tipo = 'MENSUAL' and periodo = ? and estado <> 'ANULADO'", empresaParId, periodo);
        if (!vigente.isEmpty()) return String.valueOf(vigente.get(0).get("uuid"));
        LocalDate inicioRed = inicioRed(par);
        LocalDateTime corte = LoteHash.corte(periodo, entero(par.get("dia_corte")));
        if (corte.isAfter(LocalDateTime.now()))
            throw new IllegalArgumentException("El período " + periodo + " todavía no cerró (corte " + corte + ")");
        String forzado = controlReplica(empresaParId, inicioRed.atStartOfDay(), corte, forzarReplica, motivo, usuarioId);
        return crear(par, "MENSUAL", periodo, null, inicioRed.atStartOfDay(), corte, forzado, usuarioId);
    }

    /** Lote EGRESO de un vínculo dado de baja: corte = 00:00 del día siguiente a la baja. */
    @Transactional
    public String proponerEgreso(Long empresaParId, String idRemoto, Long usuarioId) {
        exigirRed();
        bloquearPar(empresaParId);
        Map<String, Object> par = par(empresaParId);
        Map<String, Object> v = jdbc.queryForList("select fecha_baja, estado from convenio.vinculo where empresa_par_id = ? and id_remoto = ?",
                empresaParId, idRemoto).stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Vínculo inexistente: " + idRemoto));
        if (!"BAJA".equals(v.get("estado")) || v.get("fecha_baja") == null)
            throw new IllegalArgumentException("El funcionario " + idRemoto + " no está de baja");
        LocalDateTime corte = ((Timestamp) v.get("fecha_baja")).toLocalDateTime().toLocalDate().plusDays(1).atStartOfDay();
        List<Map<String, Object>> vig = jdbc.queryForList("select uuid::text as uuid from convenio.lote where empresa_par_id = ? and rol_propio = 'ACREEDORA'"
                + " and tipo = 'EGRESO' and id_remoto_funcionario = ? and corte = ? and estado <> 'ANULADO'", empresaParId, idRemoto, Timestamp.valueOf(corte));
        if (!vig.isEmpty()) return String.valueOf(vig.get(0).get("uuid"));
        LocalDate inicioRed = inicioRed(par);
        return crear(par, "EGRESO", corte.minusDays(1).toLocalDate().toString().substring(0, 7), idRemoto,
                inicioRed.atStartOfDay(), corte, null, usuarioId);
    }

    private String crear(Map<String, Object> par, String tipo, String periodo, String idRemoto, LocalDateTime inicio,
                         LocalDateTime corte, String forzado, Long usuarioId) {
        Long parId = largo(par.get("id"));
        List<LoteHash.Item> items = consumos(parId, idRemoto, inicio, corte);
        items.addAll(ajustesPendientes(parId, idRemoto));
        BigDecimal arrastre = BigDecimal.ZERO;
        if (idRemoto == null) {
            BigDecimal a = jdbc.queryForObject("select coalesce(sum(arrastre), 0) from convenio.lote where empresa_par_id = ?"
                    + " and rol_propio = 'ACREEDORA' and estado = 'APLICADO' and arrastre < 0 and not exists (select 1 from convenio.lote_item i"
                    + " join convenio.lote l2 on l2.id = i.lote_id where i.tipo = 'ARRASTRE' and l2.estado <> 'ANULADO' and l2.empresa_par_id = ?"
                    + " and i.ajuste_de_item_uuid = lote.uuid)", BigDecimal.class, parId, parId);
            if (a.signum() < 0) {
                for (Map<String, Object> l : jdbc.queryForList("select uuid::text as uuid, arrastre from convenio.lote where empresa_par_id = ?"
                        + " and rol_propio = 'ACREEDORA' and estado = 'APLICADO' and arrastre < 0 and not exists (select 1 from convenio.lote_item i"
                        + " join convenio.lote l2 on l2.id = i.lote_id where i.tipo = 'ARRASTRE' and l2.estado <> 'ANULADO' and l2.empresa_par_id = ?"
                        + " and i.ajuste_de_item_uuid = lote.uuid)", parId, parId))
                    items.add(new LoteHash.Item(UUID.randomUUID().toString(), "ARRASTRE", null, null, "Saldo del lote anterior",
                            null, null, null, null, null, (BigDecimal) l.get("arrastre"), String.valueOf(l.get("uuid"))));
            }
        }
        if (items.isEmpty()) {
            log.info("CONVENIO_LOTE par {} período {} {}: sin consumos, no se crea lote", parId, periodo, tipo);
            return null;
        }
        String uuid = UUID.randomUUID().toString();
        BigDecimal total = total(items);
        String hash = LoteHash.calcular(uuid, 1, rucPropio(), String.valueOf(par.get("ruc")), tipo, periodo, inicio, corte, "PYG", total, items);
        Long id = jdbc.queryForObject("insert into convenio.lote (uuid, empresa_par_id, rol_propio, tipo, periodo, id_remoto_funcionario,"
                        + " inicio, corte, version, estado, total, hash_sha256, forzado_motivo, usuario_id, conteo_ventas_por_sucursal)"
                        + " values (cast(? as uuid),?,'ACREEDORA',?,?,?,?,?,1,'PROPUESTO',?,?,?,?,cast(? as jsonb)) returning id", Long.class,
                uuid, parId, tipo, periodo, idRemoto, Timestamp.valueOf(inicio), Timestamp.valueOf(corte), total, hash, forzado, usuarioId,
                conteoJson(parId, idRemoto, inicio, corte));
        for (LoteHash.Item i : items) insertarItem(id, i, false, null, null, null);
        evento(id, null, "PROPUESTO", 1, "LOCAL", forzado == null ? null : "réplica forzada: " + forzado, null, usuarioId);
        bandeja.encolar(parId, LOTE_PROPUESTO, payload(id));
        return uuid;
    }

    /** A7: ventas a crédito de los vinculados del par en [inicio, corte) por sucursal (cualquier estado), antes de la baja. */
    static final String SQL_CONTEO = "select vc.sucursal_id as suc, count(distinct vc.id) as n from convenio.vinculo v"
            + " join financiero.venta_credito vc on vc.cliente_id = v.cliente_id"
            + " where v.empresa_par_id = ? and (cast(? as varchar) is null or v.id_remoto = cast(? as varchar))"
            + "   and vc.creado_en >= ? and vc.creado_en < ? and (v.fecha_baja is null or vc.creado_en < date_trunc('day', v.fecha_baja) + interval '1 day')"
            + "   and not exists (select 1 from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where i.venta_credito_id = vc.id"
            + "       and i.sucursal_id = vc.sucursal_id and i.vigente and i.tipo = 'CONSUMO' and l.estado <> 'ANULADO' and l.id <> coalesce(cast(? as bigint), -1))"
            + " group by vc.sucursal_id order by vc.sucursal_id";

    /** loteId: el lote que se recuenta (sus propias ventas cuentan); null al proponer. Las ventas de otros lotes vigentes no cuentan. */
    static Map<String, Long> conteo(JdbcTemplate jdbc, Long parId, String idRemoto, LocalDateTime inicio, LocalDateTime corte, Long loteId) {
        Map<String, Long> out = new java.util.TreeMap<>();
        for (Map<String, Object> f : jdbc.queryForList(SQL_CONTEO, parId, idRemoto, idRemoto, Timestamp.valueOf(inicio), Timestamp.valueOf(corte), loteId))
            out.put(String.valueOf(f.get("suc")), ((Number) f.get("n")).longValue());
        return out;
    }

    private String conteoJson(Long parId, String idRemoto, LocalDateTime inicio, LocalDateTime corte) {
        StringBuilder sb = new StringBuilder("{");
        conteo(jdbc, parId, idRemoto, inicio, corte, null).forEach((k, v) -> sb.append(sb.length() > 1 ? "," : "").append('"').append(k).append("\":").append(v));
        return sb.append('}').toString();
    }

    /** Remanente de las cuotas de los vinculados del par, con venta en [inicio, corte) y antes de la baja. */
    List<LoteHash.Item> consumos(Long parId, String idRemoto, LocalDateTime inicio, LocalDateTime corte) {
        List<Map<String, Object>> filas = jdbc.queryForList("select c.id as cuota_id, c.sucursal_id as cuota_suc, vc.id as vc_id,"
                + " vc.sucursal_id as vc_suc, vc.creado_en, v.id_remoto, v.documento_canonico, v.nombre_remoto,"
                + " coalesce(c.valor, 0) - coalesce(c.monto_cobrado, 0)"
                + "   - coalesce((select sum(coalesce(li.monto_moneda, li.monto)) from rrhh.liquidacion_item li join rrhh.liquidacion_sueldo ls on ls.id = li.liquidacion_id"
                + "       where li.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' and li.referencia_id = c.id and li.referencia_sucursal_id = c.sucursal_id and ls.estado <> 'ANULADA'), 0)"
                + "   - coalesce((select sum(coalesce(fi.monto_moneda, fi.monto)) from rrhh.liquidacion_final_item fi join rrhh.liquidacion_final lf on lf.id = fi.liquidacion_final_id"
                + "       where fi.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' and fi.referencia_id = c.id and fi.referencia_sucursal_id = c.sucursal_id and lf.estado <> 'ANULADA'), 0)"
                + "   as remanente"
                + " from convenio.vinculo v"
                + " join financiero.venta_credito vc on vc.cliente_id = v.cliente_id"
                + " join financiero.venta_credito_cuota c on c.venta_credito_id = vc.id and c.sucursal_id = vc.sucursal_id"
                + " where v.empresa_par_id = ? and v.estado in ('ACTIVO','SUSPENDIDO','BAJA') and (cast(? as varchar) is null or v.id_remoto = cast(? as varchar))"
                + "   and vc.creado_en >= ? and vc.creado_en < ? and (v.fecha_baja is null or vc.creado_en < date_trunc('day', v.fecha_baja) + interval '1 day')"
                + "   and vc.estado in ('ABIERTO','EN_MORA','INCOBRABLE') and c.cobro_id is null and coalesce(c.activo, true)"
                + "   and not exists (select 1 from convenio.lote_item i where i.cuota_id = c.id and i.cuota_sucursal_id = c.sucursal_id and i.vigente and i.tipo = 'CONSUMO')"
                + " order by v.id_remoto, vc.creado_en, c.id for update of c",
                parId, idRemoto, idRemoto, Timestamp.valueOf(inicio), Timestamp.valueOf(corte));
        List<LoteHash.Item> out = new ArrayList<>();
        for (Map<String, Object> f : filas) {
            BigDecimal rem = ((BigDecimal) f.get("remanente")).setScale(0, java.math.RoundingMode.HALF_UP);
            if (rem.signum() <= 0) continue;
            out.add(new LoteHash.Item(UUID.randomUUID().toString(), "CONSUMO", (String) f.get("id_remoto"),
                    (String) f.get("documento_canonico"), (String) f.get("nombre_remoto"), largo(f.get("vc_id")),
                    largo(f.get("vc_suc")), largo(f.get("cuota_id")), largo(f.get("cuota_suc")),
                    ((Timestamp) f.get("creado_en")).toLocalDateTime(), rem, null));
        }
        return out;
    }

    /**
     * AJUSTE negativo por ítems CONSUMO de lotes APLICADO cuya venta se canceló o cuya cuota se cobró en el POS después
     * (doble cobro): una sola vez por ítem.
     */
    List<LoteHash.Item> ajustesPendientes(Long parId, String idRemoto) {
        List<Map<String, Object>> filas = jdbc.queryForList("select i.item_uuid::text as item_uuid, i.id_remoto, i.documento, i.nombre,"
                + " i.venta_credito_id, i.sucursal_id, i.cuota_id, i.cuota_sucursal_id, i.fecha_venta, i.monto"
                + " from convenio.lote_item i join convenio.lote l on l.id = i.lote_id"
                + " left join financiero.venta_credito vc on vc.id = i.venta_credito_id and vc.sucursal_id = i.sucursal_id"
                + " left join financiero.venta_credito_cuota c on c.id = i.cuota_id and c.sucursal_id = i.cuota_sucursal_id"
                + " where l.empresa_par_id = ? and l.rol_propio = 'ACREEDORA' and l.estado = 'APLICADO' and i.tipo = 'CONSUMO' and i.vigente"
                + "   and (cast(? as varchar) is null or i.id_remoto = cast(? as varchar))"
                + "   and (vc.estado = 'CANCELADO' or c.cobro_id is not null)"
                + "   and not exists (select 1 from convenio.lote_item a join convenio.lote la on la.id = a.lote_id"
                + "       where a.tipo = 'AJUSTE' and a.ajuste_de_item_uuid = i.item_uuid and la.estado <> 'ANULADO')",
                parId, idRemoto, idRemoto);
        List<LoteHash.Item> out = new ArrayList<>();
        for (Map<String, Object> f : filas) {
            out.add(new LoteHash.Item(UUID.randomUUID().toString(), "AJUSTE", (String) f.get("id_remoto"), (String) f.get("documento"),
                    (String) f.get("nombre"), largo(f.get("venta_credito_id")), largo(f.get("sucursal_id")), largo(f.get("cuota_id")),
                    largo(f.get("cuota_sucursal_id")), f.get("fecha_venta") == null ? null : ((Timestamp) f.get("fecha_venta")).toLocalDateTime(),
                    ((BigDecimal) f.get("monto")).negate(), String.valueOf(f.get("item_uuid"))));
            log.warn("CONVENIO_LOTE_DOBLE_COBRO ítem {} (venta {}): ajuste negativo en el lote siguiente", f.get("item_uuid"), f.get("venta_credito_id"));
        }
        return out;
    }

    /**
     * Control de réplica (A7): cada suscripción activa tiene que haber recibido algo después del corte + 5 min. Sin
     * suscripciones visibles (instancia sin réplica) no bloquea. Forzar exige motivo y queda auditado.
     */
    String controlReplica(Long parId, LocalDateTime inicio, LocalDateTime corte, boolean forzar, String motivo, Long usuarioId) {
        List<String> atrasadas = new ArrayList<>();
        try {
            List<Map<String, Object>> subs = jdbc.queryForList("select subname, latest_end_time from pg_stat_subscription where relid is null");
            if (subs.isEmpty()) log.warn("CONVENIO_LOTE par {}: sin suscripciones de réplica visibles; el control de réplica no aplica (revisar si debería haberlas)", parId);
            for (Map<String, Object> s : subs) {
                Object t = s.get("latest_end_time");
                LocalDateTime fin = t == null ? null : ((Timestamp) t).toLocalDateTime();
                if (fin == null || fin.isBefore(corte.plusMinutes(5))) atrasadas.add(String.valueOf(s.get("subname")));
            }
        } catch (RuntimeException e) {
            log.warn("CONVENIO_LOTE no pude leer pg_stat_subscription: {}", e.getMessage());
        }
        if (atrasadas.isEmpty()) return null;
        if (!forzar) throw new IllegalStateException("Réplica sin datos posteriores al corte: " + String.join(", ", atrasadas)
                + ". Esperá a que se pongan al día o forzá con motivo.");
        if (motivo == null || motivo.trim().length() < 5) throw new IllegalArgumentException("Forzar el cierre exige un motivo");
        jdbc.update("insert into convenio.auditoria_llamada (empresa_par_id, operacion, ok, error) values (?, ?, true, ?)",
                parId, "convenioLoteProponer.forzarReplica", ("usuario " + usuarioId + ": " + motivo.trim() + " [" + String.join(",", atrasadas) + "]")
                        .substring(0, Math.min(300, ("usuario " + usuarioId + ": " + motivo.trim() + " [" + String.join(",", atrasadas) + "]").length())));
        return motivo.trim();
    }

    /** La acreedora saca un ítem observado (queda libre para otro lote) y vuelve a proponer con versión nueva. */
    @Transactional
    public Map<String, Object> retirarItem(String loteUuid, String itemUuid, String motivo, Long usuarioId) {
        exigirRed();
        Map<String, Object> l = bloquear(loteUuid, "ACREEDORA");
        String est = String.valueOf(l.get("estado"));
        if (!"PROPUESTO".equals(est) && !"OBSERVADO".equals(est))
            throw new IllegalArgumentException("No se puede cambiar un lote " + est);
        if (jdbc.update("update convenio.lote_item set vigente = false, motivo_observacion = coalesce(motivo_observacion, ?)"
                + " where lote_id = ? and item_uuid = cast(? as uuid) and vigente", motivo, largo(l.get("id")), itemUuid) != 1)
            throw new IllegalArgumentException("El ítem no está en el lote");
        reproponer(l, "ítem " + itemUuid + " retirado: " + motivo, null, usuarioId);
        return buscar(loteUuid);
    }

    /** La acreedora vuelve a mandar el lote OBSERVADO (con ítems mantenidos): versión nueva, todos PENDIENTE. */
    @Transactional
    public Map<String, Object> reproponer(String loteUuid, String motivo, Long usuarioId) {
        exigirRed();
        Map<String, Object> l = bloquear(loteUuid, "ACREEDORA");
        if (!"OBSERVADO".equals(l.get("estado")) && !"PROPUESTO".equals(l.get("estado")))
            throw new IllegalArgumentException("No se puede re-proponer un lote " + l.get("estado"));
        reproponer(l, motivo, null, usuarioId);
        return buscar(loteUuid);
    }

    private void reproponer(Map<String, Object> l, String detalle, UUID mensaje, Long usuarioId) {
        Long id = largo(l.get("id"));
        int version = entero(l.get("version")) + 1;
        jdbc.update("update convenio.lote_item set estado_empleadora = 'PENDIENTE' where lote_id = ? and vigente", id);
        List<LoteHash.Item> its = items(id, false);
        Long parId = largo(l.get("empresa_par_id"));
        if (its.isEmpty()) {
            cambiar(l, "ANULADO", "LOCAL", "sin ítems: " + detalle, mensaje, usuarioId);
            bandeja.encolar(parId, LOTE_ANULADO, Collections.singletonMap("uuid", String.valueOf(l.get("uuid_txt"))));
            return;
        }
        BigDecimal total = total(its);
        String rucPar = jdbc.queryForObject("select ruc from convenio.empresa_par where id = ?", String.class, parId);
        String hash = LoteHash.calcular(String.valueOf(l.get("uuid_txt")), version, rucPropio(), rucPar, String.valueOf(l.get("tipo")),
                String.valueOf(l.get("periodo")), ((Timestamp) l.get("inicio")).toLocalDateTime(),
                ((Timestamp) l.get("corte")).toLocalDateTime(), "PYG", total, its);
        jdbc.update("update convenio.lote set version = ?, total = ?, hash_sha256 = ?, estado = 'PROPUESTO', actualizado_en = now()"
                + " where id = ?", version, total, hash, id);
        evento(id, String.valueOf(l.get("estado")), "PROPUESTO", version, "LOCAL", detalle, mensaje, usuarioId);
        bandeja.encolar(parId, LOTE_PROPUESTO, payload(id));
    }

    /**
     * Aplica un lote CONFIRMADO de la acreedora (A4): revalida cada CONSUMO (venta abierta, cuota sin cobro en POS,
     * remanente ≥ monto). Si algo cambió, saca esos ítems y re-propone; si no, crea la deuda (o el arrastre si el total
     * queda ≤ 0), da por cobradas las cuotas y avisa LOTE_APLICADO. Todo en la transacción del llamador.
     */
    void aplicarAcreedora(Map<String, Object> l, UUID mensaje) {
        Long id = largo(l.get("id"));
        List<Map<String, Object>> cambiados = jdbc.queryForList("select i.item_uuid::text as iu from convenio.lote_item i"
                + " left join financiero.venta_credito vc on vc.id = i.venta_credito_id and vc.sucursal_id = i.sucursal_id"
                + " left join financiero.venta_credito_cuota c on c.id = i.cuota_id and c.sucursal_id = i.cuota_sucursal_id"
                + " where i.lote_id = ? and i.vigente and i.tipo = 'CONSUMO'"
                + "   and (vc.id is null or vc.estado not in ('ABIERTO','EN_MORA','INCOBRABLE') or c.cobro_id is not null"
                + "        or coalesce(c.valor,0) - coalesce(c.monto_cobrado,0)"
                + "   - coalesce((select sum(coalesce(li.monto_moneda, li.monto)) from rrhh.liquidacion_item li join rrhh.liquidacion_sueldo ls on ls.id = li.liquidacion_id"
                + "       where li.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' and li.referencia_id = c.id and li.referencia_sucursal_id = c.sucursal_id and ls.estado <> 'ANULADA'), 0)"
                + "   - coalesce((select sum(coalesce(fi.monto_moneda, fi.monto)) from rrhh.liquidacion_final_item fi join rrhh.liquidacion_final lf on lf.id = fi.liquidacion_final_id"
                + "       where fi.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' and fi.referencia_id = c.id and fi.referencia_sucursal_id = c.sucursal_id and lf.estado <> 'ANULADA'), 0)"
                + "        < i.monto)", id);
        if (!cambiados.isEmpty()) {
            jdbc.update("update convenio.lote_item set vigente = false, motivo_observacion = 'cambió antes de aplicar (venta cancelada o cobrada)'"
                    + " where lote_id = ? and item_uuid in (" + String.join(",", Collections.nCopies(cambiados.size(), "cast(? as uuid)")) + ")",
                    concat(id, cambiados));
            reproponer(l, cambiados.size() + " ítem(s) cambiaron antes de aplicar", mensaje, null);
            return;
        }
        BigDecimal total = (BigDecimal) l.get("total");
        Long parId = largo(l.get("empresa_par_id"));
        String deuda = null;
        if (total.signum() > 0) {
            deuda = deudaUuid(String.valueOf(l.get("uuid_txt")), entero(l.get("version")));
            String nombrePar = jdbc.queryForObject("select nombre from convenio.empresa_par where id = ?", String.class, parId);
            deudas.proponerDeLote(parId, deuda, total, LocalDate.now(), "Convenio funcionarios " + nombrePar + " "
                    + l.get("periodo") + ("EGRESO".equals(l.get("tipo")) ? " (egreso " + l.get("id_remoto_funcionario") + ")" : ""));
        }
        // Cuotas dadas por cobradas: estado previo de la venta guardado para la anulación.
        jdbc.update("update convenio.lote set estado = 'APLICADO' where id = ?", id); // cuenta en REMANENTE_SQL
        for (Map<String, Object> v : jdbc.queryForList("select i.venta_credito_id, i.sucursal_id, min(i.cuota_id) as cuota_id,"
                + " min(vc.estado::text) as estado from convenio.lote_item i"
                + " join financiero.venta_credito vc on vc.id = i.venta_credito_id and vc.sucursal_id = i.sucursal_id"
                + " where i.lote_id = ? and i.vigente and i.tipo = 'CONSUMO' group by i.venta_credito_id, i.sucursal_id", id)) {
            jdbc.update("update convenio.lote_item set estado_previo_venta = ? where lote_id = ? and venta_credito_id = ? and sucursal_id = ? and vigente",
                    v.get("estado"), id, v.get("venta_credito_id"), v.get("sucursal_id"));
            finalizarSiSaldada(largo(v.get("venta_credito_id")), largo(v.get("sucursal_id")), largo(v.get("cuota_id")));
        }
        jdbc.update("update convenio.lote set estado = 'APLICADO', deuda_uuid = cast(? as uuid), arrastre = ?, error_aplicacion = null,"
                + " actualizado_en = now() where id = ?", deuda, total.signum() < 0 ? total : BigDecimal.ZERO, id);
        evento(id, String.valueOf(l.get("estado")), "APLICADO", entero(l.get("version")), "LOCAL",
                total.signum() > 0 ? "deuda " + deuda : "total ≤ 0: sin deuda, arrastre " + total, mensaje, null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", String.valueOf(l.get("uuid_txt")));
        m.put("version", entero(l.get("version")));
        m.put("hash", String.valueOf(l.get("hash_sha256")).trim());
        m.put("deudaUuid", deuda);
        bandeja.encolar(parId, LOTE_APLICADO, m);
    }

    /**
     * FINALIZADO si no le queda remanente a ninguna cuota activa sin cobro en POS (planilla propia y lotes vigentes
     * restan). Mismo efecto que {@code VentaCreditoService.finalizarPorCobro}, sin crear Cobro.
     */
    private void finalizarSiSaldada(Long vcId, Long sucId, Long unaCuotaId) {
        Integer pendientes = jdbc.queryForObject("select count(*) from financiero.venta_credito_cuota c where c.venta_credito_id = ? and c.sucursal_id = ?"
                + " and c.cobro_id is null and coalesce(c.activo, true) and " + REMANENTE_SQL + " > 0", Integer.class, vcId, sucId);
        if (pendientes == null || pendientes > 0) return;
        com.franco.dev.domain.financiero.VentaCreditoCuota c = ventasCredito.cuota(unaCuotaId, sucId);
        if (c != null) ventasCredito.finalizarPorCobro(c.getVentaCredito());
    }

    /** Remanente de la cuota {@code c}: valor − cobrado parcial − planilla propia − lotes vigentes. */
    static final String REMANENTE_SQL = "(coalesce(c.valor,0) - coalesce(c.monto_cobrado,0)"
            + " - coalesce((select sum(coalesce(li.monto_moneda, li.monto)) from rrhh.liquidacion_item li join rrhh.liquidacion_sueldo ls on ls.id = li.liquidacion_id"
            + "     where li.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' and li.referencia_id = c.id and li.referencia_sucursal_id = c.sucursal_id and ls.estado <> 'ANULADA'), 0)"
            + " - coalesce((select sum(coalesce(fi.monto_moneda, fi.monto)) from rrhh.liquidacion_final_item fi join rrhh.liquidacion_final lf on lf.id = fi.liquidacion_final_id"
            + "     where fi.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' and fi.referencia_id = c.id and fi.referencia_sucursal_id = c.sucursal_id and lf.estado <> 'ANULADA'), 0)"
            + " - coalesce((select sum(i.monto) from convenio.lote_item i join convenio.lote l on l.id = i.lote_id"
            + "     where i.cuota_id = c.id and i.cuota_sucursal_id = c.sucursal_id and i.vigente and i.tipo = 'CONSUMO' and l.estado = 'APLICADO'), 0))";

    // ================================================================== anulación bilateral (A2, B1, B3)

    /**
     * La acreedora pide anular un lote APLICADO. Solo si la deuda no tiene pagos, movimientos ni compensaciones; la
     * empleadora la rechaza si algún ítem está en una liquidación no anulada (aunque sea BORRADOR). Con descuentos
     * hechos, la corrección va siempre por AJUSTE en el lote siguiente.
     */
    @Transactional
    public Map<String, Object> pedirAnulacion(String loteUuid, String motivo, Long usuarioId) {
        exigirRed();
        if (motivo == null || motivo.trim().length() < 5) throw new IllegalArgumentException("Falta el motivo");
        Map<String, Object> l = bloquear(loteUuid, "ACREEDORA");
        String est = String.valueOf(l.get("estado"));
        Long parId = largo(l.get("empresa_par_id"));
        if ("PROPUESTO".equals(est) || "OBSERVADO".equals(est)) {
            // Todavía no confirmado: se retira y se le avisa a la empleadora.
            jdbc.update("update convenio.lote_item set vigente = false where lote_id = ?", largo(l.get("id")));
            cambiar(l, "ANULADO", "LOCAL", motivo, null, usuarioId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("uuid", loteUuid);
            m.put("motivo", motivo);
            bandeja.encolar(parId, LOTE_ANULADO, m);
            return buscar(loteUuid);
        }
        if (!"APLICADO".equals(est)) throw new IllegalArgumentException("No se puede anular un lote " + est);
        String problema = deudas.problemaParaAnularDeLote(l.get("deuda_uuid") == null ? null : String.valueOf(l.get("deuda_uuid")));
        if (problema != null) throw new IllegalArgumentException("No se puede anular: " + problema);
        cambiar(l, "ANULACION_PEDIDA", "LOCAL", motivo, null, usuarioId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", loteUuid);
        m.put("version", entero(l.get("version")));
        m.put("motivo", motivo);
        bandeja.encolar(parId, LOTE_ANULACION_PEDIDA, m);
        return buscar(loteUuid);
    }

    /** Empleadora: decide la anulación con el lote tomado (serializa con armar/aprobar/pagar liquidaciones). */
    private void recibirAnulacionPedida(Map<String, Object> l, Long parId, UUID mensaje, JsonNode p) {
        String uuid = String.valueOf(l.get("uuid_txt"));
        String est = String.valueOf(l.get("estado"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", uuid);
        if ("ANULADO".equals(est)) {
            bandeja.encolar(parId, LOTE_ANULADO, m);
            return;
        }
        if (!"APLICADO".equals(est)) {
            m.put("motivo", "el lote está " + est + " en la empresa del funcionario");
            bandeja.encolar(parId, LOTE_ANULACION_RECHAZADA, m);
            return;
        }
        Long id = largo(l.get("id"));
        Integer enLiq = jdbc.queryForObject("select count(distinct i.funcionario_id) from convenio.lote_item i where i.lote_id = ? and ("
                + " exists (select 1 from rrhh.liquidacion_item li join rrhh.liquidacion_sueldo ls on ls.id = li.liquidacion_id"
                + "   where li.referencia_tipo = '" + ConvenioLoteDescuentos.REF_TIPO + "' and li.referencia_id = i.id and ls.estado <> 'ANULADA')"
                + " or exists (select 1 from rrhh.liquidacion_final_item fi join rrhh.liquidacion_final lf on lf.id = fi.liquidacion_final_id"
                + "   where fi.referencia_tipo = '" + ConvenioLoteDescuentos.REF_TIPO + "' and fi.referencia_id = i.id and lf.estado <> 'ANULADA'))",
                Integer.class, id);
        String problema = enLiq != null && enLiq > 0 ? "ya está en la liquidación de " + enLiq + " funcionario(s)"
                : deudas.problemaParaAnularDeLote(l.get("deuda_uuid") == null ? null : String.valueOf(l.get("deuda_uuid")));
        if (problema != null) {
            evento(id, est, est, entero(l.get("version")), "PAR", "anulación rechazada: " + problema, mensaje, null);
            m.put("motivo", problema);
            bandeja.encolar(parId, LOTE_ANULACION_RECHAZADA, m);
            return;
        }
        deudas.anularDeLote(l.get("deuda_uuid") == null ? null : String.valueOf(l.get("deuda_uuid")), "lote anulado de común acuerdo");
        jdbc.update("update convenio.lote_item set vigente = false where lote_id = ?", id);
        cambiar(l, "ANULADO", "PAR", texto(p, "motivo"), mensaje, null);
        bandeja.encolar(parId, LOTE_ANULADO, m);
    }

    /** Acreedora: la empleadora aceptó; revierte la deuda, libera las cuotas y devuelve las ventas a su estado previo. */
    private void anularAcreedora(Map<String, Object> l, UUID mensaje, String motivo) {
        Long id = largo(l.get("id"));
        deudas.anularDeLote(l.get("deuda_uuid") == null ? null : String.valueOf(l.get("deuda_uuid")), "lote anulado de común acuerdo");
        List<Map<String, Object>> ventas = jdbc.queryForList("select i.venta_credito_id, i.sucursal_id, min(i.cuota_id) as cuota_id,"
                + " min(i.estado_previo_venta) as previo from convenio.lote_item i where i.lote_id = ? and i.vigente and i.tipo = 'CONSUMO'"
                + " group by i.venta_credito_id, i.sucursal_id", id);
        jdbc.update("update convenio.lote_item set vigente = false where lote_id = ?", id);
        cambiar(l, "ANULADO", "PAR", motivo, mensaje, null);
        for (Map<String, Object> v : ventas) {
            Object previo = v.get("previo");
            if (previo == null || "FINALIZADO".equals(previo)) continue;
            Long vcId = largo(v.get("venta_credito_id")), sucId = largo(v.get("sucursal_id"));
            Integer pendientes = jdbc.queryForObject("select count(*) from financiero.venta_credito_cuota c where c.venta_credito_id = ? and c.sucursal_id = ?"
                    + " and c.cobro_id is null and coalesce(c.activo, true) and " + REMANENTE_SQL + " > 0", Integer.class, vcId, sucId);
            if (pendientes == null || pendientes == 0) continue;
            com.franco.dev.domain.financiero.VentaCreditoCuota c = ventasCredito.cuota(largo(v.get("cuota_id")), sucId);
            if (c != null && c.getVentaCredito() != null
                    && c.getVentaCredito().getEstado() == com.franco.dev.domain.financiero.enums.EstadoVentaCredito.FINALIZADO)
                ventasCredito.revertirFinalizacion(c.getVentaCredito(),
                        com.franco.dev.domain.financiero.enums.EstadoVentaCredito.valueOf(String.valueOf(previo)));
        }
    }

    // ================================================================== EMPLEADORA

    /** RRHH observa un ítem del lote recibido (no es funcionario, monto en disputa…). */
    @Transactional
    public Map<String, Object> observarItem(String loteUuid, String itemUuid, String motivo, Long usuarioId) {
        exigirRed();
        if (motivo == null || motivo.trim().isEmpty()) throw new IllegalArgumentException("Falta el motivo");
        Map<String, Object> l = bloquear(loteUuid, "EMPLEADORA");
        if (!"PROPUESTO".equals(l.get("estado"))) throw new IllegalArgumentException("El lote está " + l.get("estado"));
        if (jdbc.update("update convenio.lote_item set estado_empleadora = 'OBSERVADO', motivo_observacion = ?"
                + " where lote_id = ? and item_uuid = cast(? as uuid) and vigente", motivo.trim(), largo(l.get("id")), itemUuid) != 1)
            throw new IllegalArgumentException("El ítem no está en el lote");
        return buscar(loteUuid);
    }

    /**
     * RRHH termina la revisión: sin observaciones → LOTE_CONFIRMADO con el hash de la versión; con alguna → LOTE_OBSERVADO.
     */
    @Transactional
    public Map<String, Object> confirmar(String loteUuid, Long usuarioId) {
        exigirRed();
        Map<String, Object> l = bloquear(loteUuid, "EMPLEADORA");
        if (!"PROPUESTO".equals(l.get("estado"))) throw new IllegalArgumentException("El lote está " + l.get("estado"));
        Long id = largo(l.get("id"));
        Long parId = largo(l.get("empresa_par_id"));
        List<Map<String, Object>> obs = jdbc.queryForList("select item_uuid::text as \"itemUuid\", motivo_observacion as motivo"
                + " from convenio.lote_item where lote_id = ? and vigente and estado_empleadora = 'OBSERVADO'", id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", loteUuid);
        m.put("version", entero(l.get("version")));
        if (!obs.isEmpty()) {
            m.put("items", obs);
            cambiar(l, "OBSERVADO", "LOCAL", obs.size() + " ítem(s) observados", null, usuarioId);
            bandeja.encolar(parId, LOTE_OBSERVADO, m);
        } else {
            jdbc.update("update convenio.lote_item set estado_empleadora = 'ACEPTADO' where lote_id = ? and vigente", id);
            m.put("hash", String.valueOf(l.get("hash_sha256")).trim());
            cambiar(l, "CONFIRMADO", "LOCAL", null, null, usuarioId);
            bandeja.encolar(parId, LOTE_CONFIRMADO, m);
        }
        return buscar(loteUuid);
    }

    private void recibirPropuesto(Long parId, UUID mensaje, JsonNode p) {
        String uuid = texto(p, "uuid");
        int version = p.get("version").asInt();
        Map<String, Object> par = jdbc.queryForMap("select id, ruc from convenio.empresa_par where id = ?", parId);
        if (!rucPropio().equals(texto(p, "rucEmpleadora")) || !String.valueOf(par.get("ruc")).equals(texto(p, "rucAcreedora")))
            throw new ConvenioErrorPermanente("Los RUC del lote no son los de estas dos empresas");
        List<LoteHash.Item> its = new ArrayList<>();
        for (JsonNode x : p.get("items"))
            its.add(new LoteHash.Item(texto(x, "itemUuid"), texto(x, "tipo"), texto(x, "idRemoto"), texto(x, "documento"),
                    texto(x, "nombre"), lg(x, "ventaCreditoId"), lg(x, "sucursalId"), lg(x, "cuotaId"), lg(x, "cuotaSucursalId"),
                    texto(x, "fechaVenta") == null ? null : LocalDateTime.parse(texto(x, "fechaVenta")),
                    new BigDecimal(texto(x, "monto")), texto(x, "ajusteDe")));
        BigDecimal total = new BigDecimal(texto(p, "total"));
        LocalDateTime inicio = LocalDateTime.parse(texto(p, "inicio"));
        LocalDateTime corte = LocalDateTime.parse(texto(p, "corte"));
        String hash = LoteHash.calcular(uuid, version, texto(p, "rucAcreedora"), rucPropio(), texto(p, "tipo"), texto(p, "periodo"),
                inicio, corte, texto(p, "monedaIso"), total, its);
        if (!hash.equals(texto(p, "hash")) || total.compareTo(total(its)) != 0)
            throw new ConvenioErrorPermanente("El hash o el total del lote no coinciden con sus ítems");
        List<Map<String, Object>> ex = jdbc.queryForList("select *, uuid::text as uuid_txt from convenio.lote where uuid = cast(? as uuid) for update", uuid);
        Long id;
        if (ex.isEmpty()) {
            id = jdbc.queryForObject("insert into convenio.lote (uuid, empresa_par_id, rol_propio, tipo, periodo, id_remoto_funcionario,"
                            + " inicio, corte, version, estado, total, hash_sha256) values (cast(? as uuid),?,'EMPLEADORA',?,?,?,?,?,?,'PROPUESTO',?,?) returning id",
                    Long.class, uuid, parId, texto(p, "tipo"), texto(p, "periodo"), texto(p, "idRemotoFuncionario"),
                    Timestamp.valueOf(inicio), Timestamp.valueOf(corte), version, total, hash);
            evento(id, null, "PROPUESTO", version, "PAR", null, mensaje, null);
        } else {
            Map<String, Object> l = ex.get(0);
            if (!parId.equals(largo(l.get("empresa_par_id")))) throw new ConvenioErrorPermanente("El lote no es de esta empresa");
            int actual = entero(l.get("version"));
            if (version <= actual) return; // reenvío o versión vieja
            String est = String.valueOf(l.get("estado"));
            if (!"PROPUESTO".equals(est) && !"OBSERVADO".equals(est) && !"CONFIRMADO".equals(est)) {
                log.error("CONVENIO_LOTE_DESCUADRE lote {}: versión {} sobre un lote {}", uuid, version, est);
                return;
            }
            id = largo(l.get("id"));
            jdbc.update("delete from convenio.lote_item where lote_id = ?", id);
            jdbc.update("update convenio.lote set version = ?, total = ?, hash_sha256 = ?, estado = 'PROPUESTO', actualizado_en = now() where id = ?",
                    version, total, hash, id);
            evento(id, est, "PROPUESTO", version, "PAR", "versión nueva", mensaje, null);
        }
        for (LoteHash.Item i : its) {
            Long func = null;
            String estado = null, motivo = null;
            if (i.idRemoto != null) {
                // id_remoto = el id del funcionario acá (F3: la empleadora manda su propio id).
                List<Long> f = jdbc.queryForList("select f.id from personas.funcionario f where f.id = ?", Long.class, parseLong(i.idRemoto));
                if (f.isEmpty()) {
                    estado = "OBSERVADO";
                    motivo = "no es funcionario nuestro";
                } else func = f.get(0);
            }
            insertarItem(id, i, true, func, estado, motivo);
        }
    }

    private static Long parseLong(String s) {
        try {
            return Long.valueOf(s.trim());
        } catch (RuntimeException e) {
            return -1L;
        }
    }

    // ================================================================== recepción

    public void recibir(Long parId, UUID mensaje, String tipo, JsonNode p) {
        if (LOTE_PROPUESTO.equals(tipo)) {
            recibirPropuesto(parId, mensaje, p);
            return;
        }
        String uuid = texto(p, "uuid");
        List<Map<String, Object>> ex = jdbc.queryForList("select *, uuid::text as uuid_txt from convenio.lote where uuid = cast(? as uuid) for update", uuid);
        if (ex.isEmpty()) throw new IllegalStateException("Todavía no tengo el lote " + uuid + "; reintentar");
        Map<String, Object> l = ex.get(0);
        if (!parId.equals(largo(l.get("empresa_par_id")))) throw new ConvenioErrorPermanente("El lote no es de esta empresa");
        String est = String.valueOf(l.get("estado"));
        int version = p.hasNonNull("version") ? p.get("version").asInt() : entero(l.get("version"));
        boolean versionVigente = version == entero(l.get("version"));
        switch (tipo) {
            case LOTE_OBSERVADO:
                if (!versionVigente || !"PROPUESTO".equals(est)) return;
                for (JsonNode x : p.get("items"))
                    jdbc.update("update convenio.lote_item set estado_empleadora = 'OBSERVADO', motivo_observacion = ? where lote_id = ?"
                            + " and item_uuid = cast(? as uuid) and vigente", texto(x, "motivo"), largo(l.get("id")), texto(x, "itemUuid"));
                cambiar(l, "OBSERVADO", "PAR", null, mensaje, null);
                return;
            case LOTE_CONFIRMADO:
                if (!versionVigente || !String.valueOf(l.get("hash_sha256")).trim().equals(texto(p, "hash"))) {
                    // Confirmó una versión vieja: se le reenvía la vigente.
                    if ("PROPUESTO".equals(est)) bandeja.encolar(parId, LOTE_PROPUESTO, payload(largo(l.get("id"))));
                    return;
                }
                if (!"PROPUESTO".equals(est) && !"OBSERVADO".equals(est)) return; // ya procesado
                if (!config.habilitada()) throw new IllegalStateException("Red apagada: el lote queda sin aplicar");
                jdbc.update("update convenio.lote_item set estado_empleadora = 'ACEPTADO' where lote_id = ? and vigente", largo(l.get("id")));
                cambiar(l, "CONFIRMADO", "PAR", null, mensaje, null);
                aplicarAcreedora(bloquear(uuid, "ACREEDORA"), mensaje);
                return;
            case LOTE_APLICADO:
                if (!versionVigente || !String.valueOf(l.get("hash_sha256")).trim().equals(texto(p, "hash"))) {
                    log.error("CONVENIO_LOTE_DESCUADRE lote {}: aplicado con versión {} / hash distinto", uuid, version);
                    return;
                }
                if ("CONFIRMADO".equals(est)) {
                    jdbc.update("update convenio.lote set deuda_uuid = cast(? as uuid) where id = ?", texto(p, "deudaUuid"), largo(l.get("id")));
                    cambiar(l, "APLICADO", "PAR", null, mensaje, null);
                }
                return;
            case LOTE_ANULACION_PEDIDA:
                if (!config.habilitada()) throw new IllegalStateException("Red apagada: la anulación queda en la bandeja");
                recibirAnulacionPedida(l, parId, mensaje, p);
                return;
            case LOTE_ANULACION_RECHAZADA:
                if ("ANULACION_PEDIDA".equals(est)) cambiar(l, "APLICADO", "PAR", "anulación rechazada: " + texto(p, "motivo"), mensaje, null);
                return;
            case LOTE_ANULADO:
                if ("ANULADO".equals(est)) return;
                if ("ACREEDORA".equals(l.get("rol_propio")) && "ANULACION_PEDIDA".equals(est)) {
                    anularAcreedora(l, mensaje, texto(p, "motivo"));
                } else if ("EMPLEADORA".equals(l.get("rol_propio")) && !"APLICADO".equals(est)) {
                    jdbc.update("update convenio.lote_item set vigente = false where lote_id = ?", largo(l.get("id")));
                    cambiar(l, "ANULADO", "PAR", texto(p, "motivo"), mensaje, null);
                } else {
                    log.error("CONVENIO_LOTE_DESCUADRE lote {}: LOTE_ANULADO sobre un lote {} ({})", uuid, est, l.get("rol_propio"));
                }
                return;
            default:
                throw new ConvenioErrorPermanente("Tipo de lote no soportado todavía: " + tipo);
        }
    }

    // ================================================================== automático y monitoreo

    /** Período a cerrar hoy para un par: el último cuyo corte ya pasó. */
    static String periodoACerrar(Integer diaCorte, LocalDateTime ahora) {
        YearMonth ym = YearMonth.from(ahora);
        return LoteHash.corte(ym.toString(), diaCorte).isAfter(ahora) ? ym.minusMonths(1).toString() : ym.toString();
    }

    /** Pares (como acreedora) y períodos sin ningún lote MENSUAL todavía, para el cierre automático del día siguiente al corte. */
    public List<Object[]> cierresPendientes() {
        List<Object[]> out = new ArrayList<>();
        if (!config.habilitada()) return out;
        for (Map<String, Object> p : jdbc.queryForList("select p.id, p.dia_corte from convenio.empresa_par p where p.activo and p.inicio_red is not null"
                + " and exists (select 1 from convenio.vinculo v where v.empresa_par_id = p.id and v.cliente_id is not null)")) {
            String periodo = periodoACerrar(entero(p.get("dia_corte")), LocalDateTime.now());
            Integer hay = jdbc.queryForObject("select count(*) from convenio.lote where empresa_par_id = ? and rol_propio = 'ACREEDORA'"
                    + " and tipo = 'MENSUAL' and periodo = ?", Integer.class, p.get("id"), periodo);
            if (hay != null && hay == 0) out.add(new Object[]{largo(p.get("id")), periodo});
        }
        return out;
    }

    /** Vínculos dados de baja (desde el inicio de la red) sin lote EGRESO, con el día de la baja ya cerrado. */
    public List<Object[]> egresosPendientes() {
        List<Object[]> out = new ArrayList<>();
        if (!config.habilitada()) return out;
        for (Map<String, Object> v : jdbc.queryForList("select v.empresa_par_id, v.id_remoto from convenio.vinculo v join convenio.empresa_par p on p.id = v.empresa_par_id"
                + " where p.activo and p.inicio_red is not null and v.estado = 'BAJA' and v.fecha_baja is not null"
                + " and v.fecha_baja >= p.inicio_red and date_trunc('day', v.fecha_baja) + interval '1 day' <= now()"
                + " and not exists (select 1 from convenio.lote l where l.empresa_par_id = v.empresa_par_id and l.rol_propio = 'ACREEDORA'"
                + "   and l.tipo = 'EGRESO' and l.id_remoto_funcionario = v.id_remoto and l.corte = date_trunc('day', v.fecha_baja) + interval '1 day')"))
            out.add(new Object[]{largo(v.get("empresa_par_id")), String.valueOf(v.get("id_remoto"))});
        return out;
    }

    /**
     * B4: ventas a crédito de vinculados dados de baja hechas después del día de la baja (offline, con el crédito ya en
     * 0). No entran en ningún lote: la acreedora las absorbe o las cobra por su cuenta.
     */
    public List<Map<String, Object>> ventasPosterioresALaBaja(Long parId) {
        return jdbc.queryForList("select v.id_remoto, v.nombre_remoto, v.fecha_baja, vc.id as venta_credito_id, vc.sucursal_id, vc.creado_en, vc.saldo_total"
                + " from convenio.vinculo v join financiero.venta_credito vc on vc.cliente_id = v.cliente_id"
                + " where v.empresa_par_id = ? and v.estado = 'BAJA' and v.fecha_baja is not null"
                + "   and vc.creado_en >= date_trunc('day', v.fecha_baja) + interval '1 day' and vc.estado in ('ABIERTO','EN_MORA','INCOBRABLE')"
                + " order by v.id_remoto, vc.creado_en", parId);
    }

    /** Alertas en el log (cada pasada del scheduler de vencidos). Devuelve cuántas. */
    public int alertar() {
        int n = 0;
        for (Map<String, Object> l : jdbc.queryForList("select uuid::text as uuid, empresa_par_id, rol_propio, estado, actualizado_en from convenio.lote"
                + " where (estado in ('PROPUESTO','OBSERVADO','ANULACION_PEDIDA') and actualizado_en < now() - interval '3 days')"
                + "    or (estado = 'CONFIRMADO' and actualizado_en < now() - interval '4 hours')")) {
            log.warn("CONVENIO_LOTE_TRABADO lote {} ({} con la par {}) en {} desde {}", l.get("uuid"), l.get("rol_propio"),
                    l.get("empresa_par_id"), l.get("estado"), l.get("actualizado_en"));
            n++;
        }
        return n;
    }

    public List<Map<String, Object>> estadoParaPar(Long parId, List<String> uuids) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String u : uuids) {
            List<Map<String, Object>> l = jdbc.queryForList("select uuid::text as uuid, estado, version, total, trim(hash_sha256) as hash from convenio.lote"
                    + " where empresa_par_id = ? and uuid = cast(? as uuid)", parId, u);
            out.addAll(l);
        }
        return out;
    }

    // ================================================================== consultas

    public Map<String, Object> buscar(String uuid) {
        List<Map<String, Object>> l = jdbc.queryForList("select id, uuid::text as uuid, empresa_par_id, rol_propio, tipo, periodo,"
                + " id_remoto_funcionario, inicio, corte, version, estado, total, hash_sha256, deuda_uuid::text as deuda_uuid, arrastre,"
                + " forzado_motivo, error_aplicacion, creado_en, actualizado_en from convenio.lote where uuid = cast(? as uuid)", uuid);
        if (l.isEmpty()) throw new IllegalArgumentException("Lote inexistente: " + uuid);
        Map<String, Object> m = new LinkedHashMap<>(l.get(0));
        m.put("items", jdbc.queryForList("select item_uuid::text as item_uuid, tipo, id_remoto, funcionario_id, documento, nombre,"
                + " venta_credito_id, sucursal_id, fecha_venta, monto, estado_empleadora, motivo_observacion, vigente,"
                + " ajuste_de_item_uuid::text as ajuste_de from convenio.lote_item where lote_id = ? order by id_remoto, fecha_venta", m.get("id")));
        return m;
    }

    public List<Map<String, Object>> listar(Long parId, String estado) {
        return jdbc.queryForList("select uuid::text as uuid, empresa_par_id, rol_propio, tipo, periodo, id_remoto_funcionario, corte,"
                + " version, estado, total, deuda_uuid::text as deuda_uuid, actualizado_en from convenio.lote"
                + " where (cast(? as bigint) is null or empresa_par_id = cast(? as bigint))"
                + " and (cast(? as varchar) is null or estado = cast(? as varchar)) order by id desc limit 200", parId, parId, estado, estado);
    }

    private Map<String, Object> bloquear(String uuid, String rol) {
        List<Map<String, Object>> l = jdbc.queryForList("select *, uuid::text as uuid_txt from convenio.lote where uuid = cast(? as uuid) for update", uuid);
        if (l.isEmpty()) throw new IllegalArgumentException("Lote inexistente: " + uuid);
        if (!rol.equals(l.get(0).get("rol_propio")))
            throw new IllegalArgumentException("Esta operación la hace la " + rol.toLowerCase() + " del lote");
        return l.get(0);
    }

    private void cambiar(Map<String, Object> l, String hasta, String origen, String detalle, UUID mensaje, Long usuarioId) {
        jdbc.update("update convenio.lote set estado = ?, actualizado_en = now() where id = ?", hasta, largo(l.get("id")));
        evento(largo(l.get("id")), String.valueOf(l.get("estado")), hasta, entero(l.get("version")), origen, detalle, mensaje, usuarioId);
        l.put("estado", hasta);
    }

    private static Object[] concat(Long id, List<Map<String, Object>> filas) {
        Object[] a = new Object[filas.size() + 1];
        a[0] = id;
        for (int i = 0; i < filas.size(); i++) a[i + 1] = filas.get(i).get("iu");
        return a;
    }

    private static Long lg(JsonNode x, String c) {
        return x.hasNonNull(c) ? x.get(c).asLong() : null;
    }

    // ------------------------------------------------------------------ utilidades

    private void exigirRed() {
        if (!config.habilitada()) throw new IllegalStateException("La red de convenios está apagada en este servidor.");
    }

    private void bloquearPar(Long parId) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('convenio-lote'), ?::int)", Object.class, parId.intValue());
    }

    private Map<String, Object> par(Long parId) {
        List<Map<String, Object>> l = jdbc.queryForList("select id, ruc, nombre, activo, dia_corte, liquida_en_sistema, inicio_red"
                + " from convenio.empresa_par where id = ? for update", parId);
        if (l.isEmpty() || !Boolean.TRUE.equals(l.get(0).get("activo")))
            throw new IllegalArgumentException("Empresa par inexistente o inactiva: " + parId);
        return l.get(0);
    }

    private static LocalDate inicioRed(Map<String, Object> par) {
        Object v = par.get("inicio_red");
        if (v == null) throw new IllegalStateException("La empresa par no tiene fecha de inicio de la red (inicio_red): "
                + "las dos administraciones la tienen que acordar antes del primer cierre.");
        return ((java.sql.Date) v).toLocalDate();
    }

    private String rucPropio() {
        if (rucPropio == null || rucPropio.trim().isEmpty()) throw new IllegalStateException("Falta convenio.propio.ruc en este servidor");
        return rucPropio.trim();
    }

    static BigDecimal total(List<LoteHash.Item> items) {
        BigDecimal t = BigDecimal.ZERO;
        for (LoteHash.Item i : items) t = t.add(i.monto);
        return t;
    }

    /** En la copia de la empleadora la cuota es de la otra empresa: va en cuota_remota_* (fuera del índice único). */
    void insertarItem(Long loteId, LoteHash.Item i, boolean copiaEmpleadora, Long funcionarioId, String estadoEmpleadora,
                      String motivo) {
        jdbc.update("insert into convenio.lote_item (lote_id, item_uuid, tipo, id_remoto, funcionario_id, documento, nombre, venta_credito_id,"
                        + " sucursal_id, cuota_id, cuota_sucursal_id, cuota_remota_id, cuota_remota_sucursal_id, fecha_venta, monto,"
                        + " ajuste_de_item_uuid, estado_empleadora, motivo_observacion)"
                        + " values (?, cast(? as uuid), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as uuid), ?, ?)",
                loteId, i.itemUuid, i.tipo, i.idRemoto, funcionarioId, i.documento, i.nombre, i.ventaCreditoId, i.sucursalId,
                copiaEmpleadora ? null : i.cuotaId, copiaEmpleadora ? null : i.cuotaSucursalId,
                copiaEmpleadora ? i.cuotaId : null, copiaEmpleadora ? i.cuotaSucursalId : null,
                i.fechaVenta == null ? null : Timestamp.valueOf(i.fechaVenta), i.monto, i.ajusteDe,
                estadoEmpleadora == null ? "PENDIENTE" : estadoEmpleadora, motivo);
    }

    private void evento(Long loteId, String desde, String hasta, int version, String origen, String detalle, UUID mensaje, Long usuarioId) {
        jdbc.update("insert into convenio.lote_evento (lote_id, estado_desde, estado_hasta, version, origen, detalle, mensaje_uuid, usuario_id)"
                + " values (?,?,?,?,?,?,?,?)", loteId, desde, hasta, version, origen,
                detalle == null ? null : detalle.substring(0, Math.min(500, detalle.length())), mensaje, usuarioId);
    }

    /** Cabecera e ítems tal como viajan (sin datos personales más allá de documento y nombre). */
    Map<String, Object> payload(Long loteId) {
        Map<String, Object> l = jdbc.queryForMap("select l.*, l.uuid::text as uuid_txt, p.ruc as ruc_par from convenio.lote l"
                + " join convenio.empresa_par p on p.id = l.empresa_par_id where l.id = ?", loteId);
        Map<String, Object> m = new LinkedHashMap<>();
        boolean acreedora = "ACREEDORA".equals(l.get("rol_propio"));
        m.put("uuid", l.get("uuid_txt"));
        m.put("version", l.get("version"));
        m.put("rucAcreedora", acreedora ? rucPropio() : l.get("ruc_par"));
        m.put("rucEmpleadora", acreedora ? l.get("ruc_par") : rucPropio());
        m.put("tipo", l.get("tipo"));
        m.put("periodo", l.get("periodo"));
        m.put("idRemotoFuncionario", l.get("id_remoto_funcionario"));
        m.put("inicio", ((Timestamp) l.get("inicio")).toLocalDateTime().toString());
        m.put("corte", ((Timestamp) l.get("corte")).toLocalDateTime().toString());
        m.put("monedaIso", l.get("moneda_iso"));
        m.put("total", ((BigDecimal) l.get("total")).toPlainString());
        m.put("hash", String.valueOf(l.get("hash_sha256")).trim());
        List<Map<String, Object>> its = new ArrayList<>();
        for (LoteHash.Item i : items(loteId, false)) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("itemUuid", i.itemUuid);
            x.put("tipo", i.tipo);
            x.put("idRemoto", i.idRemoto);
            x.put("documento", i.documento);
            x.put("nombre", i.nombre);
            x.put("ventaCreditoId", i.ventaCreditoId);
            x.put("sucursalId", i.sucursalId);
            x.put("cuotaId", i.cuotaId);
            x.put("cuotaSucursalId", i.cuotaSucursalId);
            x.put("fechaVenta", i.fechaVenta == null ? null : i.fechaVenta.toString());
            x.put("monto", i.monto.toPlainString());
            x.put("ajusteDe", i.ajusteDe);
            its.add(x);
        }
        m.put("items", its);
        return m;
    }

    /** Ítems vigentes del lote como se hashean (en la empleadora, cuota_id viaja como referencia en nombre/ids remotos). */
    List<LoteHash.Item> items(Long loteId, boolean soloAceptables) {
        List<LoteHash.Item> out = new ArrayList<>();
        for (Map<String, Object> f : jdbc.queryForList("select * , item_uuid::text as iu, ajuste_de_item_uuid::text as aj,"
                + " coalesce(cuota_id, cuota_remota_id) as cuota_ref, coalesce(cuota_sucursal_id, cuota_remota_sucursal_id) as cuota_suc_ref"
                + " from convenio.lote_item where lote_id = ? and vigente order by item_uuid", loteId)) {
            out.add(new LoteHash.Item(String.valueOf(f.get("iu")), String.valueOf(f.get("tipo")), (String) f.get("id_remoto"),
                    (String) f.get("documento"), (String) f.get("nombre"), largo(f.get("venta_credito_id")), largo(f.get("sucursal_id")),
                    largo(f.get("cuota_ref")), largo(f.get("cuota_suc_ref")),
                    f.get("fecha_venta") == null ? null : ((Timestamp) f.get("fecha_venta")).toLocalDateTime(),
                    (BigDecimal) f.get("monto"), (String) f.get("aj")));
        }
        return out;
    }

    static String texto(JsonNode p, String campo) {
        return p != null && p.hasNonNull(campo) ? p.get(campo).asText() : null;
    }

    static Long largo(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }

    static Integer entero(Object o) {
        return o == null ? null : ((Number) o).intValue();
    }
}
