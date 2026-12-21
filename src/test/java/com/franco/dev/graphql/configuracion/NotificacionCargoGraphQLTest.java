package com.franco.dev.graphql.configuracion;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.configuracion.NotificacionCargoService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Configurar avisos por cargo es de RRHH GESTIONAR, para leer y para escribir. */
class NotificacionCargoGraphQLTest {

    private TesoreriaSecurityService seg;
    private NotificacionCargoService service;
    private NotificacionCargoGraphQL graphQL;

    @BeforeEach
    void setUp() {
        seg = mock(TesoreriaSecurityService.class);
        service = mock(NotificacionCargoService.class);
        graphQL = new NotificacionCargoGraphQL();
        ReflectionTestUtils.setField(graphQL, "seg", seg);
        ReflectionTestUtils.setField(graphQL, "service", service);
    }

    @Test
    void sinRol_rechaza() {
        doThrow(new GraphQLException("sin permiso")).when(seg).requireAnyRole(anyString());

        assertThrows(GraphQLException.class, () -> graphQL.tiposNotificacionAsignables());
        assertThrows(GraphQLException.class, () -> graphQL.notificacionesPorCargo(1L));
        assertThrows(GraphQLException.class, () -> graphQL.agregarNotificacionCargo(1L, "RETIRO", null));
        assertThrows(GraphQLException.class, () -> graphQL.quitarNotificacionCargo(3L));

        verifyNoInteractions(service);
    }

    @Test
    void agregar_pasaUsuarioDeLaSesion() {
        Usuario yo = new Usuario();
        yo.setId(42L);
        when(seg.requireUsuarioDeSesion()).thenReturn(yo);

        graphQL.agregarNotificacionCargo(1L, "RETIRO", 4L);

        verify(seg).requireAnyRole("RRHH GESTIONAR");
        verify(service).agregar(1L, "RETIRO", 4L, 42L);
    }

    @Test
    void tipos_devuelveElCatalogoEnOrden() {
        assertEquals(15, graphQL.tiposNotificacionAsignables().size());
        assertEquals("RETIRO", graphQL.tiposNotificacionAsignables().get(0).getTipo());
        assertEquals("Retiro de caja", graphQL.tiposNotificacionAsignables().get(0).getNombre());
    }
}
