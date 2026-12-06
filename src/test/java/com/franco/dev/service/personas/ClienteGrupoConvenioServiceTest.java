package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.ClienteGrupoConvenio;
import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.repository.personas.ClienteGrupoConvenioRepository;
import com.franco.dev.repository.personas.GrupoConvenioRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ClienteGrupoConvenioServiceTest {

    private ClienteGrupoConvenioRepository miembros;
    private GrupoConvenioRepository grupos;
    private ClienteGrupoConvenioService service;
    private final List<ClienteGrupoConvenio> guardadas = new ArrayList<>();

    @BeforeEach
    void setUp() {
        miembros = mock(ClienteGrupoConvenioRepository.class);
        grupos = mock(GrupoConvenioRepository.class);
        service = new ClienteGrupoConvenioService(miembros, grupos);
        when(miembros.findByClienteIdOrderByIdAsc(5L)).thenReturn(guardadas);
        when(miembros.save(any())).thenAnswer(i -> i.getArgument(0));
        grupo(1L, "Bodega", true);
        grupo(2L, "Restaurante", true);
        grupo(3L, "Farmacia", false);
    }

    private GrupoConvenio grupo(Long id, String nombre, boolean activo) {
        GrupoConvenio g = new GrupoConvenio();
        g.setId(id);
        g.setNombre(nombre);
        g.setActivo(activo);
        when(grupos.findById(id)).thenReturn(Optional.of(g));
        return g;
    }

    private ClienteGrupoConvenio miembro(Long grupoId, boolean principal) {
        ClienteGrupoConvenio m = new ClienteGrupoConvenio();
        m.setId(100L + grupoId);
        m.setClienteId(5L);
        m.setGrupoConvenio(grupos.findById(grupoId).get());
        m.setPrincipal(principal);
        guardadas.add(m);
        return m;
    }

    @Test
    void listaVaciaBorraTodo() {
        ClienteGrupoConvenio m = miembro(1L, true);
        assertTrue(service.reemplazar(5L, Collections.emptyList(), null, null).isEmpty());
        verify(miembros).delete(m);
    }

    @Test
    void principalFueraDeLaListaSeRechaza() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.reemplazar(5L, Arrays.asList(1L, 2L), 3L, null));
        assertEquals("El grupo principal tiene que ser uno de los grupos del cliente.", e.getMessage());
        verify(miembros, never()).save(any());
    }

    @Test
    void variosGruposSinPrincipalSeRechaza() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.reemplazar(5L, Arrays.asList(1L, 2L), null, null));
        assertEquals("Elegí cuál es el grupo principal.", e.getMessage());
    }

    @Test
    void unSoloGrupoQuedaPrincipal() {
        List<ClienteGrupoConvenio> r = service.reemplazar(5L, Collections.singletonList(1L), null, null);
        assertEquals(1, r.size());
        assertTrue(r.get(0).getPrincipal());
        assertEquals(1L, r.get(0).getGrupoConvenio().getId());
    }

    @Test
    void grupoInactivoNuevoSeRechaza() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.reemplazar(5L, Arrays.asList(1L, 3L), 1L, null));
        assertEquals("El grupo Farmacia está inactivo.", e.getMessage());
    }

    @Test
    void grupoInactivoQueYaTeniaSeConserva() {
        miembro(3L, false);
        miembro(1L, true);
        List<ClienteGrupoConvenio> r = service.reemplazar(5L, Arrays.asList(1L, 3L), 1L, null);
        assertEquals(2, r.size());
    }

    @Test
    void cambiarElPrincipalApagaElViejoAntesDePrenderElNuevo() {
        ClienteGrupoConvenio viejo = miembro(1L, true);
        ClienteGrupoConvenio otro = miembro(2L, false);
        service.reemplazar(5L, Arrays.asList(1L, 2L), 2L, null);
        assertFalse(viejo.getPrincipal());
        assertTrue(otro.getPrincipal());
        // El indice unico parcial: el principal viejo tiene que quedar en false en la base antes del nuevo.
        InOrder orden = inOrder(miembros);
        orden.verify(miembros).saveAndFlush(viejo);
        orden.verify(miembros).save(otro);
    }
}
