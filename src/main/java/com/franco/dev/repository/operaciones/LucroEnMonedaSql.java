package com.franco.dev.repository.operaciones;

/**
 * Piezas del lucro en otra moneda que la de la empresa (#745), compartidas por lucro por producto y
 * por funcionario. Las consultas en la moneda de la empresa (Gs) siguen siendo las de siempre.
 *
 * <p>Las columnas de la venta están en la moneda de la empresa ({@code venta_item.precio},
 * {@code venta.total_gs}, {@code costo_unitario}). Cada venta se pasa a la moneda de salida con
 * <b>su</b> cotización ({@code cotiz}, Gs por unidad de salida):
 * <ul>
 *   <li>vendida en la moneda de salida: {@code venta.cotizacion}, y el precio es el cobrado
 *       ({@code venta_item.precio_en_moneda});</li>
 *   <li>vendida en otra: la cotización del comercio vigente al crearse la venta (la última fila de
 *       {@code financiero.cambio} no desactivada y positiva, como
 *       {@code CambioRepository.findVigenteDelComercio}). Sin ninguna, {@code cotiz} queda NULL y la
 *       venta cuenta en {@code sin_cotizacion}: el service corta con un aviso.</li>
 * </ul>
 *
 * <p>El costo es el real en la moneda de salida (decisión del 2026-12-14): el costo de costeo de la
 * fila de {@code costo_por_producto} que regía al vender, si está en esa moneda; desde que rige el
 * costeo en esa moneda ({@code :costeoDesde}), una fila sin costo de costeo aporta su costo en Gs a la
 * cotización de partida ({@code :partida}, como {@code CosteoMoneda.puntoDePartida}); antes de eso,
 * o sin costeo en esa moneda, el costo en Gs de siempre a la cotización de la venta. La fila que regía
 * se busca por id descendente (el índice {@code producto_id, id DESC}) y solo para ventas desde
 * {@code :costeoDesde}: ordenarla por {@code creado_en} tardaba 53 s con un mes de bodega.
 *
 * <p>Parámetros: {@code :salidaId}, {@code :costeoDesde} (fecha lejana si no hay costeo en esa
 * moneda), {@code :partida} (0 si no hay), más los filtros de siempre.
 */
public final class LucroEnMonedaSql {

    private LucroEnMonedaSql() {
    }

    /** Las cotizaciones del comercio de la moneda de salida, con desde y hasta cuándo rigió cada una. */
    public static final String COTIZ =
            "WITH cotiz AS ( " +
            "  SELECT c.valor_en_gs AS valor, c.creado_en AS desde, " +
            "         LEAD(c.creado_en) OVER (ORDER BY c.creado_en, c.id) AS hasta " +
            "  FROM financiero.cambio c " +
            "  WHERE c.moneda_id = :salidaId AND c.activo IS NOT FALSE AND c.valor_en_gs > 0 " +
            ") ";

    /** Las ventas del rango, cada una con su cotización. Abre el WITH: la consulta sigue con SELECT. */
    public static final String VENTAS = COTIZ +
            ", ventas AS ( " +
            "  SELECT v.id, v.sucursal_id, v.usuario_id, v.cobro_id, v.total_gs, v.total_moneda, v.creado_en, " +
            "         (v.moneda_id = :salidaId AND v.cotizacion > 0) AS en_salida, " +
            "         CASE WHEN v.moneda_id = :salidaId AND v.cotizacion > 0 THEN v.cotizacion ELSE k.valor END AS cotiz " +
            "  FROM operaciones.venta v " +
            "  LEFT JOIN cotiz k ON v.creado_en >= k.desde AND (k.hasta IS NULL OR v.creado_en < k.hasta) " +
            "  WHERE v.estado = 'CONCLUIDA' " +
            "  AND v.creado_en BETWEEN :startDate AND :endDate " +
            "  AND (:filtrarSucursal = false OR v.sucursal_id IN (:sucursalIdList)) " +
            "  AND (:filtrarUsuario = false OR v.usuario_id IN (:usuarioIdList)) " +
            ") ";

    /** Costo de una unidad base del ítem en la moneda de salida (necesita los LATERAL cpv y cpp de {@link #JOINS}). */
    public static final String COSTO_UNITARIO =
            "CASE " +
            "  WHEN cpv.moneda_costeo_id = :salidaId " +
            "   AND COALESCE(NULLIF(cpv.costo_medio_costeo, 0), cpv.ultimo_precio_compra_costeo) IS NOT NULL " +
            "  THEN COALESCE(NULLIF(cpv.costo_medio_costeo, 0), cpv.ultimo_precio_compra_costeo) " +
            "  WHEN cpv.costo_medio > 0 AND :partida > 0 THEN cpv.costo_medio / :partida " +
            "  ELSE COALESCE(vi.costo_unitario, NULLIF(cpp.costo_medio, 0), cpp.ultimo_precio_compra, 0) / v.cotiz " +
            "END";

