package com.franco.dev.graphql.productos.resolver;

import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.service.productos.PrecioClienteService;
import com.franco.dev.service.productos.PrecioPorSucursalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * El kiosco no muestra precios reservados (preciosPublicos); la ficha del producto sigue viendo todos
 * (precios), y cada precio dice si es reservado y para quien.
 */
class PresentacionPreciosPublicosTest {

    private PrecioPorSucursalService precioService;
    private PrecioClienteService precioClienteService;
    private PresentacionResolver presentacionResolver;
    private PrecioPorSucursalResolver precioResolver;
    private Presentacion presentacion;

    private static PrecioPorSucursal precio(long id) {
        PrecioPorSucursal p = new PrecioPorSucursal();
        p.setId(id);
        return p;
    }

    @BeforeEach
    void setUp() {
        precioService = mock(PrecioPorSucursalService.class);
        precioClienteService = mock(PrecioClienteService.class);
        presentacionResolver = new PresentacionResolver();
        ReflectionTestUtils.setField(presentacionResolver, "precioPorSucursalService", precioService);
        ReflectionTestUtils.setField(presentacionResolver, "precioClienteService", precioClienteService);
        precioResolver = new PrecioPorSucursalResolver();
        ReflectionTestUtils.setField(precioResolver, "precioClienteService", precioClienteService);
        presentacion = new Presentacion();
        presentacion.setId(7L);
        when(precioService.findByPresentacionId(7L)).thenReturn(Arrays.asList(precio(10L), precio(20L)));
        Map<Long, Set<Long>> foto = new HashMap<>();
        foto.put(10L, new TreeSet<>(Arrays.asList(55L, 60L)));
        when(precioClienteService.snapshot()).thenReturn(foto);
    }

    @Test
    void preciosPublicosExcluyeReservados() {
        List<PrecioPorSucursal> publicos = presentacionResolver.preciosPublicos(presentacion);
        assertEquals(1, publicos.size());
        assertEquals(20L, publicos.get(0).getId());
    }

    @Test
    void preciosSigueDevolviendoTodos() {
        assertEquals(2, presentacionResolver.precios(presentacion).size());
    }

    @Test
    void reservadoYClientesPorPrecio() {
        assertTrue(precioResolver.reservado(precio(10L)));
        assertEquals(Arrays.asList(55L, 60L), precioResolver.clientesReservadosIds(precio(10L)));
        assertFalse(precioResolver.reservado(precio(20L)));
        assertEquals(Collections.emptyList(), precioResolver.clientesReservadosIds(precio(20L)));
    }
}
