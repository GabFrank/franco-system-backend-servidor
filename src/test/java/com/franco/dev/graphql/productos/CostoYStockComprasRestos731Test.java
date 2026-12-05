package com.franco.dev.graphql.productos;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.operaciones.ControlStockNegativo;
import com.franco.dev.domain.operaciones.DevolucionItem;
import com.franco.dev.domain.operaciones.NotaCreditoDevolucionItem;
import com.franco.dev.domain.operaciones.NotaRecepcionItem;
import com.franco.dev.domain.operaciones.VentaItem;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.domain.productos.ProductoCompra;
import com.franco.dev.graphql.operaciones.MovimientoGraphQL;
import com.franco.dev.graphql.operaciones.NotaCreditoDevolucionGraphQL;
import com.franco.dev.graphql.operaciones.compras.VariacionCostoGraphQL;
import com.franco.dev.graphql.operaciones.compras.VariacionCostoPedidoItem;
import com.franco.dev.graphql.operaciones.resolver.ControlStockNegativoResolver;
import com.franco.dev.graphql.operaciones.resolver.DevolucionItemResolver;
import com.franco.dev.graphql.operaciones.resolver.NotaCreditoDevolucionItemResolver;
import com.franco.dev.graphql.operaciones.resolver.VentaItemResolver;
import com.franco.dev.graphql.productos.resolver.ProductoResolver;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.operaciones.MovimientoStockService;
import com.franco.dev.service.operaciones.NotaCreditoDevolucionService;
import com.franco.dev.service.operaciones.NotaRecepcionItemService;
import com.franco.dev.service.operaciones.compras.VariacionCostoService;
import com.franco.dev.service.productos.PrecioSecurityFalso;
import com.franco.dev.service.productos.ProductoService;
import com.franco.dev.service.productos.StockComprasVisibilidad;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * #731: los caminos de costo y de stock de COMPRAS que quedaron afuera de #729/#730.
 * Compras: costo con EDITAR PRODUCTOS, VER PRECIO COSTO o RECIBIR PEDIDOS. Resto: estricto.
 */
class CostoYStockComprasRestos731Test {

    private static final Long COMPRAS = 7L;
    private static final Long LOCAL = 2L;
    private static final Long OTRA = 3L;

    private static <T> T sinConstructor(Class<T> c) {
        return new ObjenesisStd().newInstance(c);
    }

    private static StockComprasVisibilidad visibilidad(PrecioSecurityFalso seg, SucursalService sucursalService) {
        StockComprasVisibilidad v = new StockComprasVisibilidad();
        ReflectionTestUtils.setField(v, "seg", seg);
        ReflectionTestUtils.setField(v, "sucursalService", sucursalService);
        return v;
    }

    private static SucursalService sucursales() {
        SucursalService s = mock(SucursalService.class);
        Sucursal compras = new Sucursal();
        compras.setId(COMPRAS);
        compras.setNombre("COMPRAS");
        Sucursal local = new Sucursal();
        local.setId(LOCAL);
        local.setNombre("CENTRO");
        Sucursal otra = new Sucursal();
        otra.setId(OTRA);
        otra.setNombre("RUTA");
        when(s.findAll2()).thenReturn(Arrays.asList(compras, local, otra));
        return s;
    }

    // ---------- Compras: últimas compras y variación de costo

