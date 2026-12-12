package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lado EMPLEADORA del cierre por lote (#746 F4): qué descontar (o reintegrar) a un funcionario en su liquidación por
 * los lotes APLICADO de la red. Sigue el patrón de las cuotas de convenio propias: lo ya descontado de cada ítem se
 * rastrea en RRHH (ítems CONVENIO_RED_ITEM de liquidaciones no anuladas), sin estado propio que restaurar.
 *
 * Por ítem CONSUMO: neto = monto + ajustes (negativos) de lotes APLICADO; pendiente = neto − descontado + reintegrado.
 * pendiente > 0 → DESCUENTO hasta el disponible (lo que no entra queda para el mes siguiente); pendiente < 0 (un ajuste
 * sobre algo ya descontado) → HABER «REINTEGRO». Con la red apagada sigue funcionando (A5): la deuda ya existe.
 */
@Service
public class ConvenioLoteDescuentos {

    public static final String REF_TIPO = "CONVENIO_RED_ITEM";
    public static final String CODIGO = "CONVENIO_RED";
    public static final String CODIGO_REINTEGRO = "CONVENIO_RED_REINTEGRO";

    private final JdbcTemplate jdbc;

    public ConvenioLoteDescuentos(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static final class Linea {
        public final Long loteItemId;
        public final BigDecimal monto;
        public final boolean reintegro;
        public final boolean parcial;
        public final String descripcion;

        Linea(Long loteItemId, BigDecimal monto, boolean reintegro, boolean parcial, String descripcion) {
            this.loteItemId = loteItemId;
            this.monto = monto;
            this.reintegro = reintegro;
            this.parcial = parcial;
            this.descripcion = descripcion;
        }
    }

    /**
     * @param periodo     período de la liquidación (YYYY-MM): entran lotes de períodos ≤ a ese; null = todos (finiquito).
     * @param disponible  tope del neto para los descuentos (los reintegros no tienen tope).
     * @param exMensualId liquidación mensual en curso, excluida de lo ya descontado.
     * @param exFinalId   liquidación final en curso, excluida de lo ya descontado.
     */
    public List<Linea> planificar(Long funcionarioId, String periodo, BigDecimal disponible, Long exMensualId, Long exFinalId) {
        List<Linea> out = new ArrayList<>();
        if (funcionarioId == null) return out;
        List<Map<String, Object>> filas = jdbc.queryForList("select i.id, i.monto, i.venta_credito_id, i.fecha_venta, p.nombre as par, l.periodo,"
                + " i.monto + coalesce((select sum(a.monto) from convenio.lote_item a join convenio.lote la on la.id = a.lote_id"
                + "     where a.ajuste_de_item_uuid = i.item_uuid and a.vigente and la.estado = 'APLICADO' and la.empresa_par_id = l.empresa_par_id"
                + "       and la.rol_propio = 'EMPLEADORA'), 0) as neto,"
                + " coalesce((select sum(case when li.tipo = 'DESCUENTO' then coalesce(li.monto_moneda, li.monto) else -coalesce(li.monto_moneda, li.monto) end)"
                + "     from rrhh.liquidacion_item li join rrhh.liquidacion_sueldo ls on ls.id = li.liquidacion_id"
                + "     where li.referencia_tipo = '" + REF_TIPO + "' and li.referencia_id = i.id and ls.estado <> 'ANULADA'"
                + "       and (cast(? as bigint) is null or ls.id <> cast(? as bigint))), 0)"
                + " + coalesce((select sum(case when fi.tipo = 'DESCUENTO' then coalesce(fi.monto_moneda, fi.monto) else -coalesce(fi.monto_moneda, fi.monto) end)"
                + "     from rrhh.liquidacion_final_item fi join rrhh.liquidacion_final lf on lf.id = fi.liquidacion_final_id"
                + "     where fi.referencia_tipo = '" + REF_TIPO + "' and fi.referencia_id = i.id and lf.estado <> 'ANULADA'"
                + "       and (cast(? as bigint) is null or lf.id <> cast(? as bigint))), 0) as descontado"
                + " from convenio.lote_item i join convenio.lote l on l.id = i.lote_id join convenio.empresa_par p on p.id = l.empresa_par_id"
                + " where i.funcionario_id = ? and i.tipo = 'CONSUMO' and i.vigente and i.estado_empleadora = 'ACEPTADO'"
                + "   and l.rol_propio = 'EMPLEADORA' and l.estado = 'APLICADO' and coalesce(p.liquida_en_sistema, true)"
                + "   and (cast(? as varchar) is null or l.periodo <= cast(? as varchar))"
                + " order by i.fecha_venta, i.id for update of l",
                exMensualId, exMensualId, exFinalId, exFinalId, funcionarioId, periodo, periodo);
        BigDecimal restante = disponible == null ? BigDecimal.ZERO : disponible.max(BigDecimal.ZERO);
        for (Map<String, Object> f : filas) {
            BigDecimal pendiente = ((BigDecimal) f.get("neto")).subtract((BigDecimal) f.get("descontado"));
            Long id = ((Number) f.get("id")).longValue();
            String base = "COMPRAS EN " + f.get("par") + " - venta #" + f.get("venta_credito_id") + " (" + f.get("periodo") + ")";
            if (pendiente.signum() < 0) {
                out.add(new Linea(id, pendiente.negate(), true, false, "REINTEGRO " + base));
            } else if (pendiente.signum() > 0 && restante.signum() > 0) {
                BigDecimal m = pendiente.min(restante);
                out.add(new Linea(id, m, false, m.compareTo(pendiente) < 0, base + (m.compareTo(pendiente) < 0 ? " (parcial)" : "")));
                restante = restante.subtract(m);
            }
        }
        return out;
    }

    /** Lo que quedó sin descontar por funcionario (listado «pendiente de descontar»). */
    public List<Map<String, Object>> pendientes(Long empresaParId) {
        return jdbc.queryForList("select i.funcionario_id, i.documento, i.nombre, sum(i.monto) as total_lotes from convenio.lote_item i"
                + " join convenio.lote l on l.id = i.lote_id where l.rol_propio = 'EMPLEADORA' and l.estado = 'APLICADO' and i.vigente"
                + " and (cast(? as bigint) is null or l.empresa_par_id = cast(? as bigint)) group by i.funcionario_id, i.documento, i.nombre",
                empresaParId, empresaParId);
    }

    /**
     * B1: al aprobar o pagar una liquidación, sus ítems de la red tienen que ser de lotes APLICADO (FOR UPDATE del lote).
     * Si alguno está en anulación o anulado, falla: hay que rearmar la liquidación.
     */
    public void exigirLotesAplicados(String tablaItems, String columnaLiq, Long liquidacionId) {
        List<Map<String, Object>> l = jdbc.queryForList("select l.id, l.estado from convenio.lote l where l.id in (select i.lote_id from convenio.lote_item i"
                + " join rrhh." + tablaItems + " li on li.referencia_id = i.id and li.referencia_tipo = '" + REF_TIPO + "' where li." + columnaLiq + " = ?)"
                + " order by l.id for update", liquidacionId);
        for (Map<String, Object> r : l)
            if (!"APLICADO".equals(r.get("estado")))
                throw new IllegalStateException("Lote de convenio en anulación: rearmá la liquidación antes de aprobarla o pagarla.");
    }
}
