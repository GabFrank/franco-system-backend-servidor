package com.franco.dev.repository.financiero;

/**
 * El neto de un gasto (retiro menos vuelto) en guaranies, para los graficos de gastos. Un gasto puede
 * salir en Gs, R$ y US$ a la vez: lo que no es guarani se convierte con la cotizacion del comercio
 * vigente al crear el gasto, con el mismo filtro que {@link CambioRepository#findVigenteDelComercio}.
 * Si no hay ninguna cotizacion anterior al gasto, esa parte suma 0.
 */
final class GastoEnGsSql {

    private GastoEnGsSql() {
    }

    /** Total del grupo, en Gs enteros. Necesita {@link #COTIZACIONES}. */
    static final String TOTAL =
            "ROUND(SUM(COALESCE(g.retiro_gs, 0) - COALESCE(g.vuelto_gs, 0) " +
            "+ (COALESCE(g.retiro_rs, 0) - COALESCE(g.vuelto_rs, 0)) * COALESCE(rs.valor, 0) " +
            "+ (COALESCE(g.retiro_ds, 0) - COALESCE(g.vuelto_ds, 0)) * COALESCE(ds.valor, 0)))";

    private static final String VIGENTE_DESDE =
            "LEFT JOIN LATERAL (SELECT c.valor_en_gs AS valor FROM financiero.cambio c " +
            "WHERE c.activo IS NOT FALSE AND c.valor_en_gs > 0 AND c.creado_en <= g.creado_en AND c.moneda_id = ";

    private static final String VIGENTE_HASTA = " ORDER BY c.creado_en DESC, c.id DESC LIMIT 1) ";

    /** Cotizacion del real (moneda 2) y del dolar (3); se buscan solo si el gasto tiene esa moneda. */
    static final String COTIZACIONES =
            VIGENTE_DESDE + "2" + VIGENTE_HASTA + "rs ON g.retiro_rs <> 0 OR g.vuelto_rs <> 0 " +
            VIGENTE_DESDE + "3" + VIGENTE_HASTA + "ds ON g.retiro_ds <> 0 OR g.vuelto_ds <> 0 ";
}
