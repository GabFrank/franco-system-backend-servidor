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
}
