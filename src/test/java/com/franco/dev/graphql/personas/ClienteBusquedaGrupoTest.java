package com.franco.dev.graphql.personas;

import com.franco.dev.service.personas.ClienteService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** #735: la lista de clientes filtra por grupo de convenio (cualquier pertenencia o solo el principal). */
class ClienteBusquedaGrupoTest {

    private ClienteGraphQL resolver;
    private ClienteService service;

    @BeforeEach
    void setUp() {
        resolver = new ObjenesisStd().newInstance(ClienteGraphQL.class);
        service = mock(ClienteService.class);
        ReflectionTestUtils.setField(resolver, "service", service);
    }

    @Test
    void pasaElGrupoYSoloPrincipalAlService() {
        resolver.onSearchWithFilters("ANA", null, 0, 25, 3L, true);
        verify(service).findByAll2("ANA", null, 0, 25, 3L, true);
    }

    @Test
    void soloConElGrupoTambienBusca() {
        resolver.onSearchWithFilters(null, null, 0, 25, 3L, null);
        verify(service).findByAll2(null, null, 0, 25, 3L, false);
    }

    @Test
    void sinNingunFiltroSigueDevolviendoNull() {
        assertNull(resolver.onSearchWithFilters(null, null, 0, 25, null, null));
        verifyNoInteractions(service);
    }
}
