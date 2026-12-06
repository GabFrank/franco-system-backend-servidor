package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.graphql.personas.input.ClienteInput;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.PersonaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Optional;

import graphql.GraphQLException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Tope de descuento propio del cliente: lo que no viene en el input se conserva al guardar. */
class ClienteDescuentoTopeTest {

    private ClienteGraphQL resolver;
    private ClienteService service;
    private Persona persona;
    private com.franco.dev.service.personas.ClienteGrupoConvenioService gruposCliente;

    @BeforeEach
    void setUp() {
        resolver = new ObjenesisStd().newInstance(ClienteGraphQL.class);
        service = mock(ClienteService.class);
        PersonaService personaService = mock(PersonaService.class);
        ReflectionTestUtils.setField(resolver, "service", service);
        gruposCliente = mock(com.franco.dev.service.personas.ClienteGrupoConvenioService.class);
        ReflectionTestUtils.setField(resolver, "reglasConvenio",
                new com.franco.dev.service.personas.ReglasConvenioService(gruposCliente));
        ReflectionTestUtils.setField(resolver, "personaService", personaService);
        ReflectionTestUtils.setField(resolver, "funcionarioService", mock(FuncionarioService.class));
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "VER PERSONAS"));
        persona = new Persona();
        persona.setId(7L);
        when(personaService.findById(7L)).thenReturn(Optional.of(persona));
        when(service.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void saveClienteConservaElTopeDeDescuento() {
        Cliente previo = new Cliente();
        previo.setId(9L);
        previo.setPersona(persona);
        previo.setDescuentoTopePorcentaje(new BigDecimal("25.00"));
        when(service.findById(9L)).thenReturn(Optional.of(previo));
        ClienteInput in = new ClienteInput();
        in.setId(9L);
        in.setPersonaId(7L);

        resolver.saveCliente(in);

        ArgumentCaptor<Cliente> guardado = ArgumentCaptor.forClass(Cliente.class);
        verify(service).save(guardado.capture());
        assertEquals(0, new BigDecimal("25.00").compareTo(guardado.getValue().getDescuentoTopePorcentaje()));
    }

    private Cliente clienteConTope(String tope) {
        Cliente c = new Cliente();
        c.setId(9L);
        c.setPersona(persona);
        if (tope != null) c.setDescuentoTopePorcentaje(new BigDecimal(tope));
        when(service.findById(9L)).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    void sinTesoreriaGestionarNoGuarda() {
        clienteConTope("25.00");
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "VER PERSONAS"));
        assertThrows(GraphQLException.class, () -> resolver.saveClienteDescuentoTope(9L, new BigDecimal("10")));
        verify(service, never()).save(any());
    }

    @Test
    void porcentajeFueraDeRangoSeRechaza() {
        clienteConTope(null);
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        for (String v : new String[]{"0", "-1", "100.01", "0.004"}) {
            GraphQLException ex = assertThrows(GraphQLException.class,
                    () -> resolver.saveClienteDescuentoTope(9L, new BigDecimal(v)), v);
            assertEquals("El tope de descuento del cliente tiene que ser mayor a 0 y hasta 100. "
                    + "Vacío = usa el tope general.", ex.getMessage());
        }
        verify(service, never()).save(any());
    }

    @Test
    void guardaRedondeadoAEscala2() {
        clienteConTope(null);
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        Cliente r = resolver.saveClienteDescuentoTope(9L, new BigDecimal("33.333"));
        assertEquals(new BigDecimal("33.33"), r.getDescuentoTopePorcentaje());
    }

    @Test
    void nullQuitaElTope() {
        clienteConTope("25.00");
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        resolver.saveClienteDescuentoTope(9L, null);
        ArgumentCaptor<Cliente> g = ArgumentCaptor.forClass(Cliente.class);
        verify(service).save(g.capture());
        assertNull(g.getValue().getDescuentoTopePorcentaje());
    }

    @Test
    void clienteInexistente() {
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        when(service.findById(99L)).thenReturn(Optional.empty());
        GraphQLException ex = assertThrows(GraphQLException.class,
                () -> resolver.saveClienteDescuentoTope(99L, new BigDecimal("10")));
        assertEquals("No existe el cliente 99", ex.getMessage());
    }

    private void enGrupo(String tope) {
        com.franco.dev.domain.personas.GrupoConvenio g = new com.franco.dev.domain.personas.GrupoConvenio();
        g.setNombre("BODEGA");
        g.setActivo(true);
        g.setDescuentoTopePorcentaje(tope == null ? null : new BigDecimal(tope));
        when(gruposCliente.principalActivo(9L)).thenReturn(Optional.of(g));
    }

    /** #735: con un grupo principal con tope, el cliente no puede tener tope propio. */
    @Test
    void conGrupoConTopeNoSePuedeFijarTopePropio() {
        clienteConTope(null);
        enGrupo("20");
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        GraphQLException ex = assertThrows(GraphQLException.class,
                () -> resolver.saveClienteDescuentoTope(9L, new BigDecimal("10")));
        assertTrue(ex.getMessage().contains("grupo BODEGA (20%)"), ex.getMessage());
        verify(service, never()).save(any());
    }

    @Test
    void conGrupoConTopeSePuedeQuitarElPropio() {
        clienteConTope("25.00");
        enGrupo("20");
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        resolver.saveClienteDescuentoTope(9L, null);
        verify(service).save(any());
    }

    @Test
    void conGrupoSinTopeSePuedeFijarTopePropio() {
        clienteConTope(null);
        enGrupo(null);
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "TESORERIA GESTIONAR"));
        Cliente r = resolver.saveClienteDescuentoTope(9L, new BigDecimal("10"));
        assertEquals(0, new BigDecimal("10").compareTo(r.getDescuentoTopePorcentaje()));
    }
}
