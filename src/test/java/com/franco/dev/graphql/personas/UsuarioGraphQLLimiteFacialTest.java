package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.personas.enums.ResultadoIncorporacionEmbedding;
import com.franco.dev.service.personas.LimiteIntentosVerificacionFacial;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Tope de `usuarioPorEmbedding` e `incorporarEmbeddingMarcacion`: qué resultados cuentan. */
class UsuarioGraphQLLimiteFacialTest {

    private static final List<Double> V = Collections.singletonList(0.1);
    private final UsuarioService service = mock(UsuarioService.class);
    private final UsuarioGraphQL graphQL = new UsuarioGraphQL();

    @BeforeEach
    void armar() {
        ReflectionTestUtils.setField(graphQL, "service", service);
        ReflectionTestUtils.setField(graphQL, "limiteVerificacion", new LimiteIntentosVerificacionFacial());
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("CAJA1", null));
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void todaBusquedaCuentaAunConCoincidencia() {
        when(service.findUsuarioByEmbedding(any(), any())).thenReturn(similitud(0.99));
        for (int i = 0; i < 299; i++) graphQL.usuarioPorEmbedding(V, null);
        when(service.findUsuarioByEmbedding(any(), any())).thenReturn(null);
        graphQL.usuarioPorEmbedding(V, null);
        assertThrows(GraphQLException.class, () -> graphQL.usuarioPorEmbedding(V, null));
    }

    @Test
    void similitudesConDosDecimales() {
        UsuarioSimilitudResult r = similitud(0.123456);
        r.setSimilitudSegundo(0.987654);
        r.setMargen(0.0049);
        when(service.findUsuarioByEmbedding(any(), any())).thenReturn(r);
        UsuarioSimilitudResult out = graphQL.usuarioPorEmbedding(V, null);
        org.junit.jupiter.api.Assertions.assertEquals(0.12, out.getSimilitud());
        org.junit.jupiter.api.Assertions.assertEquals(0.99, out.getSimilitudSegundo());
        org.junit.jupiter.api.Assertions.assertEquals(0.0, out.getMargen());
    }

    @Test
    void incorporarCuentaLosRechazosPorPersona() {
        when(service.incorporarEmbeddingMarcacion(anyLong(), any(), anyDouble()))
                .thenReturn(new IncorporarEmbeddingMarcacionResult(ResultadoIncorporacionEmbedding.OK, null));
        for (int i = 0; i < 200; i++) graphQL.incorporarEmbeddingMarcacion(7L, V, 0.9);
        when(service.incorporarEmbeddingMarcacion(anyLong(), any(), anyDouble()))
                .thenReturn(new IncorporarEmbeddingMarcacionResult(ResultadoIncorporacionEmbedding.RECHAZADO_SIMILITUD, "x"));
        for (int i = 0; i < 60; i++) graphQL.incorporarEmbeddingMarcacion(7L, V, 0.9);
        assertThrows(GraphQLException.class, () -> graphQL.incorporarEmbeddingMarcacion(7L, V, 0.9));
        assertDoesNotThrow(() -> graphQL.incorporarEmbeddingMarcacion(8L, V, 0.9));
    }

    private static UsuarioSimilitudResult similitud(double s) {
        UsuarioSimilitudResult r = new UsuarioSimilitudResult();
        r.setUsuario(new Usuario());
        r.setSimilitud(s);
        return r;
    }
}
