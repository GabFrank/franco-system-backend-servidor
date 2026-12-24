package com.franco.dev.graphql.financiero.input;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Cuántos billetes de un valor se contaron en una caja mayor. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class BilleteContadoInput {
    private Double valor;
    private Integer cantidad;
}
