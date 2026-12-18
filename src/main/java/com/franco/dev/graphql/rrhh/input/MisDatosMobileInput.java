package com.franco.dev.graphql.rrhh.input;

import lombok.Data;

/** Solo se toca lo que viene con valor. No lleva id: la persona sale de la sesion. */
@Data
public class MisDatosMobileInput {
    private String nacimiento;
    private String sexo;
    private String direccion;
    private String telefono;
    private Long ciudadId;
    private String email;
    private String contactoEmergenciaNombre;
    private String contactoEmergenciaTelefono;
    /** JPEG en base64 (con o sin prefijo data:). Solo se guarda si todavia no hay foto. */
    private String fotoBase64;
    private Double latitud;
    private Double longitud;
    /** GPS (en la casa) o MAPA (punto marcado en el mapa de la app). */
    private String origenUbicacion;
    /** Margen del GPS en metros. */
    private Double precision;
}
