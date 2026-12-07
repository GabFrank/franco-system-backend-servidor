package com.franco.dev.domain.grafico;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Valor agregado de una entidad en una sucursal (cantidad y total vendido). */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class DesgloseSucursalGrafico {
    private Long sucursalId;
    private String sucursal;
    private Double total;
    private Double cantidad;
}
