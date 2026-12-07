package com.franco.dev.domain.grafico;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** Una barra del gráfico Compras por Proveedor: lo que se le compró en los períodos pedidos, en guaraníes. */
@Data
@NoArgsConstructor
public class CompraPorProveedor {
    private Long proveedorId;
    private String nombre;
    private Double total;
    /** Notas de recepción (facturas) distintas que suman a {@link #total}. */
    private Integer cantidadNotas;
    /** Porcentaje del total comprado a todos los proveedores en los mismos períodos. */
    private Double porcentaje;
    /** Un tramo por período cuando se comparan varios; {@code cantidad} = notas del período. */
    private List<DesglosePeriodoGrafico> desglosePeriodos = new ArrayList<>();
}
