package com.franco.dev.graphql.personas;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** `usuarioPorEmbedding` con el usuario en su forma acotada. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UsuarioSimilitudResumen {
    private UsuarioResumen usuario;
    private Double similitud;
    private Double similitudSegundo;
    private Double margen;
}
