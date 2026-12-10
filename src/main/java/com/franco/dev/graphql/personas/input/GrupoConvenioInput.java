package com.franco.dev.graphql.personas.input;

import lombok.Data;

@Data
public class GrupoConvenioInput {
    private Long id;
    private String nombre;
    private String descripcion;
    private Double descuentoTopePorcentaje;
    private Double limiteCredito;
    private Boolean activo;
}
