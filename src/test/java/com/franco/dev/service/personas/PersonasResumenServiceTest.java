package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Persona;
import com.franco.dev.repository.personas.PersonaRepository;
import com.franco.dev.repository.personas.UsuarioRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Búsqueda de los buscadores acotados: qué se manda a la consulta y los topes. */
class PersonasResumenServiceTest {

    private final UsuarioRepository usuarios = mock(UsuarioRepository.class);
    private final PersonaRepository personas = mock(PersonaRepository.class);
    private final PersonasResumenService servicio = new PersonasResumenService(usuarios, personas);

    @Test
    void textoCortoONuloNoBusca() {
        assertTrue(servicio.buscarUsuarios(null, true).isEmpty());
        assertTrue(servicio.buscarUsuarios(" a ", true).isEmpty());
        assertTrue(servicio.buscarPersonas("a", 0, 10, true).getContent().isEmpty());
        verifyNoInteractions(usuarios, personas);
    }

    @Test
    void elDocumentoSoloCoincideCompleto() {
        assertEquals("•", PersonasResumenService.documento("12345", true));
        assertEquals("123456", PersonasResumenService.documento("123456", true));
        // Sin el rol de buscar personas, ni completo.
        assertEquals("•", PersonasResumenService.documento("123456", false));
        // Un fragmento de documento no entra como comodín: solo nombre, apodo o nickname parcial.
        servicio.buscarUsuarios("4567", true);
        verify(usuarios).buscarResumen(eq(4567L), eq("%4567%"), eq("•"), any(Pageable.class));
    }

    @Test
    void numerosSonIdExacto() {
        assertEquals(42L, PersonasResumenService.id("42"));
        assertEquals(-1L, PersonasResumenService.id("4a2"));
        assertEquals(-1L, PersonasResumenService.id("1234567890123456789"));
    }

    @Test
    void losComodinesDelUsuarioValenLiteral() {
        assertEquals("%JUAN!%PE!_Z!!%", PersonasResumenService.like("juan%pe_z!"));
    }

    @Test
    void usuariosConTope() {
        servicio.buscarUsuarios("ju", false);
        ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
        verify(usuarios).buscarResumen(eq(-1L), eq("%JU%"), eq("•"), p.capture());
        assertEquals(PersonasResumenService.MAXIMO_FILAS, p.getValue().getPageSize());
    }

    @Test
    void personasConTopeDePagina() {
        when(personas.buscarResumen(anyLong(), anyString(), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<Persona>(Collections.emptyList()));
        servicio.buscarPersonas("ju", 3, 100000, false);
        ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
        verify(personas).buscarResumen(eq(-1L), eq("%JU%"), eq("•"), p.capture());
        assertEquals(PersonasResumenService.MAXIMO_FILAS, p.getValue().getPageSize());
        assertEquals(3, p.getValue().getPageNumber());
    }

    @Test
    void sinTextoSoloElPrincipio() {
        when(personas.buscarResumen(anyLong(), anyString(), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<Persona>(Collections.emptyList()));
        Page<Persona> segunda = servicio.buscarPersonas(null, 1, 15, false);
        assertTrue(segunda.getContent().isEmpty());
        verifyNoInteractions(personas);
        Persona una = new Persona();
        when(personas.buscarResumen(anyLong(), anyString(), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(una), PageRequest.of(0, 20), 5934));
        Page<Persona> primera = servicio.buscarPersonas("%", 0, 50, false);
        ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
        verify(personas).buscarResumen(eq(-1L), eq("%"), eq("•"), p.capture());
        assertEquals(PersonasResumenService.MAXIMO_SIN_TEXTO, p.getValue().getPageSize());
        // Una sola página: sin «siguiente» que vuelva vacía.
        assertEquals(1, primera.getTotalElements());
        assertFalse(primera.hasNext());
    }
}
