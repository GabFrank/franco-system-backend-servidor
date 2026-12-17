package com.franco.dev.graphql.financiero.input;

import com.franco.dev.domain.financiero.enums.ConflictoNumeroCheque;
import lombok.Data;

/**
 * Los datos a corregir de un cheque (issue #786). Un campo null no se toca. Fechas como texto, igual que en la
 * emisión.
 */
@Data
public class EdicionChequeInput {
    private Long chequeId;
    private Double numero;
    private Double total;
    private String beneficiario;
    private Long proveedorId;
    /** true = el cheque queda sin proveedor (beneficiario libre). Gana sobre {@link #proveedorId}. */
    private Boolean quitarProveedor;
    /** "" lo borra. */
    private String concepto;
    private String fechaEmision;
    private String fechaPago;
    /** Si el número ya lo tiene otro cheque. */
    private ConflictoNumeroCheque conflicto;
    /** Motivo para anular el otro cheque, con {@code ANULAR_OTRO}. */
    private AnulacionChequeInput anulacionOtro;
}
