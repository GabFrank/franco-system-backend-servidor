package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Descuentos de la red venta por venta en la liquidación de la EMPLEADORA (#746 F4 v2).
 * <ul>
 * <li>{@link #planificar}: un renglón por empresa par («COMPRAS EN &lt;par&gt; - &lt;periodo&gt;») con lo que entra del
 * neto disponible. Las ventas se toman de la más antigua a la más nueva sin importar el par (fecha, uuid).</li>
 * <li>{@link #sincronizar}: después de guardar los ítems, reparte cada renglón por venta (el anexo) y deja como no
 * vigentes los descuentos anteriores de esa liquidación. Quedan <b>previstos</b> ({@code avisado_en} NULL): no se avisa
 * a nadie, porque el borrador todavía se rehace.</li>
 * <li>{@link #avisarAprobacion}: al aprobar la liquidación (y de nuevo, idempotente, al pagarla) encola DESCUENTO_APLICADO
 * por cada previsto. Ahí la vendedora cuenta lo descontado y el crédito del funcionario vuelve (decisión de Gabriel,
 * 16/12: antes con el borrador devolvía crédito de más; solo al pagar lo dejaba bloqueado días).</li>
 * <li>{@link #retirarAviso}: la liquidación vuelve a BORRADOR: encola DESCUENTO_REVERTIDO y el descuento vuelve a quedar
 * previsto, con otro uuid, para avisarlo si se vuelve a aprobar.</li>
 * <li>{@link #revertir}: al anular la liquidación o volver a armar: DESCUENTO_REVERTIDO solo por los ya avisados.</li>
 * </ul>
 * El descuento manual y «no descontar» se avisan en el acto: son la empresa declarando lo que ya decidió.
 * Solo entran ventas VIGENTE (EN_RECLAMO, PENDIENTE_VINCULO y NO_DESCONTAR no se descuentan al funcionario).
 */
@Service
public class VentaRedDescuentos {

    public static final String REF_TIPO = "CONVENIO_RED";
    public static final String CODIGO = "CONVENIO_RED";
    public static final String DESCUENTO_APLICADO = "DESCUENTO_APLICADO";
    public static final String DESCUENTO_REVERTIDO = "DESCUENTO_REVERTIDO";
    /** Reintegro al funcionario (HABER): venta ya descontada que después se anuló o bajó de monto. */
    public static final String REF_TIPO_REINTEGRO = "CONVENIO_RED_REINTEGRO";
    /**
     * Par cuyas compras entran en la liquidación del sistema (alias {@code ep} = convenio.empresa_par). Con
     * liquida_en_sistema = false van solo por el descuento manual y su reporte; null (sin configurar) = sí, como antes.
     */
    static final String LIQUIDA_EN_SISTEMA = "coalesce(ep.liquida_en_sistema, true)";

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;

    public VentaRedDescuentos(JdbcTemplate jdbc, BandejaSalidaService bandeja) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
    }

    /** Un renglón de la liquidación: lo de una empresa par. {@code parId} va como referenciaId del ítem. */
    public static final class Linea {
        public final Long parId;
        public final String descripcion;
        public final BigDecimal monto;

        Linea(Long parId, String descripcion, BigDecimal monto) {
            this.parId = parId;
            this.descripcion = descripcion;
            this.monto = monto;
        }
    }

    /** Ventas pendientes de descontar del funcionario hasta {@code periodo} (null: todas), en orden de prioridad. */
    List<Map<String, Object>> pendientes(Long funcionarioId, String periodo, String liqTipo, Long liqId) {
        return jdbc.queryForList("select v.id, v.uuid::text as uuid, v.empresa_par_id, v.periodo, v.fecha, ep.nombre as par,"
                + " v.monto - coalesce((select sum(d.monto_descontado) from convenio.venta_red_descuento d where d.venta_red_id = v.id"
                + "   and d.rol = 'EMPLEADORA' and d.vigente and not (d.liquidacion_tipo is not distinct from cast(? as varchar) and d.liquidacion_id is not distinct from cast(? as bigint))), 0) as remanente"
                + " from convenio.venta_red v join convenio.empresa_par ep on ep.id = v.empresa_par_id"
                + " where v.rol = 'EMPLEADORA' and v.funcionario_id = ? and v.estado = 'VIGENTE' and (cast(? as varchar) is null or v.periodo <= cast(? as varchar))"
                + " and " + LIQUIDA_EN_SISTEMA
                + " order by v.fecha, v.uuid", liqTipo, liqId, funcionarioId, periodo, periodo)
                .stream().filter(r -> ((BigDecimal) r.get("remanente")).signum() > 0).collect(java.util.stream.Collectors.toList());
    }

    /** Renglones por par con lo que entra de {@code disponible} (neto después de los descuentos propios). */
    public List<Linea> planificar(Long funcionarioId, String periodo, BigDecimal disponible, String liqTipo, Long liqId) {
        Map<Long, BigDecimal> porPar = new LinkedHashMap<>();
        Map<Long, String> nombres = new LinkedHashMap<>();
        BigDecimal resto = disponible == null ? BigDecimal.ZERO : disponible.max(BigDecimal.ZERO);
        for (Map<String, Object> v : pendientes(funcionarioId, periodo, liqTipo, liqId)) {
            if (resto.signum() <= 0) break;
            BigDecimal m = ((BigDecimal) v.get("remanente")).min(resto);
            Long par = ((Number) v.get("empresa_par_id")).longValue();
            porPar.merge(par, m, BigDecimal::add);
            nombres.putIfAbsent(par, String.valueOf(v.get("par")));
            resto = resto.subtract(m);
        }
        List<Linea> out = new ArrayList<>();
        String sufijo = periodo == null ? "" : " - " + periodo;
        porPar.forEach((par, m) -> out.add(new Linea(par, "COMPRAS EN " + nombres.get(par) + sufijo, m)));
        return out;
    }

    /**
     * Reintegros pendientes del funcionario, un renglón HABER por par («REINTEGRO COMPRAS EN &lt;par&gt;»): ajustes de la
     * empleadora (venta ya descontada que se anuló o bajó) sin liquidación, o ya tomados por esta misma.
     */
    public List<Linea> reintegros(Long funcionarioId, String liqTipo, Long liqId) {
        List<Linea> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("select v.empresa_par_id, ep.nombre, -sum(a.monto) as monto from convenio.venta_red_ajuste a"
                + " join convenio.venta_red v on v.id = a.venta_red_id join convenio.empresa_par ep on ep.id = v.empresa_par_id"
                + " where a.rol = 'EMPLEADORA' and v.funcionario_id = ? and a.monto < 0 and (a.liquidacion_id is null"
                + "   or (a.liquidacion_tipo is not distinct from cast(? as varchar) and a.liquidacion_id is not distinct from cast(? as bigint)))"
                + "   and " + LIQUIDA_EN_SISTEMA
                + " group by v.empresa_par_id, ep.nombre order by ep.nombre", funcionarioId, liqTipo, liqId)) {
            out.add(new Linea(((Number) r.get("empresa_par_id")).longValue(), "REINTEGRO COMPRAS EN " + r.get("nombre"), (BigDecimal) r.get("monto")));
        }
        return out;
    }

    /** La liquidación toma los reintegros pendientes del funcionario (los que ya tenía se liberan y se vuelven a tomar). */
    private void tomarReintegros(String liqTipo, Long liqId, Long funcionarioId, boolean hayRenglon) {
        liberarReintegros(liqTipo, liqId);
        if (!hayRenglon) return;
        jdbc.update("update convenio.venta_red_ajuste a set liquidacion_tipo = ?, liquidacion_id = ? from convenio.venta_red v"
                + " join convenio.empresa_par ep on ep.id = v.empresa_par_id"
                + " where v.id = a.venta_red_id and a.rol = 'EMPLEADORA' and a.monto < 0 and a.liquidacion_id is null and v.funcionario_id = ?"
                + " and " + LIQUIDA_EN_SISTEMA, liqTipo, liqId, funcionarioId);
    }

    private void liberarReintegros(String liqTipo, Long liqId) {
        jdbc.update("update convenio.venta_red_ajuste set liquidacion_tipo = null, liquidacion_id = null where rol = 'EMPLEADORA'"
                + " and liquidacion_tipo = ? and liquidacion_id = ?", liqTipo, liqId);
    }

    /**
     * Deja los descuentos de la red de esta liquidación iguales a sus ítems CONVENIO_RED: revierte los anteriores y
     * reparte cada ítem por venta (prioridad por fecha). Va en la misma transacción que guardó los ítems.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void sincronizar(String liqTipo, Long liqId, Long funcionarioId, String periodo, List<Map<String, Object>> items) {
        sincronizar(liqTipo, liqId, funcionarioId, periodo, items, false);
    }

    /** Igual, y con {@code conReintegro} la liquidación toma los reintegros pendientes del funcionario (renglón HABER guardado). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void sincronizar(String liqTipo, Long liqId, Long funcionarioId, String periodo, List<Map<String, Object>> items, boolean conReintegro) {
        revertir(liqTipo, liqId, "BORRADOR_REARMADO");
        tomarReintegros(liqTipo, liqId, funcionarioId, conReintegro);
        for (Map<String, Object> it : items) {
            Long par = ((Number) it.get("par_id")).longValue();
            BigDecimal resto = (BigDecimal) it.get("monto");
            Long itemId = it.get("item_id") == null ? null : ((Number) it.get("item_id")).longValue();
            for (Map<String, Object> v : pendientes(funcionarioId, periodo, liqTipo, liqId)) {
                if (resto.signum() <= 0) break;
                if (((Number) v.get("empresa_par_id")).longValue() != par) continue;
                BigDecimal rem = (BigDecimal) v.get("remanente");
                BigDecimal m = rem.min(resto);
                aplicar(((Number) v.get("id")).longValue(), String.valueOf(v.get("uuid")), par, periodo, m, rem.subtract(m),
                        true, liqTipo, liqId, itemId, false);
                resto = resto.subtract(m);
            }
        }
    }

    /** NO_DESCONTAR: la deuda se mantiene y el crédito se repone, sin ítem en la liquidación. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void noDescontar(Long ventaId, String ventaUuid, Long par, String periodo, BigDecimal monto) {
        aplicar(ventaId, ventaUuid, par, periodo, monto, BigDecimal.ZERO, false, null, null, null, true);
    }

    /** Descuento manual de un período (empleadora sin módulo de liquidación): todas las VIGENTE, salvo excepciones. */
    @Transactional
    public int descuentoManual(Long par, String periodo, List<String> excepciones) {
        Boolean enSistema = jdbc.queryForObject("select liquida_en_sistema from convenio.empresa_par where id = ?", Boolean.class, par);
        if (Boolean.TRUE.equals(enSistema))
            throw new IllegalStateException("Las compras en esta empresa se descuentan en la liquidación de sueldos del sistema,"
                    + " no con el descuento manual");
        int n = 0;
        List<Map<String, Object>> l = jdbc.queryForList("select v.id, v.uuid::text as uuid, v.monto - coalesce((select sum(d.monto_descontado)"
                + " from convenio.venta_red_descuento d where d.venta_red_id = v.id and d.rol = 'EMPLEADORA' and d.vigente), 0) as remanente"
                + " from convenio.venta_red v where v.rol = 'EMPLEADORA' and v.empresa_par_id = ? and v.estado = 'VIGENTE' and v.periodo <= ?"
                + " for update", par, periodo);
        for (Map<String, Object> v : l) {
            BigDecimal rem = (BigDecimal) v.get("remanente");
            if (rem.signum() <= 0 || (excepciones != null && excepciones.contains(String.valueOf(v.get("uuid"))))) continue;
            aplicar(((Number) v.get("id")).longValue(), String.valueOf(v.get("uuid")), par, periodo, rem, BigDecimal.ZERO,
                    true, "MANUAL", null, null, true);
            n++;
        }
        // Reintegros pendientes de este par: van al reporte del período para la planilla manual.
        jdbc.update("update convenio.venta_red_ajuste a set liquidacion_tipo = 'MANUAL', liquidacion_id = ? from convenio.venta_red v"
                + " where v.id = a.venta_red_id and a.rol = 'EMPLEADORA' and a.monto < 0 and a.liquidacion_id is null and v.empresa_par_id = ?",
                idManual(periodo), par);
        return n;
    }

    /** Id de la «liquidación» manual de un período (aaaamm), para el reporte y los reintegros. */
    static long idManual(String periodo) {
        return Long.parseLong(periodo.replace("-", ""));
    }

    /**
     * Reporte del período para la empleadora sin liquidación en el sistema (Farmacia): por funcionario, lo descontado en
     * el descuento manual y los reintegros a su favor, para su planilla.
     */
    public List<Map<String, Object>> reportePeriodo(Long par, String periodo) {
        return jdbc.queryForList("select x.funcionario_id, max(x.nombre) as nombre, max(x.documento) as documento,"
                + " sum(x.descontado) as descontado, sum(x.reintegro) as reintegro, sum(x.descontado) - sum(x.reintegro) as neto from ("
                + " select v.funcionario_id, v.nombre, v.documento, d.monto_descontado as descontado, 0 as reintegro"
                + "   from convenio.venta_red_descuento d join convenio.venta_red v on v.id = d.venta_red_id"
                + "   where d.rol = 'EMPLEADORA' and d.vigente and d.liquidacion_tipo = 'MANUAL' and d.periodo = ? and v.empresa_par_id = ?"
                + " union all select v.funcionario_id, v.nombre, v.documento, 0, -a.monto from convenio.venta_red_ajuste a"
                + "   join convenio.venta_red v on v.id = a.venta_red_id where a.rol = 'EMPLEADORA' and a.liquidacion_tipo = 'MANUAL'"
                + "   and a.liquidacion_id = ? and v.empresa_par_id = ?) x group by x.funcionario_id order by 2",
                periodo, par, idManual(periodo), par);
    }

    /** El mismo reporte en Excel (base64). */
    public String reportePeriodoExcelBase64(Long par, String periodo) {
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.ss.usermodel.Sheet sh = wb.createSheet("Red " + periodo);
            String[] cab = {"Funcionario", "Documento", "Nombre", "Descontado", "Reintegro", "Neto a descontar"};
            org.apache.poi.ss.usermodel.Row r0 = sh.createRow(0);
            for (int i = 0; i < cab.length; i++) r0.createCell(i).setCellValue(cab[i]);
            int i = 1;
            for (Map<String, Object> r : reportePeriodo(par, periodo)) {
                org.apache.poi.ss.usermodel.Row row = sh.createRow(i++);
                row.createCell(0).setCellValue(r.get("funcionario_id") == null ? "" : String.valueOf(r.get("funcionario_id")));
                row.createCell(1).setCellValue(String.valueOf(r.get("documento")));
                row.createCell(2).setCellValue(String.valueOf(r.get("nombre")));
                row.createCell(3).setCellValue(((BigDecimal) r.get("descontado")).doubleValue());
                row.createCell(4).setCellValue(((BigDecimal) r.get("reintegro")).doubleValue());
                row.createCell(5).setCellValue(((BigDecimal) r.get("neto")).doubleValue());
            }
            wb.write(out);
            return java.util.Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Revierte los descuentos vigentes de una liquidación (anulada o rearmada). Avisa DESCUENTO_REVERTIDO solo por los
     * que ya se habían avisado: un previsto nunca salió de esta empresa.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int revertir(String liqTipo, Long liqId, String motivo) {
        liberarReintegros(liqTipo, liqId);
        List<Map<String, Object>> l = jdbc.queryForList("select d.id, d.uuid::text as uuid, v.empresa_par_id, d.avisado_en"
                + " from convenio.venta_red_descuento d join convenio.venta_red v on v.id = d.venta_red_id where d.rol = 'EMPLEADORA'"
                + " and d.vigente and d.liquidacion_tipo = ? and d.liquidacion_id = ? for update of d", liqTipo, liqId);
        for (Map<String, Object> d : l) {
            jdbc.update("update convenio.venta_red_descuento set vigente = false, revertido_en = now() where id = ?", d.get("id"));
            if (d.get("avisado_en") != null) avisarReversion(d, motivo);
        }
        return l.size();
    }

    /**
     * La liquidación se aprobó (o se pagó): avisa DESCUENTO_APLICADO por cada descuento previsto. Idempotente (el pago por tesorería
     * puede reentrar): los ya avisados no se repiten.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int avisarAprobacion(String liqTipo, Long liqId) {
        List<Map<String, Object>> l = jdbc.queryForList("select d.id, d.uuid::text as uuid, d.periodo, d.monto_descontado, d.remanente,"
                + " d.descontado_al_funcionario, d.liquidacion_tipo, d.liquidacion_id, v.uuid::text as venta_uuid, v.empresa_par_id"
                + " from convenio.venta_red_descuento d join convenio.venta_red v on v.id = d.venta_red_id where d.rol = 'EMPLEADORA'"
                + " and d.vigente and d.avisado_en is null and d.liquidacion_tipo = ? and d.liquidacion_id = ? order by d.id for update of d",
                liqTipo, liqId);
        for (Map<String, Object> d : l) {
            jdbc.update("update convenio.venta_red_descuento set avisado_en = now() where id = ?", d.get("id"));
            String periodo = (String) d.get("periodo");
            encolarAplicado(((Number) d.get("empresa_par_id")).longValue(), String.valueOf(d.get("uuid")), String.valueOf(d.get("venta_uuid")),
                    periodo == null || periodo.isEmpty() ? null : periodo, (BigDecimal) d.get("monto_descontado"),
                    (BigDecimal) d.get("remanente"), Boolean.TRUE.equals(d.get("descontado_al_funcionario")),
                    (String) d.get("liquidacion_tipo"), d.get("liquidacion_id") == null ? null : ((Number) d.get("liquidacion_id")).longValue());
        }
        return l.size();
    }

    /**
     * La liquidación volvió a BORRADOR: avisa DESCUENTO_REVERTIDO
     * por los ya avisados y cada uno queda otra vez previsto, con otro uuid (la vendedora no acepta dos veces el mismo),
     * para que {@link #avisarAprobacion} lo vuelva a avisar si se aprueba de nuevo.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int retirarAviso(String liqTipo, Long liqId, String motivo) {
        List<Map<String, Object>> l = jdbc.queryForList("select d.id, d.uuid::text as uuid, v.empresa_par_id from convenio.venta_red_descuento d"
                + " join convenio.venta_red v on v.id = d.venta_red_id where d.rol = 'EMPLEADORA' and d.vigente and d.avisado_en is not null"
                + " and d.liquidacion_tipo = ? and d.liquidacion_id = ? order by d.id for update of d", liqTipo, liqId);
        for (Map<String, Object> d : l) {
            jdbc.update("update convenio.venta_red_descuento set vigente = false, revertido_en = now() where id = ?", d.get("id"));
            jdbc.update("insert into convenio.venta_red_descuento (uuid, rol, venta_red_id, periodo, monto_descontado, remanente,"
                    + " descontado_al_funcionario, reintegro, liquidacion_tipo, liquidacion_id, liquidacion_item_id)"
                    + " select cast(? as uuid), rol, venta_red_id, periodo, monto_descontado, remanente, descontado_al_funcionario, reintegro,"
                    + " liquidacion_tipo, liquidacion_id, liquidacion_item_id from convenio.venta_red_descuento where id = ?",
                    UUID.randomUUID().toString(), d.get("id"));
            avisarReversion(d, motivo);
        }
        return l.size();
    }

    private void avisarReversion(Map<String, Object> d, String motivo) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("descuentoUuid", d.get("uuid"));
        p.put("motivo", motivo);
        bandeja.encolar(((Number) d.get("empresa_par_id")).longValue(), DESCUENTO_REVERTIDO, p);
    }

    /** {@code avisar}: false = previsto (lo avisa {@link #avisarAprobacion}); true = se avisa ya (manual, no descontar). */
    private void aplicar(Long ventaId, String ventaUuid, Long par, String periodo, BigDecimal monto, BigDecimal remanente,
                         boolean alFuncionario, String liqTipo, Long liqId, Long itemId, boolean avisar) {
        String uuid = UUID.randomUUID().toString();
        jdbc.update("insert into convenio.venta_red_descuento (uuid, rol, venta_red_id, periodo, monto_descontado, remanente,"
                + " descontado_al_funcionario, liquidacion_tipo, liquidacion_id, liquidacion_item_id, avisado_en) values"
                + " (cast(? as uuid), 'EMPLEADORA', ?, ?, ?, ?, ?, ?, ?, ?, case when ? then now() end)", uuid, ventaId,
                periodo == null ? "" : periodo, monto, remanente, alFuncionario, liqTipo, liqId, itemId, avisar);
        if (avisar) encolarAplicado(par, uuid, ventaUuid, periodo, monto, remanente, alFuncionario, liqTipo, liqId);
    }

    private void encolarAplicado(Long par, String uuid, String ventaUuid, String periodo, BigDecimal monto, BigDecimal remanente,
                                 boolean alFuncionario, String liqTipo, Long liqId) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("descuentoUuid", uuid);
        p.put("ventaUuid", ventaUuid);
        p.put("periodo", periodo);
        p.put("montoDescontado", VentaRedHash.monto(monto));
        p.put("remanente", VentaRedHash.monto(remanente));
        p.put("descontadoAlFuncionario", alFuncionario);
        p.put("liquidacionRef", liqTipo == null ? null : liqTipo + (liqId == null ? "" : ":" + liqId));
        bandeja.encolar(par, DESCUENTO_APLICADO, p);
    }

    /** Anexo del recibo: lo descontado por venta en esta liquidación. */
    public List<Map<String, Object>> anexo(String liqTipo, Long liqId) {
        return jdbc.queryForList("select ep.nombre as empresa, v.fecha, v.sucursal_id, v.numero_comprobante, v.monto as monto_venta,"
                + " d.monto_descontado, d.remanente from convenio.venta_red_descuento d join convenio.venta_red v on v.id = d.venta_red_id"
                + " join convenio.empresa_par ep on ep.id = v.empresa_par_id where d.rol = 'EMPLEADORA' and d.vigente"
                + " and d.liquidacion_tipo = ? and d.liquidacion_id = ? order by ep.nombre, v.fecha", liqTipo, liqId);
    }
}
