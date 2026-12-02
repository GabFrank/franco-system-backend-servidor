package com.franco.dev.service.productos;

import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.repository.productos.PrecioClienteRepository;
import com.franco.dev.repository.productos.PrecioPorSucursalRepository;
import com.franco.dev.service.configuraciones.ModificacionService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Un precio reservado para clientes no puede ser el principal: el POS lo tomaria solo para todos. */
class PrecioPorSucursalServicePrincipalReservadoTest {

    private PrecioPorSucursalRepository repository;
    private PrecioClienteRepository precioClienteRepository;
    private PrecioPorSucursalService service;

    @BeforeEach
    void setUp() {
        repository = mock(PrecioPorSucursalRepository.class);
        precioClienteRepository = mock(PrecioClienteRepository.class);
        service = new PrecioPorSucursalService(repository, mock(ModificacionService.class), precioClienteRepository);
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(repository.findById(10L)).thenReturn(Optional.of(new PrecioPorSucursal()));
    }

    private static PrecioPorSucursal precio(Long id, boolean principal) {
        PrecioPorSucursal p = new PrecioPorSucursal();
        p.setId(id);
        p.setPrincipal(principal);
        return p;
    }

    @Test
    void hacerPrincipalUnReservadoRechaza() {
        when(precioClienteRepository.existsByPrecioPorSucursalIdAndActivoTrue(10L)).thenReturn(true);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.save(precio(10L, true)));
        assertEquals("Este precio está reservado para clientes: no puede ser el principal.", e.getMessage());
        verify(repository, never()).save(any());
    }

    @Test
    void reservadoNoPrincipalSeGuarda() {
        when(precioClienteRepository.existsByPrecioPorSucursalIdAndActivoTrue(10L)).thenReturn(true);
        assertDoesNotThrow(() -> service.save(precio(10L, false)));
        verify(repository).save(any());
    }

    @Test
    void principalSinReservaSeGuardaComoSiempre() {
        when(precioClienteRepository.existsByPrecioPorSucursalIdAndActivoTrue(10L)).thenReturn(false);
        assertDoesNotThrow(() -> service.save(precio(10L, true)));
        verify(repository).save(any());
    }

    @Test
    void precioNuevoNoConsultaReservas() {
        assertDoesNotThrow(() -> service.save(precio(null, true)));
        verify(precioClienteRepository, never()).existsByPrecioPorSucursalIdAndActivoTrue(any());
    }
}