    /** costo_total, cantidad, total_venta, total_descuento, total_aumento, sin_cotizacion. */
    public static final String COLUMNAS =
            "SUM(vi.cantidad * pre.cantidad * " + COSTO_UNITARIO + ") AS costo_total, " +
            "SUM(vi.cantidad * pre.cantidad) AS cantidad, " +
            "SUM(vi.cantidad * CASE WHEN v.en_salida AND vi.precio_en_moneda IS NOT NULL " +
            "  THEN vi.precio_en_moneda ELSE vi.precio / v.cotiz END) AS total_venta, " +
            "SUM(CASE WHEN v.total_gs > 0 " +
            "  THEN (vi.precio * vi.cantidad) / v.total_gs * COALESCE(cd_agg.desc_total, 0) / v.cotiz ELSE 0 END) AS total_descuento, " +
            "SUM(CASE WHEN v.total_gs > 0 " +
            "  THEN (vi.precio * vi.cantidad) / v.total_gs * COALESCE(cd_agg.aum_total, 0) / v.cotiz ELSE 0 END) AS total_aumento, " +
            "COUNT(DISTINCT v.id) FILTER (WHERE v.cotiz IS NULL) AS sin_cotizacion ";

    /** Ítems, costo vigente al vender, costo de respaldo y descuentos/aumentos de cada venta. */
    public static final String JOINS =
            "FROM ventas v " +
            "INNER JOIN operaciones.venta_item vi ON vi.venta_id = v.id AND vi.sucursal_id = v.sucursal_id " +
            "INNER JOIN productos.presentacion pre ON pre.id = vi.presentacion_id " +
            "INNER JOIN productos.producto pro ON pro.id = vi.producto_id " +
            "LEFT JOIN LATERAL ( " +
            "  SELECT c.costo_medio, c.moneda_costeo_id, c.costo_medio_costeo, c.ultimo_precio_compra_costeo " +
            "  FROM productos.costo_por_producto c " +
            "  WHERE :costeoDesde <= v.creado_en AND c.producto_id = vi.producto_id AND c.creado_en <= v.creado_en " +
            "  ORDER BY c.id DESC LIMIT 1 " +
            ") cpv ON true " +
            "LEFT JOIN LATERAL ( " +
            "  SELECT c.ultimo_precio_compra, c.costo_medio FROM productos.costo_por_producto c " +
            "  WHERE c.producto_id = vi.producto_id ORDER BY c.id DESC LIMIT 1 " +
            ") cpp ON vi.costo_unitario IS NULL " +
            "LEFT JOIN LATERAL ( " +
            "  SELECT SUM(CASE WHEN cd.descuento = true THEN cd.valor * COALESCE(cd.cotizacion, cd.cambio, 1) ELSE 0 END) AS desc_total, " +
            // #457: antes de 2024-10 el aumento se guardaba en negativo aunque el pago lo incluía.
            "    SUM(CASE WHEN cd.aumento = true THEN ABS(cd.valor * COALESCE(cd.cotizacion, cd.cambio, 1)) ELSE 0 END) AS aum_total " +
            "  FROM operaciones.cobro_detalle cd " +
            "  WHERE cd.cobro_id = v.cobro_id AND cd.sucursal_id = v.sucursal_id " +
            "  AND (cd.descuento = true OR cd.aumento = true) " +
            ") cd_agg ON true ";

    /**
     * Una sola venta con la cotización que le dio el service ({@code :cotiz}), para el reporte detallado:
     * abre el WITH como {@link #VENTAS} y se completa con {@link #JOINS}.
     */
    public static final String UNA_VENTA =
            "WITH ventas AS ( " +
            "  SELECT v.id, v.sucursal_id, v.cobro_id, v.total_gs, v.creado_en, CAST(:cotiz AS double precision) AS cotiz " +
            "  FROM operaciones.venta v WHERE v.id = :ventaId AND v.sucursal_id = :sucursalId " +
            ") ";

    /** Filtros por producto, subfamilia y familia, sobre {@code pro}. */
    public static final String FILTROS_PRODUCTO =
            "WHERE (:filtrarProducto = false OR pro.id IN (:productoIdList)) " +
            "AND (:subfamiliaId IS NULL OR pro.sub_familia_id = :subfamiliaId) " +
            "AND (:familiaId IS NULL OR pro.sub_familia_id IN ( " +
            "  SELECT sf.id FROM productos.subfamilia sf WHERE sf.familia_id = :familiaId " +
            ")) ";
}
