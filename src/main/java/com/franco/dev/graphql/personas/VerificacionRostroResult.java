package com.franco.dev.graphql.personas;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Resultado de verificar frames de la cámara contra la galería de un usuario. No incluye la galería. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class VerificacionRostroResult {
    private Boolean tieneRegistro;
    private Boolean aprobado;
    /** La del promedio de los frames válidos; si no hubo suficientes, la del mejor frame. Dos decimales. */
    private Double similitud;
    private Integer framesValidos;
    /** El rostro se parece más a otro usuario enrolado que al elegido. */
    private Boolean otraPersona;
    /** No se pudo comparar contra los demás enrolados: no se aprueba, se reintenta. */
    private Boolean sinRespuesta;
    /** La similitud de cada frame recibido, en el mismo orden. Dos decimales. */
    private List<Double> similitudesFrames;
    /** Promedio de los frames válidos y su puntaje: para incorporarlo a la galería después de marcar. */
    private List<Double> embedding;
    private Double score;
}
