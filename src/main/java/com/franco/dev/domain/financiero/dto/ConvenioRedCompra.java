package com.franco.dev.domain.financiero.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Una compra a crédito que otra empresa de la red le mandó a la empleadora (convenio.venta_red EMPLEADORA), para la PWA. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConvenioRedCompra {
    private Long id;
    /** ISO-8601 con zona, como viene de la empresa vendedora. */
    private String fecha;
    private String numeroComprobante;
    /** Lo que falta descontar: monto menos sus descuentos vigentes (el mismo remanente que suma «utilizado»). */
    private Double monto;
    private Double montoOriginal;
    private String estado;
    private String periodo;
    private Boolean fueraTermino;
    /** Detalle de la venta (jsonb) como texto; null si pasa de 16 KB; hoy ninguna empresa lo manda. */
    private String detalle;
}
