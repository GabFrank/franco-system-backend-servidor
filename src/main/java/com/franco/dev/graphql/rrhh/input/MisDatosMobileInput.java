package com.franco.dev.graphql.rrhh.input;

import lombok.Data;

/** Solo se toca lo que viene con valor. No lleva id: la persona sale de la sesion. */
@Data
public class MisDatosMobileInput {
    private String documento;
    private String nacimiento;
    private String sexo;
    private String direccion;
    private String telefono;
    private String ubicacionUrl;
    private Double latitud;
    private Double longitud;
}
