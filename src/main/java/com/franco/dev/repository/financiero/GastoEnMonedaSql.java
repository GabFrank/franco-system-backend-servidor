package com.franco.dev.repository.financiero;

import com.franco.dev.repository.operaciones.LucroEnMonedaSql;

/**
 * El neto de un gasto (retiro menos vuelto) en otra moneda que la de la empresa (#807): lo pagado en la
 * moneda de salida queda tal cual; lo demás, en guaraníes como en {@link GastoEnGsSql}, a la cotización del
 * comercio vigente al crear el gasto. Si falta una cotización el monto queda NULL y el gasto cuenta en
 * {@code sin_cotizacion}: el service corta con un aviso.
 */
final class GastoEnMonedaSql {

    private GastoEnMonedaSql() {
    }

    private static final String NETO_RS = "(COALESCE(g.retiro_rs, 0) - COALESCE(g.vuelto_rs, 0))";
    private static final String NETO_DS = "(COALESCE(g.retiro_ds, 0) - COALESCE(g.vuelto_ds, 0))";

    private static final String EN_SALIDA =
            "CASE WHEN :salidaId = 2 THEN " + NETO_RS + " WHEN :salidaId = 3 THEN " + NETO_DS + " ELSE 0 END";

    private static final String RESTO_EN_GS =
            "(COALESCE(g.retiro_gs, 0) - COALESCE(g.vuelto_gs, 0) " +
            "+ CASE WHEN :salidaId = 2 OR " + NETO_RS + " = 0 THEN 0 ELSE " + NETO_RS + " * rs.valor END " +
            "+ CASE WHEN :salidaId = 3 OR " + NETO_DS + " = 0 THEN 0 ELSE " + NETO_DS + " * ds.valor END)";

    private static final String MONTO =
            EN_SALIDA + " + CASE WHEN " + RESTO_EN_GS + " = 0 THEN 0 ELSE " + RESTO_EN_GS + " / k.valor END";

    /** Abre la consulta; sigue la clave del grupo ({@code AS clave}) y después {@link #GASTOS}. */
    static final String TOTALES = LucroEnMonedaSql.COTIZ +
            "SELECT t.clave, SUM(t.monto), COUNT(*), COUNT(*) FILTER (WHERE t.monto IS NULL) AS sin_cotizacion FROM (SELECT ";

    static final String GASTOS =
            " AS clave, " + MONTO + " AS monto " +
            "FROM financiero.gasto g " +
            "LEFT JOIN financiero.tipo_gasto tg ON g.tipo_gasto_id = tg.id " +
            GastoEnGsSql.COTIZACIONES +
            "LEFT JOIN cotiz k ON g.creado_en >= k.desde AND (k.hasta IS NULL OR g.creado_en < k.hasta) " +
            "WHERE g.creado_en BETWEEN :inicio AND :fin " +
            "AND (:filtrarSucursal = false OR g.sucursal_id = :sucId) " +
            "AND g.activo = true " +
            "AND (g.cancelado IS NOT TRUE) " +
            ") t GROUP BY t.clave ";
}
