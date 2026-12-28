package com.franco.dev.repository.operaciones;

/**
 * Los gráficos de ventas en otra moneda que la de la empresa (#807), sobre {@link LucroEnMonedaSql#VENTAS}:
 * cada venta con su cotización. Reproducen la base de cada gráfico en Gs, que sigue siendo la consulta de
 * siempre: sucursal y ciudad suman los ítems; funcionario y hora, el total de la venta.
 */
public final class VentasEnMonedaSql {

    private VentasEnMonedaSql() {
    }

    /** Total de los ítems, en la moneda de salida. */
    public static final String TOTAL_ITEMS =
            "SUM(vi.cantidad * CASE WHEN v.en_salida AND vi.precio_en_moneda IS NOT NULL " +
            "  THEN vi.precio_en_moneda ELSE vi.precio / v.cotiz END)";

    /** Total de la venta: el cobrado si se vendió en la moneda de salida; si no, el de Gs a su cotización. */
    public static final String TOTAL_VENTA =
            "SUM(CASE WHEN v.en_salida AND v.total_moneda IS NOT NULL " +
            "  THEN v.total_moneda ELSE v.total_gs / v.cotiz END)";

    /** Ventas que no se pueden convertir: el service corta con un aviso. */
    public static final String SIN_COTIZACION = "COUNT(DISTINCT v.id) FILTER (WHERE v.cotiz IS NULL)";

    /** Los mismos JOIN que {@code ProductoRepository.findTotalVentaPorSucursal}. */
    public static final String JOINS_ITEMS =
            "FROM ventas v " +
            "INNER JOIN operaciones.venta_item vi ON vi.venta_id = v.id AND vi.sucursal_id = v.sucursal_id " +
            "INNER JOIN personas.usuario u ON u.id = v.usuario_id " +
            "INNER JOIN productos.presentacion pre ON pre.id = vi.presentacion_id " +
            "INNER JOIN productos.producto pro ON pro.id = vi.producto_id " +
            "INNER JOIN empresarial.sucursal s ON s.id = v.sucursal_id ";

    // Productos vendidos y Análisis de Productos: arman su consulta en VentaItemService y filtran por la fecha
    // del ítem, así que no salen de VENTAS sino de LucroEnMonedaSql.COTIZ más estas piezas, sobre venta v.

    /** La cotización del comercio vigente al crearse la venta. */
    public static final String JOIN_COTIZ =
            "LEFT JOIN cotiz k ON v.creado_en >= k.desde AND (k.hasta IS NULL OR v.creado_en < k.hasta) ";

    private static final String EN_SALIDA = "(v.moneda_id = :salidaId AND v.cotizacion > 0)";

    private static final String COTIZ_DE_LA_VENTA =
            "(CASE WHEN " + EN_SALIDA + " THEN v.cotizacion ELSE k.valor END)";

    /** Un ítem en la moneda de salida, menos su descuento, que se guarda en guaraníes. */
    public static final String MONTO_ITEM =
            "(CASE WHEN " + EN_SALIDA + " AND vi.precio_en_moneda IS NOT NULL " +
            "  THEN vi.precio_en_moneda * vi.cantidad ELSE vi.precio * vi.cantidad / " + COTIZ_DE_LA_VENTA + " END " +
            " - COALESCE(vi.descuento_unitario * vi.cantidad, 0) / " + COTIZ_DE_LA_VENTA + ")";

    /** Ventas que no se pueden convertir, para {@link #JOIN_COTIZ}. */
    public static final String VENTAS_SIN_COTIZACION =
            "COUNT(DISTINCT (v.id, v.sucursal_id)) FILTER (WHERE " + COTIZ_DE_LA_VENTA + " IS NULL)";

    // Ingresos vs Gastos: un año entero son millones de cobros, y el JOIN por rango los compara contra todas
    // las cotizaciones (39 s en bodega). Acá la vigente se busca por bisección (14 s; en guaraníes, 11 s).

    /** Abre la consulta: las cotizaciones del comercio, ordenadas, en dos arreglos. */
    public static final String COTIZACIONES_EN_ARREGLO = LucroEnMonedaSql.COTIZ +
            ", ks AS ( " +
            "  SELECT array_agg(CAST(desde AS timestamp) ORDER BY desde) AS desdes, " +
            "         array_agg(valor ORDER BY desde) AS valores " +
            "  FROM cotiz WHERE hasta IS NULL OR hasta > desde " +
            ") ";

    /** La cotización de la venta v, con {@code ks} en el FROM; NULL si no había ninguna. */
    private static final String COTIZ_BISECCION =
            "(CASE WHEN " + EN_SALIDA + " THEN v.cotizacion " +
            "  ELSE ks.valores[width_bucket(CAST(v.creado_en AS timestamp), ks.desdes)] END)";

    /** Un cobro cd de la venta v, con el vuelto restando: lo cobrado en la moneda de salida, tal cual. */
    public static final String MONTO_COBRO =
            "(CASE WHEN cd.pago = true THEN cd.valor ELSE -ABS(cd.valor) END) " +
            "* (CASE WHEN cd.moneda_id = :salidaId THEN 1 ELSE COALESCE(cd.cambio, 1) / " + COTIZ_BISECCION + " END)";

    /** Ventas con algún cobro que no se puede convertir. */
    public static final String COBROS_SIN_COTIZACION =
            "COUNT(DISTINCT (v.id, v.sucursal_id)) FILTER (WHERE cd.moneda_id IS DISTINCT FROM :salidaId " +
            "  AND " + COTIZ_BISECCION + " IS NULL)";
}
