package com.franco.dev.service.productos;

import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.repository.productos.PrecioClienteRepository;
import com.franco.dev.repository.productos.PrecioPorSucursalRepository;
import com.franco.dev.service.configuraciones.ModificacionService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Un solo precio principal por presentacion (#719): marcar uno baja a los otros en la misma llamada. */
class PrecioPorSucursalServicePrincipalUnicoTest {

    private static final long PRESENTACION = 7L;

    private PrecioPorSucursalRepository repository;
    private PrecioClienteRepository precioClienteRepository;
    private PrecioPorSucursalService service;

    @BeforeEach
    void setUp() {
        repository = mock(PrecioPorSucursalRepository.class);
        precioClienteRepository = mock(PrecioClienteRepository.class);
        service = new PrecioPorSucursalService(repository, mock(ModificacionService.class), precioClienteRepository);
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(repository.findById(any())).thenReturn(Optional.empty());
    }

    private static PrecioPorSucursal precio(Long id, Boolean principal) {
        Presentacion pre = new Presentacion();
        pre.setId(PRESENTACION);
        PrecioPorSucursal p = new PrecioPorSucursal();
        p.setId(id);
        p.setPrincipal(principal);
        p.setPresentacion(pre);
        p.setPrecio(1000.0);
        p.setActivo(true);
        return p;
    }

    private List<PrecioPorSucursal> guardados() {
        ArgumentCaptor<PrecioPorSucursal> c = ArgumentCaptor.forClass(PrecioPorSucursal.class);
        verify(repository, atLeastOnce()).save(c.capture());
        return c.getAllValues();
    }

    @Test
    void marcarPrincipalBajaALosOtrosAntesDeGuardarlo() {
        PrecioPorSucursal viejo1 = precio(1L, true);
        PrecioPorSucursal viejo2 = precio(2L, true);
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION)).thenReturn(Arrays.asList(viejo1, viejo2));

        service.save(precio(3L, true));

        List<PrecioPorSucursal> g = guardados();
        assertEquals(Arrays.asList(1L, 2L, 3L), g.stream().map(PrecioPorSucursal::getId).collect(Collectors.toList()));
        assertEquals(Boolean.FALSE, g.get(0).getPrincipal());
        assertEquals(Boolean.FALSE, g.get(1).getPrincipal());
        assertEquals(Boolean.TRUE, g.get(2).getPrincipal());
        // Las bajas son copias: la instancia leida no se toca (el registro de modificaciones la usa como «anterior»)
        assertEquals(Boolean.TRUE, viejo1.getPrincipal());
        // Cada baja llega a la base antes que el nuevo principal
        InOrder orden = inOrder(repository);
        orden.verify(repository).save(argThat(p -> p.getId() == 1L));
        orden.verify(repository).flush();
        orden.verify(repository).save(argThat(p -> p.getId() == 3L));
    }

    @Test
    void laBajaConservaElRestoDelPrecio() {
        PrecioPorSucursal viejo = precio(1L, true);
        viejo.setPrecio(80000.0);
        viejo.setActivo(false);
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION)).thenReturn(Collections.singletonList(viejo));

        service.save(precio(3L, true));

        PrecioPorSucursal baja = guardados().get(0);
        assertEquals(80000.0, baja.getPrecio());
        assertEquals(Boolean.FALSE, baja.getActivo());
        assertSame(viejo.getPresentacion(), baja.getPresentacion());
    }

    @Test
    void volverAGuardarElPrincipalNoLoBaja() {
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION))
                .thenReturn(Collections.singletonList(precio(3L, true)));

        service.save(precio(3L, true));

        List<PrecioPorSucursal> g = guardados();
        assertEquals(1, g.size());
        assertEquals(Boolean.TRUE, g.get(0).getPrincipal());
    }

    @Test
    void altaPrincipalBajaAlAnterior() {
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION))
                .thenReturn(Collections.singletonList(precio(1L, true)));

        service.save(precio(null, true));

        List<PrecioPorSucursal> g = guardados();
        assertEquals(2, g.size());
        assertEquals(1L, g.get(0).getId());
        assertEquals(Boolean.FALSE, g.get(0).getPrincipal());
        assertNull(g.get(1).getId());
    }

    @Test
    void sinPresentacionEnLaEntradaUsaLaGuardada() {
        PrecioPorSucursal guardado = precio(3L, false);
        when(repository.findById(3L)).thenReturn(Optional.of(guardado));
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION))
                .thenReturn(Collections.singletonList(precio(1L, true)));
        PrecioPorSucursal entrada = precio(3L, true);
        entrada.setPresentacion(null);

        service.save(entrada);

        assertEquals(Boolean.FALSE, guardados().get(0).getPrincipal());
    }

    @Test
    void guardarNoPrincipalNoTocaALosOtros() {
        service.save(precio(3L, false));
        service.save(precio(4L, null));

        verify(repository, never()).findByPresentacionIdAndPrincipalTrue(any());
        assertEquals(2, guardados().size());
    }

    @Test
    void reservadoRechazaSinBajarANadie() {
        when(precioClienteRepository.existsByPrecioPorSucursalIdAndActivoTrue(3L)).thenReturn(true);

        assertThrows(GraphQLException.class, () -> service.save(precio(3L, true)));

        verify(repository, never()).findByPresentacionIdAndPrincipalTrue(any());
        verify(repository, never()).save(any());
    }

    @Test
    void bloqueaLaPresentacionAntesDeLeerLosPrincipales() {
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION))
                .thenReturn(Collections.singletonList(precio(1L, true)));

        service.save(precio(3L, true));

        // Dos usuarios a la vez: el segundo espera el bloqueo y recien despues ve al primero ya marcado
        InOrder orden = inOrder(repository);
        orden.verify(repository).bloquearPresentacion(PRESENTACION);
        orden.verify(repository).findByPresentacionIdAndPrincipalTrue(PRESENTACION);
    }

    @Test
    void editarUnPrincipalQueYaLoEraNoBajaANadie() {
        // Duplicado viejo (FRIO y NATURAL principales): editar el monto de uno no corrige solo al otro
        when(repository.findById(3L)).thenReturn(Optional.of(precio(3L, true)));
        when(repository.findByPresentacionIdAndPrincipalTrue(PRESENTACION))
                .thenReturn(Arrays.asList(precio(1L, true), precio(3L, true)));

        PrecioPorSucursal editado = precio(3L, true);
        editado.setPrecio(2000.0);
        service.save(editado);

        verify(repository, never()).bloquearPresentacion(any());
        verify(repository, never()).findByPresentacionIdAndPrincipalTrue(any());
        assertEquals(Collections.singletonList(3L),
                guardados().stream().map(PrecioPorSucursal::getId).collect(Collectors.toList()));
    }

    @Test
    void inactivarUnPrincipalDuplicadoNoBajaALosOtros() {
        // ProductoService.inactivarPresentacionesYPrecios vuelve a guardar cada precio con su principal
        when(repository.findById(3L)).thenReturn(Optional.of(precio(3L, true)));
        PrecioPorSucursal inactivo = precio(3L, true);
        inactivo.setActivo(false);

        service.save(inactivo);

        verify(repository, never()).findByPresentacionIdAndPrincipalTrue(any());
        assertEquals(1, guardados().size());
    }

    @Test
    void desmarcarElQueSobraEsLaCorreccionManual() {
        when(repository.findById(1L)).thenReturn(Optional.of(precio(1L, true)));

        service.save(precio(1L, false));

        verify(repository, never()).findByPresentacionIdAndPrincipalTrue(any());
        assertEquals(Boolean.FALSE, guardados().get(0).getPrincipal());
    }
}
