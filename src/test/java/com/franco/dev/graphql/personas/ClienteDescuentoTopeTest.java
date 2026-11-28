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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Tope de descuento propio del cliente: lo que no viene en el input se conserva al guardar. */
class ClienteDescuentoTopeTest {

    private ClienteGraphQL resolver;
    private ClienteService service;
    private Persona persona;

    @BeforeEach
    void setUp() {
        resolver = new ObjenesisStd().newInstance(ClienteGraphQL.class);
        service = mock(ClienteService.class);
        PersonaService personaService = mock(PersonaService.class);
        ReflectionTestUtils.setField(resolver, "service", service);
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
}
