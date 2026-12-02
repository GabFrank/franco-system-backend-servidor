package com.franco.dev.graphql.productos;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.productos.PrecioClienteService;
import com.franco.dev.service.productos.PrecioSecurityFalso;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Reservar y quitar clientes exige los roles de precios; leer queda abierto, como el resto de productos. */
class PrecioClienteGraphQLSeguridadTest {

    private PrecioClienteService service;

    @BeforeEach
    void setUp() {
        service = mock(PrecioClienteService.class);
    }

    private PrecioClienteGraphQL resolver(PrecioSecurityService seg) {
        return new PrecioClienteGraphQL(service, seg);
    }

    @Test
    void sinRolDePreciosLasEscriturasSeRechazan() {
        PrecioClienteGraphQL r = resolver(new PrecioSecurityFalso("VER PRODUCTOS"));
        assertThrows(GraphQLException.class, () -> r.reservarPrecioParaClientes(10L, Collections.singletonList(55L)));
        assertThrows(GraphQLException.class, () -> r.quitarClienteDePrecio(1L));
        verifyNoInteractions(service);
    }

    @Test
    void conEditarPreciosReservaConElUsuarioDeLaSesion() {
        Usuario yo = new Usuario();
        yo.setId(3L);
        PrecioSecurityService seg = spy(new PrecioSecurityFalso(PrecioSecurityService.EDITAR));
        doReturn(yo).when(seg).currentUsuario();
        resolver(seg).reservarPrecioParaClientes(10L, Collections.singletonList(55L));
        verify(service).reservar(eq(10L), eq(Collections.singletonList(55L)), eq(yo));
    }

    @Test
    void conCrearPreciosQuita() {
        resolver(new PrecioSecurityFalso(PrecioSecurityService.CREAR)).quitarClienteDePrecio(1L);
        verify(service).quitar(1L);
    }

    @Test
    void leerNoExigeRol() {
        resolver(new PrecioSecurityFalso()).clientesDePrecio(10L);
        verify(service).clientesDePrecio(10L);
        verify(service, never()).reservar(any(), any(), any());
    }
}
