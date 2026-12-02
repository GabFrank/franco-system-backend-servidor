package com.franco.dev.service.productos;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.PrecioCliente;
import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.repository.productos.PrecioClienteRepository;
import com.franco.dev.service.personas.ClienteService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Reservar un precio para clientes (SPEC-PRECIO-RESERVADO-CLIENTE.md). */
class PrecioClienteServiceTest {

    private PrecioClienteRepository repository;
    private PrecioPorSucursalService precioService;
    private ClienteService clienteService;
    private PrecioClienteService service;
    private PrecioPorSucursal precio;
    private Usuario autor;

    @BeforeEach
    void setUp() {
        repository = mock(PrecioClienteRepository.class);
        precioService = mock(PrecioPorSucursalService.class);
        clienteService = mock(ClienteService.class);
        service = new PrecioClienteService(repository, precioService, clienteService);
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        precio = new PrecioPorSucursal();
        precio.setId(10L);
        precio.setPrincipal(false);
        when(precioService.findById(10L)).thenReturn(Optional.of(precio));
        for (long id : new long[]{55L, 60L}) {
            Cliente c = new Cliente();
            c.setId(id);
            when(clienteService.findById(id)).thenReturn(Optional.of(c));
        }
        when(clienteService.findById(77L)).thenReturn(Optional.empty());
        autor = new Usuario();
        autor.setId(3L);
    }

    private static String mensaje(org.junit.jupiter.api.function.Executable e) {
        return assertThrows(GraphQLException.class, e).getMessage();
    }

    private PrecioCliente existente(Long id, Long clienteId, boolean activo) {
        PrecioCliente pc = new PrecioCliente();
        pc.setId(id);
        pc.setPrecioPorSucursal(precio);
        Cliente c = new Cliente();
        c.setId(clienteId);
        pc.setCliente(c);
        pc.setActivo(activo);
        return pc;
    }

    @Test
    void reservarGuardaUnaFilaActivaPorCliente() {
        service.reservar(10L, Arrays.asList(55L, 60L), autor);
        verify(repository, times(2)).save(argThat(pc -> Boolean.TRUE.equals(pc.getActivo())
                && pc.getPrecioPorSucursal() == precio && pc.getUsuario() == autor && pc.getCreadoEn() != null));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void reservarConIdsQueLleganComoIntegerDelGraphQL() {
        // [Int] del schema: graphql-java entrega Integer aunque el metodo declare List<Long> (borrado de tipos).
        List ids = Arrays.asList(55, 60);
        service.reservar(10L, ids, autor);
        verify(repository, times(2)).save(any());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void reservarClienteCeroComoIntegerRechaza() {
        List ids = Collections.singletonList(0);
        assertEquals("El consumidor final no puede tener precios reservados.",
                mensaje(() -> service.reservar(10L, ids, autor)));
    }

    @Test
    void reservarPrecioPrincipalRechaza() {
        precio.setPrincipal(true);
        assertEquals("Un precio principal no se puede reservar: elegí otro precio como principal primero.",
                mensaje(() -> service.reservar(10L, Collections.singletonList(55L), autor)));
        verify(repository, never()).save(any());
    }

    @Test
    void reservarPrecioInexistenteRechaza() {
        when(precioService.findById(99L)).thenReturn(Optional.empty());
        assertEquals("El precio 99 no existe.", mensaje(() -> service.reservar(99L, Collections.singletonList(55L), autor)));
    }

    @Test
    void reservarSinClientesRechaza() {
        assertEquals("Elegí al menos un cliente.", mensaje(() -> service.reservar(10L, Collections.emptyList(), autor)));
        assertEquals("Elegí al menos un cliente.", mensaje(() -> service.reservar(10L, null, autor)));
    }

    @Test
    void reservarClienteCeroRechaza() {
        assertEquals("El consumidor final no puede tener precios reservados.",
                mensaje(() -> service.reservar(10L, Arrays.asList(55L, 0L), autor)));
        verify(repository, never()).save(any());
    }

    @Test
    void reservarClienteInexistenteRechazaTodoONada() {
        assertEquals("Cliente no encontrado: 77", mensaje(() -> service.reservar(10L, Arrays.asList(55L, 77L), autor)));
        verify(repository, never()).save(any());
    }

    @Test
    void reservarDosVecesNoDuplica() {
        when(repository.findByPrecioPorSucursalIdAndClienteId(10L, 55L)).thenReturn(Optional.of(existente(1L, 55L, true)));
        service.reservar(10L, Collections.singletonList(55L), autor);
        verify(repository, never()).save(any());
    }

    @Test
    void quitarYVolverAReservarReactiva() {
        PrecioCliente quitado = existente(1L, 55L, false);
        when(repository.findByPrecioPorSucursalIdAndClienteId(10L, 55L)).thenReturn(Optional.of(quitado));
        service.reservar(10L, Collections.singletonList(55L), autor);
        verify(repository).save(quitado);
        assertEquals(1L, quitado.getId());
        assertTrue(quitado.getActivo());
    }

    @Test
    void quitarDejaInactivoNoBorra() {
        PrecioCliente pc = existente(1L, 55L, true);
        when(repository.findById(1L)).thenReturn(Optional.of(pc));
        PrecioCliente r = service.quitar(1L);
        assertFalse(r.getActivo());
        verify(repository).save(pc);
        verify(repository, never()).delete(any());
        verify(repository, never()).deleteById(any());
    }

    @Test
    void quitarInexistenteRechaza() {
        when(repository.findById(8L)).thenReturn(Optional.empty());
        assertEquals("La reserva 8 no existe.", mensaje(() -> service.quitar(8L)));
    }

    @Test
    void snapshotAgrupaYSeInvalidaAlReservarOQuitar() {
        when(repository.findByActivoTrue()).thenReturn(Arrays.asList(existente(1L, 60L, true), existente(2L, 55L, true)));
        Map<Long, Set<Long>> foto = service.snapshot();
        assertEquals(new TreeSet<>(Arrays.asList(55L, 60L)), foto.get(10L));
        service.snapshot();
        verify(repository, times(1)).findByActivoTrue();
        service.reservar(10L, Collections.singletonList(55L), autor);
        service.snapshot();
        verify(repository, times(2)).findByActivoTrue();
        when(repository.findById(1L)).thenReturn(Optional.of(existente(1L, 60L, true)));
        service.quitar(1L);
        service.snapshot();
        verify(repository, times(3)).findByActivoTrue();
    }
}
