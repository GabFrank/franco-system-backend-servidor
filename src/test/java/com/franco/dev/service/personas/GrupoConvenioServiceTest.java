package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.graphql.personas.input.GrupoConvenioInput;
import com.franco.dev.repository.personas.ClienteGrupoConvenioRepository;
import com.franco.dev.repository.personas.GrupoConvenioRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GrupoConvenioServiceTest {

    private GrupoConvenioRepository repo;
    private ClienteGrupoConvenioRepository miembros;
    private GrupoConvenioService service;

    @BeforeEach
    void setUp() {
        repo = mock(GrupoConvenioRepository.class);
        miembros = mock(ClienteGrupoConvenioRepository.class);
        service = new GrupoConvenioService(repo, miembros);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(repo.findByNombreNormalizado(any())).thenReturn(Optional.empty());
    }

    private static GrupoConvenioInput input(String nombre, Double tope, Double limite) {
        GrupoConvenioInput in = new GrupoConvenioInput();
        in.setNombre(nombre);
        in.setDescuentoTopePorcentaje(tope);
        in.setLimiteCredito(limite);
        return in;
    }

    @Test
    void nombreRepetidoSeRechaza() {
        GrupoConvenio otro = new GrupoConvenio();
        otro.setId(9L);
        when(repo.findByNombreNormalizado(" bodega ")).thenReturn(Optional.of(otro));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.save(input(" bodega ", null, null), null));
        assertEquals("Ya existe un grupo de convenio con ese nombre.", e.getMessage());
    }

    @Test
    void nombreVacioSeRechaza() {
        assertThrows(GraphQLException.class, () -> service.save(input("  ", null, null), null));
    }

    @Test
    void topeFueraDeRangoSeRechaza() {
        assertThrows(GraphQLException.class, () -> service.save(input("Bodega", 0d, null), null));
        assertThrows(GraphQLException.class, () -> service.save(input("Bodega", 100.01d, null), null));
    }

    @Test
    void limiteNoPositivoSeRechaza() {
        assertThrows(GraphQLException.class, () -> service.save(input("Bodega", null, 0d), null));
    }

    @Test
    void guardaRedondeadoYActivoPorDefecto() {
        GrupoConvenio g = service.save(input(" Bodega ", 12.345d, 500000d), null);
        assertEquals("Bodega", g.getNombre());
        assertEquals(new BigDecimal("12.35"), g.getDescuentoTopePorcentaje());
        assertEquals(new BigDecimal("500000.00"), g.getLimiteCredito());
        assertTrue(g.getActivo());
        assertNotNull(g.getCreadoEn());
    }

    @Test
    void borrarConClientesLoInactiva() {
        GrupoConvenio g = new GrupoConvenio();
        g.setId(1L);
        g.setActivo(true);
        when(repo.findById(1L)).thenReturn(Optional.of(g));
        when(miembros.existsByGrupoConvenioId(1L)).thenReturn(true);
        assertFalse(service.delete(1L));
        assertFalse(g.getActivo());
        verify(repo, never()).delete(any());
    }

    @Test
    void borrarSinClientesLoBorra() {
        GrupoConvenio g = new GrupoConvenio();
        g.setId(1L);
        when(repo.findById(1L)).thenReturn(Optional.of(g));
        when(miembros.existsByGrupoConvenioId(1L)).thenReturn(false);
        assertTrue(service.delete(1L));
        verify(repo).delete(g);
    }
}