    private static ProductoResolver resolverConUnaCompra(PrecioSecurityFalso seg) {
        NotaRecepcionItem item = new NotaRecepcionItem();
        item.setCantidadEnNota(3.0);
        item.setPrecioUnitarioEnNota(12840.0);
        item.setCreadoEn(LocalDateTime.now());
        NotaRecepcionItemService nri = mock(NotaRecepcionItemService.class);
        when(nri.findUltimasComprasByProductoId(anyLong(), any())).thenReturn(new PageImpl<>(Collections.singletonList(item)));
        ProductoResolver r = sinConstructor(ProductoResolver.class);
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "notaRecepcionItemService", nri);
        return r;
    }

    private static Producto producto() {
        Producto p = new Producto();
        p.setId(100L);
        return p;
    }

    @Test
    void ultimasComprasSinRolLleganSinPrecio() {
        List<ProductoCompra> l = resolverConUnaCompra(new PrecioSecurityFalso("VER TRANSFERENCIA", "ANALISIS DE CAJA"))
                .productoUltimasCompras(producto());
        assertEquals(1, l.size());
        assertNull(l.get(0).getPrecio());
        assertEquals(3.0, l.get(0).getCantidad()); // lo demás sigue igual
    }

    @Test
    void ultimasComprasConRecibirPedidosOCostoMuestranPrecio() {
        for (String rol : new String[]{"RECIBIR PEDIDOS", "VER PRECIO COSTO", "EDITAR PRODUCTOS", "ADMIN"}) {
            List<ProductoCompra> l = resolverConUnaCompra(new PrecioSecurityFalso(rol)).productoUltimasCompras(producto());
            assertEquals(12840.0, l.get(0).getPrecio(), rol);
        }
    }

    @Test
    void variacionDeCostoSinRolVaciaYConRecibirPedidosCompleta() {
        VariacionCostoService service = mock(VariacionCostoService.class);
        when(service.variaciones(anyLong())).thenReturn(Collections.singletonList(new VariacionCostoPedidoItem()));
        VariacionCostoGraphQL r = sinConstructor(VariacionCostoGraphQL.class);
        ReflectionTestUtils.setField(r, "service", service);

        ReflectionTestUtils.setField(r, "seg", new PrecioSecurityFalso("ANALISIS FINANCIERO"));
        assertTrue(r.variacionCostoPedidoItems(1L).isEmpty());
        verify(service, never()).variaciones(anyLong());

        ReflectionTestUtils.setField(r, "seg", new PrecioSecurityFalso("RECIBIR PEDIDOS"));
        assertEquals(1, r.variacionCostoPedidoItems(1L).size());
    }

    // ---------- Venta y devoluciones: estricto

    @Test
    void costoDeVentaYDevolucionSoloConRolDeCosto() {
        VentaItem vi = new VentaItem();
        vi.setPrecioCosto(5000.0);
        DevolucionItem di = new DevolucionItem();
        di.setCostoUnitario(6000.0);
        NotaCreditoDevolucionItem ni = new NotaCreditoDevolucionItem();
        ni.setCostoUnitario(7000.0);
        ni.setTotal(14000.0);

        VentaItemResolver vr = sinConstructor(VentaItemResolver.class);
        DevolucionItemResolver dr = new DevolucionItemResolver();
        NotaCreditoDevolucionItemResolver nr = new NotaCreditoDevolucionItemResolver();

        // RECIBIR PEDIDOS alcanza en compras, no acá
        PrecioSecurityFalso sinCosto = new PrecioSecurityFalso("RECIBIR PEDIDOS", "VER TRANSFERENCIA");
        for (Object r : new Object[]{vr, dr, nr}) ReflectionTestUtils.setField(r, "seg", sinCosto);
        assertNull(vr.precioCosto(vi));
        assertNull(dr.costoUnitario(di));
        assertNull(nr.costoUnitario(ni));
        assertNull(nr.total(ni));

        PrecioSecurityFalso conCosto = new PrecioSecurityFalso("VER PRECIO COSTO");
        for (Object r : new Object[]{vr, dr, nr}) ReflectionTestUtils.setField(r, "seg", conCosto);
        assertEquals(5000.0, vr.precioCosto(vi));
        assertEquals(6000.0, dr.costoUnitario(di));
        assertEquals(7000.0, nr.costoUnitario(ni));
        assertEquals(14000.0, nr.total(ni));
    }

    private static NotaCreditoDevolucionGraphQL notaCredito(PrecioSecurityFalso precioSeg, TesoreriaSecurityService seg,
                                                            NotaCreditoDevolucionService service) {
        NotaCreditoDevolucionGraphQL r = sinConstructor(NotaCreditoDevolucionGraphQL.class);
        ReflectionTestUtils.setField(r, "precioSeg", precioSeg);
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "service", service);
        return r;
    }

    @Test
    void previewDeAcreditacionYAcreditarPidenRolDeCosto() {
        NotaCreditoDevolucionService service = mock(NotaCreditoDevolucionService.class);
        TesoreriaSecurityService tes = mock(TesoreriaSecurityService.class); // VER TRANSFERENCIA: pasa
        NotaCreditoDevolucionGraphQL r = notaCredito(new PrecioSecurityFalso("VER TRANSFERENCIA"), tes, service);

        assertThrows(GraphQLException.class, () -> r.acreditacionPreview(1L));
        assertThrows(GraphQLException.class, () -> r.acreditarRetiro(1L, "1", null, Collections.emptyList(), null));
        verifyNoInteractions(service);

        NotaCreditoDevolucionGraphQL conCosto = notaCredito(new PrecioSecurityFalso("VER PRECIO COSTO"), tes, service);
        conCosto.acreditacionPreview(1L);
        verify(service).previewAcreditacion(1L);
    }

    // ---------- Stock de COMPRAS deducible

    @Test
    void busquedaNoFiltraNiOrdenaPorStockDeComprasSinRol() {
        ProductoService service = mock(ProductoService.class);
        ProductoGraphQL r = sinConstructor(ProductoGraphQL.class);
        PrecioSecurityFalso seg = new PrecioSecurityFalso("VER PRODUCTOS");
        ReflectionTestUtils.setField(r, "service", service);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(seg, sucursales()));

        r.productoSearch("x", 0, COMPRAS, true, false, true, COMPRAS, true);
        verify(service).findByAll(eq("x"), eq(0), eq(COMPRAS), isNull(), eq(false), eq(true), isNull(), isNull());

        r.productoSearch("y", 0, LOCAL, true, false, true, LOCAL, false);
        verify(service).findByAll(eq("y"), eq(0), eq(LOCAL), eq(true), eq(false), eq(true), eq(LOCAL), eq(false));
    }

    private static MovimientoGraphQL movimientos(PrecioSecurityFalso seg, MovimientoStockService ms) {
        SucursalService sucursalService = sucursales();
        MovimientoGraphQL r = sinConstructor(MovimientoGraphQL.class);
        ReflectionTestUtils.setField(r, "service", ms);
        ReflectionTestUtils.setField(r, "sucursalService", sucursalService);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(seg, sucursalService));
        return r;
    }

    @Test
    void stockConFiltrosSacaComprasSinRol() {
        MovimientoStockService ms = mock(MovimientoStockService.class);
        MovimientoGraphQL r = movimientos(new PrecioSecurityFalso("VER MOVIMIENTO DE STOCK"), ms);
        String ini = "2026-12-01 00:00", fin = "2026-12-05 23:59";

        r.findStockWithFilters(ini, fin, Arrays.asList(COMPRAS, LOCAL), 100L, null, null);
        verify(ms).findStockWithFilters(any(), any(), eq(Collections.singletonList(LOCAL)), eq(100L), any(), any());

        r.findStockWithFilters(ini, fin, null, 101L, null, null); // null = todas → todas menos COMPRAS
        verify(ms).findStockWithFilters(any(), any(), eq(Arrays.asList(LOCAL, OTRA)), eq(101L), any(), any());

        assertNull(r.findStockWithFilters(ini, fin, Collections.singletonList(COMPRAS), 102L, null, null));
        assertTrue(r.findStockPorTipoMovimiento(ini, fin, Collections.singletonList(COMPRAS), 102L, null, null).isEmpty());
        verify(ms, never()).findStockWithFilters(any(), any(), any(), eq(102L), any(), any());
        verify(ms, never()).findStockPorTipoMovimiento(any(), any(), any(), eq(102L), any(), any());
    }

    @Test
    void stockConFiltrosConRolSinCambios() {
        MovimientoStockService ms = mock(MovimientoStockService.class);
        MovimientoGraphQL r = movimientos(new PrecioSecurityFalso("VER STOCK COMPRAS"), ms);
        r.findStockPorTipoMovimiento("2026-12-01 00:00", "2026-12-05 23:59", null, 100L, null, null);
        verify(ms).findStockPorTipoMovimiento(any(), any(), isNull(), eq(100L), any(), any());
    }

    @Test
    void controlDeNegativosOcultaStockDeCompras() {
        MovimientoStockService ms = mock(MovimientoStockService.class);
        when(ms.stockByProductoIdAndSucursalId(anyLong(), anyLong())).thenReturn(-5.0);
        ControlStockNegativoResolver r = new ControlStockNegativoResolver();
        ReflectionTestUtils.setField(r, "movimientoStockService", ms);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(new PrecioSecurityFalso("VER INVENTARIO"), sucursales()));

        ControlStockNegativo enCompras = new ControlStockNegativo();
        enCompras.setSucursalId(COMPRAS);
        enCompras.setProducto(producto());
        enCompras.setStockPrevio(-3.0);
        ControlStockNegativo enLocal = new ControlStockNegativo();
        enLocal.setSucursalId(LOCAL);
        enLocal.setProducto(producto());
        enLocal.setStockPrevio(-1.0);

        assertNull(r.stockPrevio(enCompras));
        assertNull(r.stockActual(enCompras));
        assertEquals(-1.0, r.stockPrevio(enLocal));
        assertEquals(-5.0, r.stockActual(enLocal));
    }
}
