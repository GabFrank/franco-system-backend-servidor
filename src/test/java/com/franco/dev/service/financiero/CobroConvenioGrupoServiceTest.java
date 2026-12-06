package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.dto.CobroConvenioCliente;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.repository.financiero.VentaCreditoRepository;
import com.franco.dev.repository.personas.ClienteGrupoConvenioRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** #735: el cobro por grupo hace lo mismo que "Cobrar todo" de hoy, para los clientes del grupo, en una transaccion. */
class CobroConvenioGrupoServiceTest {

    private VentaCreditoRepository ventas;
    private VentaCreditoService ventaCreditoService;
    private ClienteGrupoConvenioRepository miembros;
    private CobroConvenioGrupoService service;

    @BeforeEach
    void setUp() {
        ventas = mock(VentaCreditoRepository.class);
        ventaCreditoService = mock(VentaCreditoService.class);
        miembros = mock(ClienteGrupoConvenioRepository.class);
        service = new CobroConvenioGrupoService(ventas, ventaCreditoService, miembros);
        when(ventaCreditoService.save(any())).thenAnswer(i -> i.getArgument(0));
        when(miembros.findClienteIdsDeGrupo(3L, true)).thenReturn(Arrays.asList(5L, 6L));
        when(miembros.findClienteIdsDeGrupo(3L, false)).thenReturn(Arrays.asList(5L, 6L, 7L));
    }

    private static VentaCredito venta(Long id, Long clienteId, String nombre, double valor, EstadoVentaCredito estado) {
        Persona p = new Persona();
        p.setNombre(nombre);
        p.setDocumento("CI" + clienteId);
        Cliente c = new Cliente();
        c.setId(clienteId);
        c.setPersona(p);
        VentaCredito v = new VentaCredito();
        v.setId(id);
        v.setSucursalId(2L);
        v.setCliente(c);
        v.setValorTotal(valor);
        v.setEstado(estado);
        return v;
    }

    @Test
    void previewDevuelveDeudaYCantidadPorCliente() {
        when(ventas.resumenAbiertasDeGrupo(3L, true)).thenReturn(Collections.singletonList(
                new Object[]{5L, "ANA", "CI5", true, 2L, 150000d}));
        List<CobroConvenioCliente> r = service.preview(3L, true);
        assertEquals(1, r.size());
        assertEquals(5L, r.get(0).getClienteId());
        assertEquals("ANA", r.get(0).getNombre());
        assertEquals(2, r.get(0).getCantidadVentas());
        assertEquals(150000d, r.get(0).getDeuda());
        assertTrue(r.get(0).getPrincipal());
    }

    @Test
    void cobrarFinalizaSoloLasAbiertas() {
        VentaCredito abierta = venta(10L, 5L, "ANA", 100000d, EstadoVentaCredito.ABIERTO);
        VentaCredito yaCobrada = venta(11L, 5L, "ANA", 50000d, EstadoVentaCredito.FINALIZADO);
        when(ventas.findAbiertasDeClientes(anyCollection())).thenReturn(Arrays.asList(abierta, yaCobrada));
        List<CobroConvenioCliente> r = service.cobrar(3L, Collections.singletonList(5L), true);
        assertEquals(EstadoVentaCredito.FINALIZADO, abierta.getEstado());
        assertNotNull(abierta.getFechaCobro());
        assertNull(yaCobrada.getFechaCobro());
        verify(ventaCreditoService).save(abierta);
        verify(ventaCreditoService, never()).save(yaCobrada);
        assertEquals(1, r.size());
        assertEquals(1, r.get(0).getCantidadVentas());
        assertEquals(100000d, r.get(0).getDeuda());
        assertEquals(10L, r.get(0).getVentas().get(0).getId());
        assertEquals(2L, r.get(0).getVentas().get(0).getSucursalId());
    }

    @Test
    void clienteFueraDelGrupoRechazaTodo() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.cobrar(3L, Arrays.asList(5L, 99L), true));
        assertEquals("El cliente 99 no es del grupo.", e.getMessage());
        verify(ventaCreditoService, never()).save(any());
    }

    @Test
    void soloPrincipalExcluyeALosSecundarios() {
        assertThrows(GraphQLException.class, () -> service.cobrar(3L, Collections.singletonList(7L), true));
        when(ventas.findAbiertasDeClientes(anyCollection())).thenReturn(Collections.emptyList());
        assertTrue(service.cobrar(3L, Collections.singletonList(7L), false).isEmpty());
    }

    @Test
    void listaVaciaNoHaceNada() {
        assertTrue(service.cobrar(3L, Collections.emptyList(), true).isEmpty());
        verifyNoInteractions(ventas, ventaCreditoService);
    }
}
