package com.franco.dev.graphql.financiero.input;

import com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Motivo y observación de la anulación de un cheque; uno solo vale para todos los cheques de un pago (#807). */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AnulacionChequeInput {
    private MotivoAnulacionCheque motivo;
    private String observacion;
    /**
     * La hoja del cheque no se usó y se puede volver a usar (issue #786): el número queda libre y lo toma la próxima
     * emisión. Null o false = el número sigue ocupado por el anulado, como antes. No cuenta en un cheque ya cobrado.
     */
    private Boolean hojaReutilizable;

    /** El de antes de #786: sin decir nada de la hoja, el número sigue ocupado. */
    public AnulacionChequeInput(MotivoAnulacionCheque motivo, String observacion) {
        this(motivo, observacion, null);
    }
}
