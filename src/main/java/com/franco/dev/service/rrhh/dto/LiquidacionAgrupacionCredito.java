package com.franco.dev.service.rrhh.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Si las cuotas de compras a credito se muestran en una sola fila y con que texto (#764). Mapea al type
 * GraphQL LiquidacionAgrupacionCredito. Va aparte de configuracion_rrhh porque esa query exige un rol de
 * RRHH general y el rol acotado (RRHH SUCURSAL) tambien liquida.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LiquidacionAgrupacionCredito {
    private Boolean consolidar;
    private String descripcion;
}
