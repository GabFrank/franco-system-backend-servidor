package com.franco.dev.graphql.personas.input;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Un frame de la cámara: el vector del rostro y el puntaje de detección. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FrameFacialInput {
    private List<Double> embedding;
    private Double score;
}
