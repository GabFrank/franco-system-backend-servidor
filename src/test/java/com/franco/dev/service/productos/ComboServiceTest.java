package com.franco.dev.service.productos;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.productos.*;
import com.franco.dev.graphql.productos.input.ComboInput;
import com.franco.dev.graphql.productos.input.ComboItemInput;
import com.franco.dev.repository.empresarial.SucursalRepository;
import com.franco.dev.repository.productos.ComboItemRepository;
import com.franco.dev.repository.productos.ComboRepository;
import com.franco.dev.repository.productos.ComboSucursalRepository;
import com.franco.dev.repository.productos.PresentacionRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ComboServiceTest {

    private ComboRepository repository;
    private ComboItemRepository itemRepository;
    private ComboSucursalRepository sucursalComboRepository;
    private PresentacionRepository presentacionRepository;
    private SucursalRepository sucursalRepository;
    private ComboService service;

    @BeforeEach
    void setUp() {
        repository = mock(ComboRepository.class);
        itemRepository = mock(ComboItemRepository.class);
        sucursalComboRepository = mock(ComboSucursalRepository.class);
        presentacionRepository = mock(PresentacionRepository.class);
        sucursalRepository = mock(SucursalRepository.class);
        service = new ComboService(repository, itemRepository, sucursalComboRepository, presentacionRepository, sucursalRepository);
        when(repository.save(any(Combo.class))).thenAnswer(inv -> {
            Combo c = inv.getArgument(0);
            if (c.getId() == null) c.setId(10L);
            return c;
        });
        presentacion(1L, "VINO", false);
        presentacion(2L, "PAN DULCE", false);
        presentacion(3L, "BOLSA", false);
        presentacion(4L, "QUESO", true);
    }

    private Presentacion presentacion(Long id, String nombre, boolean balanza) {
        Producto prod = new Producto();
        prod.setDescripcion(nombre);
        prod.setBalanza(balanza);
        Presentacion p = new Presentacion();
        p.setId(id);
        p.setProducto(prod);
        when(presentacionRepository.findById(id)).thenReturn(Optional.of(p));
        when(presentacionRepository.getById(id)).thenReturn(p);
        return p;
    }

    private static ComboItemInput item(long presentacionId, double cantidad) {
        ComboItemInput i = new ComboItemInput();
        i.setPresentacionId(presentacionId);
        i.setCantidad(cantidad);
        return i;
    }

    private static ComboInput input(String codigo, ComboItemInput... items) {
        ComboInput in = new ComboInput();
        in.setCodigo(codigo);
        in.setDescripcion("canasta navideña");
        in.setItems(Arrays.asList(items));
        return in;
    }

    private void rechaza(ComboInput in, String fragmento) {
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.guardar(in, null));
        assertTrue(e.getMessage().contains(fragmento), e.getMessage());
        verify(repository, never()).save(any());
    }

    @Test
    void altaNormalizaYGuardaItems() {
        Combo c = service.guardar(input(" 00123 ", item(1, 2), item(3, 1)), null);
        assertEquals("00123", c.getCodigo());
        assertEquals("CANASTA NAVIDEÑA", c.getDescripcion());
        assertTrue(c.getActivo());
        assertTrue(c.getTodasSucursales());
        verify(itemRepository, times(2)).save(any(ComboItem.class));
        verify(sucursalComboRepository, never()).save(any());
    }

    @Test
    void codigoVacioOConEspacios() {
        rechaza(input("  ", item(1, 1)), "necesita un código");
        rechaza(input("001 23", item(1, 1)), "sin espacios");
    }

    @Test
    void borrarRechazaUnComboVendido() {
        when(repository.existsById(5L)).thenReturn(true);
        when(repository.tieneVentas(5L)).thenReturn(true);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.borrar(5L));
        assertTrue(e.getMessage().contains("desactivalo"), e.getMessage());
        verify(repository, never()).deleteById(any());

        when(repository.existsById(6L)).thenReturn(true);
        assertTrue(service.borrar(6L));
        verify(repository).deleteById(6L);
    }

    @Test
    void ventasValidaFechasYPasaElFinExclusivo() {
        when(repository.existsById(8L)).thenReturn(true);
        service.ventas(8L, "2026-12-01", "2026-12-31");
        verify(repository).ventasPorSucursal(8L, java.time.LocalDateTime.of(2026, 12, 1, 0, 0),
                java.time.LocalDateTime.of(2027, 1, 1, 0, 0));

        assertTrue(assertThrows(GraphQLException.class, () -> service.ventas(8L, "01/12/2026", "2026-12-31"))
                .getMessage().contains("año-mes-día"));
        assertTrue(assertThrows(GraphQLException.class, () -> service.ventas(8L, "2026-12-31", "2026-12-01"))
                .getMessage().contains("anterior"));
        assertTrue(assertThrows(GraphQLException.class, () -> service.ventas(8L, "2025-12-01", "2026-12-31"))
                .getMessage().contains("hasta un año"));
        service.ventas(8L, "2024-01-01", "2024-12-31"); // 366 dias (bisiesto): entra
        assertTrue(assertThrows(GraphQLException.class, () -> service.ventas(9L, "2026-12-01", "2026-12-31"))
                .getMessage().contains("no existe"));
    }

    @Test
    void precioDelCombo() {
        ComboInput conDecimales = input("00001", item(1, 1));
        conDecimales.setPrecio(40000.5);
        rechaza(conDecimales, "sin decimales");
        ComboInput enCero = input("00001", item(1, 1));
        enCero.setPrecio(0d);
        rechaza(enCero, "mayor a 0");
        ComboInput ok = input("00001", item(1, 1));
        ok.setPrecio(40000d);
        assertEquals(40000d, service.guardar(ok, null).getPrecio());
        assertNull(service.guardar(input("00001", item(1, 1)), null).getPrecio(), "sin precio = la suma");
    }

    @Test
    void codigoSoloNumeros() {
        // El lector convertia el guion en apostrofo con el teclado en espanol (prueba del 08/12).
        rechaza(input("ZZ-1", item(1, 1)), "solo puede tener números");
        rechaza(input("CANASTA1", item(1, 1)), "solo puede tener números");
    }

    @Test
    void codigoDeOtroCombo() {
        when(repository.existeOtroConCodigo("00001", null)).thenReturn(true);
        rechaza(input("00001", item(1, 1)), "otro combo");
    }

    @Test
    void codigoDeUnProducto() {
        when(repository.existeCodigoDeProducto("7840001")).thenReturn(true);
        rechaza(input("7840001", item(1, 1)), "es de un producto");
    }

    @Test
    void sinItemsRepetidosYCantidades() {
        rechaza(input("00001"), "al menos un producto");
        rechaza(input("00001", item(1, 1), item(1, 2)), "repetido");
        rechaza(input("00001", item(1, 0)), "mayor a 0");
        rechaza(input("00001", item(1, 1.5)), "entera");
    }

    @Test
    void balanzaAceptaCantidadNoEntera() {
        service.guardar(input("00001", item(4, 1.5)), null);
        verify(itemRepository).save(argThat(i -> i.getCantidad() == 1.5));
    }

    @Test
    void soloAlgunasSucursalesExigeAlMenosUna() {
        ComboInput in = input("00001", item(1, 1));
        in.setTodasSucursales(false);
        rechaza(in, "al menos una sucursal");

        in.setSucursalIds(Arrays.asList(24L, 24L));
        Sucursal s = new Sucursal();
        s.setId(24L);
        when(sucursalRepository.findById(24L)).thenReturn(Optional.of(s));
        service.guardar(in, null);
        verify(sucursalComboRepository, times(1)).save(any(ComboSucursal.class));
    }

    @Test
    void editarBorraLoQueSobraAntesDeInsertar() {
        Combo existente = new Combo();
        existente.setId(10L);
        when(repository.findById(10L)).thenReturn(Optional.of(existente));
        ComboItem vino = itemExistente(100L, existente, 1L, 2.0);
        ComboItem pan = itemExistente(101L, existente, 2L, 1.0);
        when(itemRepository.findByComboIdOrderById(10L)).thenReturn(Arrays.asList(vino, pan));

        ComboInput in = input("00001", item(1, 3), item(3, 1));
        in.setId(10L);
        service.guardar(in, null);

        InOrder orden = inOrder(itemRepository);
        orden.verify(itemRepository).deleteAll(Collections.singletonList(pan));
        orden.verify(itemRepository).flush();
        ArgumentCaptor<ComboItem> guardados = ArgumentCaptor.forClass(ComboItem.class);
        orden.verify(itemRepository, times(2)).save(guardados.capture());
        assertSame(vino, guardados.getAllValues().get(0));
        assertEquals(3.0, vino.getCantidad());
        assertEquals(3L, guardados.getAllValues().get(1).getPresentacion().getId());
    }

    @Test
    void editarSinCambiosNoReescribeItems() {
        Combo existente = new Combo();
        existente.setId(10L);
        when(repository.findById(10L)).thenReturn(Optional.of(existente));
        ComboItem vino = itemExistente(100L, existente, 1L, 2.0);
        when(itemRepository.findByComboIdOrderById(10L)).thenReturn(Collections.singletonList(vino));
        ComboInput in = input("00001", item(1, 2));
        in.setId(10L);
        service.guardar(in, null);
        verify(itemRepository, never()).save(any());
        verify(itemRepository, never()).deleteAll(anyList());
    }

    private ComboItem itemExistente(Long id, Combo combo, Long presentacionId, Double cantidad) {
        ComboItem i = new ComboItem();
        i.setId(id);
        i.setCombo(combo);
        i.setPresentacion(presentacionRepository.findById(presentacionId).get());
        i.setCantidad(cantidad);
        return i;
    }
}
