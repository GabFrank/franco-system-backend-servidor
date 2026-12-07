package com.franco.dev.domain.grafico;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** Detalle de un proveedor en un mes, para el panel del gráfico Compras por Proveedor. */
@Data
@NoArgsConstructor
public class CompraProveedorDetalle {
    private Long proveedorId;
    private String nombre;
    /** yyyy-MM */
    private String mes;

    private Double total;
    private Integer cantidadNotas;
    private Double totalMesAnterior;
    /** Variación porcentual contra el mes anterior; null si el mes anterior no tuvo compras. */
    private Double variacionMesAnterior;
    private Double totalMismoMesAnioAnterior;
    private Double variacionAnioAnterior;
    /** Lo comprado a todos los proveedores en el mes (mismas sucursales). */
    private Double totalComprasMes;
    /** Porcentaje de {@link #totalComprasMes} que es de este proveedor. */
    private Double participacion;

    /** Pedidos con plazo de crédito. */
    private Double totalCredito;
    private Double totalContado;

    private Integer itemsBonificados;
    private Double unidadesBonificadas;
    private Integer itemsRechazados;
    private Integer itemsTotales;
    private Double porcentajeRechazo;

    /** Devoluciones al proveedor (CON_PROVEEDOR, no canceladas) con fecha en el mes. */
    private Integer devoluciones;
    private Double montoDevoluciones;

    /** Productos que se le compraron alguna vez a este proveedor. */
    private Integer productosDelProveedor;

    /** 12 meses terminando en {@link #mes}; etiqueta yyyy-MM, {@code cantidad} = notas. */
    private List<DesglosePeriodoGrafico> evolucion = new ArrayList<>();
    /** Lo más comprado en el mes (por monto), con su venta del mes al lado. */
    private List<CompraProveedorProducto> productosComprados = new ArrayList<>();
    /** Lo más vendido en el mes (por unidades) de los productos del proveedor, con lo comprado al lado. */
    private List<CompraProveedorProducto> productosVendidos = new ArrayList<>();
}
