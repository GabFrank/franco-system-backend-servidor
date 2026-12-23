package com.franco.dev.repository.operaciones;

/**
 * Evolución e inflación de costos en otra moneda que la de la empresa (#807), sobre
 * {@code productos.costo_por_producto cpp} y {@link LucroEnMonedaSql#COTIZ}. En orden, por fila:
 * <ol>
 *   <li>el costo guardado en la moneda de salida (módulo COSTOS), si lo tiene;</li>
 *   <li>comprado en la moneda de salida: el precio de la nota, que es su costo en Gs a la cotización
 *       de esa compra;</li>
 *   <li>lo demás: el costo en Gs a la cotización del comercio vigente al registrarlo.</li>
 * </ol>
 * Sin cotización el costo queda NULL y cuenta en {@link #SIN_COTIZACION}: el service corta con un aviso.
 */
public final class CostosEnMonedaSql {

    private CostosEnMonedaSql() {
    }

    public static final String JOIN_COTIZ =
            "LEFT JOIN cotiz k ON cpp.creado_en >= k.desde AND (k.hasta IS NULL OR cpp.creado_en < k.hasta) ";

    private static final String CON_COSTEO =
            "cpp.moneda_costeo_id = :salidaId AND cpp.ultimo_precio_compra_costeo > 0";

    private static final String COMPRADO_EN_SALIDA =
            "cpp.moneda_id = :salidaId AND cpp.cotizacion > 1";

    /** El último precio de compra en la moneda de salida; {@code enGs} es la expresión que lo da en guaraníes. */
    public static String costo(String enGs) {
        return "(CASE WHEN " + CON_COSTEO + " THEN cpp.ultimo_precio_compra_costeo " +
                "WHEN " + COMPRADO_EN_SALIDA + " THEN " + enGs + " / cpp.cotizacion " +
                "ELSE " + enGs + " / k.valor END)";
    }

    /** Costos que no se pueden convertir. */
    public static final String SIN_COTIZACION =
            "COUNT(*) FILTER (WHERE k.valor IS NULL AND (" + CON_COSTEO + ") IS NOT TRUE " +
            "AND (" + COMPRADO_EN_SALIDA + ") IS NOT TRUE)";
}
