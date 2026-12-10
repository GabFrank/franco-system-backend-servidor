package com.franco.dev.domain.grafico;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Un producto en el detalle de un proveedor, con lo comprado a ese proveedor y lo vendido en el mes.
 * Las cantidades van en unidades base (las de la nota ya vienen así; las de venta se multiplican por la presentación).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CompraProveedorProducto {
    private Long productoId;
    private String descripcion;
    private Double cantidadComprada;
    private Double totalComprado;
    /** Lo vendido en el mes en todas las sucursales filtradas, sin importar a quién se le compró. */
    private Double cantidadVendida;
    private Double totalVendido;
    /** A cuántos proveedores más se les compró alguna vez este producto. */
    private Integer otrosProveedores;
}
