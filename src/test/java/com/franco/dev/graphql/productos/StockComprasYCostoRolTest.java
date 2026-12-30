package com.franco.dev.graphql.productos;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.operaciones.dto.StockLoteDto;
import com.franco.dev.domain.operaciones.dto.StockLoteSucursalDto;
import com.franco.dev.domain.operaciones.dto.StockPorSucursalDto;
import com.franco.dev.domain.productos.CostoPorProducto;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.graphql.operaciones.MovimientoGraphQL;
import com.franco.dev.graphql.operaciones.MovimientoStockLoteGraphQL;
import com.franco.dev.graphql.productos.resolver.ProductoResolver;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.operaciones.MovimientoStockLoteService;
import com.franco.dev.service.operaciones.MovimientoStockService;
import com.franco.dev.service.operaciones.ReporteMovimientosProductoService;
import com.franco.dev.service.productos.CostosPorProductoService;
import com.franco.dev.service.productos.PrecioSecurityFalso;
import com.franco.dev.service.productos.StockComprasVisibilidad;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * #729: el stock de COMPRAS solo con VER STOCK COMPRAS. #730: el costo solo con EDITAR PRODUCTOS o
 * VER PRECIO COSTO. Siempre según la sesión, y devolviendo null (no error) donde el campo viaja
 * anidado o el cliente lo muestra como oculto.
 */
class StockComprasYCostoRolTest {

    private static final Long COMPRAS = 7L;
    private static final Long LOCAL = 2L;
    private static final Long PRODUCTO = 100L;

    private static StockComprasVisibilidad visibilidad(PrecioSecurityFalso seg) {
        SucursalService sucursalService = mock(SucursalService.class);
        Sucursal compras = new Sucursal();
        compras.setId(COMPRAS);
        compras.setNombre("COMPRAS");
        Sucursal local = new Sucursal();
        local.setId(LOCAL);
        local.setNombre("CENTRO");
        when(sucursalService.findAll2()).thenReturn(Arrays.asList(compras, local));
        StockComprasVisibilidad v = new StockComprasVisibilidad();
        ReflectionTestUtils.setField(v, "seg", seg);
        ReflectionTestUtils.setField(v, "sucursalService", sucursalService);
        return v;
    }

    // ---------- #729 stock de COMPRAS

    private static ProductoGraphQL productoGraphQL(PrecioSecurityFalso seg, MovimientoStockService ms) {
        ProductoGraphQL r = new ObjenesisStd().newInstance(ProductoGraphQL.class);
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(seg));
        ReflectionTestUtils.setField(r, "movimientoStockService", ms);
        return r;
    }

    private static MovimientoStockService stockFijo() {
        MovimientoStockService ms = mock(MovimientoStockService.class);
        when(ms.stockByProductoIdAndSucursalId(anyLong(), anyLong())).thenReturn(-40.0);
        when(ms.stockByProductoId(anyLong())).thenReturn(60.0);
        when(ms.stockByProductoIdExcluyendoNombresSucursal(anyLong(), any())).thenReturn(100.0);
        when(ms.stockPorSucursales(anyLong())).thenReturn(new ArrayList<>(Arrays.asList(
                new StockPorSucursalDto(COMPRAS, -40.0), new StockPorSucursalDto(LOCAL, 100.0))));
        return ms;
    }

    @Test
    void sinRolComprasNoSaleEnLaListaNiPorSucursal() {
        MovimientoStockService ms = stockFijo();
        ProductoGraphQL r = productoGraphQL(new PrecioSecurityFalso("VER PRODUCTOS"), ms);

        List<StockPorSucursalDto> filas = r.stockPorSucursales(PRODUCTO);
        assertEquals(1, filas.size());
        assertEquals(LOCAL, filas.get(0).getSucursalId());
        assertNull(r.productoPorSucursalStock(PRODUCTO, COMPRAS));
        assertEquals(-40.0, r.productoPorSucursalStock(PRODUCTO, LOCAL)); // otra sucursal: igual que siempre
    }

    @Test
    void conRolComprasSeVeTodo() {
        MovimientoStockService ms = stockFijo();
        ProductoGraphQL r = productoGraphQL(new PrecioSecurityFalso("VER STOCK COMPRAS"), ms);

        assertEquals(2, r.stockPorSucursales(PRODUCTO).size());
        assertEquals(-40.0, r.productoPorSucursalStock(PRODUCTO, COMPRAS));
    }

    @Test
    void adminVeCompras() {
        ProductoGraphQL r = productoGraphQL(new PrecioSecurityFalso("ADMIN"), stockFijo());
        assertEquals(-40.0, r.productoPorSucursalStock(PRODUCTO, COMPRAS));
    }

    private static MovimientoGraphQL movimientoGraphQL(PrecioSecurityFalso seg, MovimientoStockService ms) {
        MovimientoGraphQL r = new ObjenesisStd().newInstance(MovimientoGraphQL.class);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(seg));
        ReflectionTestUtils.setField(r, "service", ms);
        return r;
    }

    @Test
    void stockPorProductoSinRolOcultaComprasYLaSacaDelTotal() {
        MovimientoStockService ms = stockFijo();
        MovimientoGraphQL r = movimientoGraphQL(new PrecioSecurityFalso(), ms);

        assertNull(r.stockPorProducto(PRODUCTO, COMPRAS));
        assertNull(r.stockByProductoIdExeptMovimientoId(PRODUCTO, 1L, COMPRAS));
        assertNull(r.stockByProductoIdAntesDeFecha(PRODUCTO, COMPRAS, "2026-12-01T00:00:00"));
        assertEquals(100.0, r.stockPorProducto(PRODUCTO, null));
        verify(ms).stockByProductoIdExcluyendoNombresSucursal(PRODUCTO, Collections.singletonList("COMPRAS"));
        verify(ms, never()).stockByProductoId(anyLong());
    }

    @Test
    void stockPorProductoConRolDevuelveElTotalCompleto() {
        MovimientoStockService ms = stockFijo();
        MovimientoGraphQL r = movimientoGraphQL(new PrecioSecurityFalso("VER STOCK COMPRAS"), ms);

        assertEquals(60.0, r.stockPorProducto(PRODUCTO, null));
        assertEquals(-40.0, r.stockPorProducto(PRODUCTO, COMPRAS));
    }

    @Test
    void elReporteDeMovimientosNoTraeComprasSinRol() {
        assertEquals(Collections.singletonList(LOCAL), sucursalesDelReporte(new PrecioSecurityFalso(), null));
        // «Todas» en el desktop llega como [null], y es lo mismo que no filtrar.
        assertEquals(Collections.singletonList(LOCAL),
                sucursalesDelReporte(new PrecioSecurityFalso(), Collections.singletonList(null)));
        assertEquals(Collections.emptyList(),
                sucursalesDelReporte(new PrecioSecurityFalso(), Collections.singletonList(COMPRAS)));
        assertEquals(Collections.singletonList(COMPRAS),
                sucursalesDelReporte(new PrecioSecurityFalso("VER STOCK COMPRAS"), Collections.singletonList(COMPRAS)));
    }

    /** Las sucursales que el resolver le pasa al reporte para esa sesión. */
    private static List<Long> sucursalesDelReporte(PrecioSecurityFalso seg, List<Long> pedidas) {
        ReporteMovimientosProductoService reporte = mock(ReporteMovimientosProductoService.class);
        StockComprasVisibilidad v = visibilidad(seg);
        MovimientoGraphQL r = new ObjenesisStd().newInstance(MovimientoGraphQL.class);
        ReflectionTestUtils.setField(r, "stockCompras", v);
        ReflectionTestUtils.setField(r, "sucursalService", ReflectionTestUtils.getField(v, "sucursalService"));
        ReflectionTestUtils.setField(r, "reporteMovimientosProducto", reporte);
        r.reporteMovimientosProducto("2026-12-01 00:00", "2026-12-28 23:59", pedidas, PRODUCTO, null, null);
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<Long>> c = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(reporte).generar(any(), any(), c.capture(), eq(PRODUCTO), isNull(), isNull());
        return c.getValue();
    }

    @Test
    void lotesDeComprasSinRolSalenSinSaldo() {
        PrecioSecurityFalso seg = new PrecioSecurityFalso();
        MovimientoStockLoteService service = mock(MovimientoStockLoteService.class);
        StockLoteDto lote = new StockLoteDto();
        lote.setLoteId(1L);
        lote.setCantidadDisponible(12.0);
        when(service.stockPorLote(PRODUCTO, COMPRAS)).thenReturn(new ArrayList<>(Collections.singletonList(lote)));
        StockLoteSucursalDto filaCompras = new StockLoteSucursalDto();
        filaCompras.setSucursalId(COMPRAS);
        StockLoteSucursalDto filaLocal = new StockLoteSucursalDto();
        filaLocal.setSucursalId(LOCAL);
        when(service.stockLotePorSucursal(1L)).thenReturn(new ArrayList<>(Arrays.asList(filaCompras, filaLocal)));

        MovimientoStockLoteGraphQL r = new ObjenesisStd().newInstance(MovimientoStockLoteGraphQL.class);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(seg));
        ReflectionTestUtils.setField(r, "service", service);

        List<StockLoteDto> lotes = r.stockPorLote(PRODUCTO, COMPRAS);
        assertEquals(1, lotes.size());
        assertNull(lotes.get(0).getCantidadDisponible());
        List<StockLoteSucursalDto> desglose = r.stockLotePorSucursal(1L);
        assertEquals(1, desglose.size());
        assertEquals(LOCAL, desglose.get(0).getSucursalId());

        // Sin sucursal, el saldo del lote se suma sin COMPRAS.
        r.buscarStockPorLote(null, null, null, null, null, null, null, null, 0, 20);
        verify(service).buscarStockPorLote(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                isNull(), eq(true), any());
        // Con COMPRAS elegida, nada.
        assertTrue(r.buscarStockPorLote(null, COMPRAS, null, null, null, null, null, null, 0, 20).isEmpty());
    }

    @Test
    void existenciaTotalSinRolNoIncluyeCompras() {
        PrecioSecurityFalso seg = new PrecioSecurityFalso();
        MovimientoStockService ms = stockFijo();
        ProductoResolver r = new ObjenesisStd().newInstance(ProductoResolver.class);
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "stockCompras", visibilidad(seg));
        ReflectionTestUtils.setField(r, "movimientoStockService", ms);
        Producto p = new Producto();
        p.setId(PRODUCTO);

        assertEquals(100.0, r.existenciaTotal(p));
        verify(ms, never()).stockByProductoId(anyLong());
    }

    // ---------- #730 costo

    private static ProductoResolver resolverCosto(PrecioSecurityFalso seg, CostosPorProductoService costos) {
        ProductoResolver r = new ObjenesisStd().newInstance(ProductoResolver.class);
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "costosPorProductoService", costos);
        return r;
    }

    @Test
    void costoSinRolEsNullYNiSeConsulta() {
        CostosPorProductoService costos = mock(CostosPorProductoService.class);
        Producto p = new Producto();
        p.setId(PRODUCTO);

        // VER PRODUCTOS, CREAR PRECIOS o roles de compras no alcanzan (decisión: modo estricto).
        assertNull(resolverCosto(new PrecioSecurityFalso("VER PRODUCTOS", "CREAR PRECIOS", "RECIBIR PEDIDOS"), costos).costo(p));
        verifyNoInteractions(costos);
    }

    @Test
    void costoConEditarProductosVerPrecioCostoOAdmin() {
        CostosPorProductoService costos = mock(CostosPorProductoService.class);
        CostoPorProducto c = new CostoPorProducto();
        when(costos.findLastByProductoId(PRODUCTO)).thenReturn(c);
        Producto p = new Producto();
        p.setId(PRODUCTO);

        assertSame(c, resolverCosto(new PrecioSecurityFalso("EDITAR PRODUCTOS"), costos).costo(p));
        assertSame(c, resolverCosto(new PrecioSecurityFalso("VER PRECIO COSTO"), costos).costo(p));
        assertSame(c, resolverCosto(new PrecioSecurityFalso("ADMIN"), costos).costo(p));
    }

    @Test
    void historialDeCostosSinRolSeRechaza() {
        CostosPorProductoService costos = mock(CostosPorProductoService.class);
        CostoPorProductoGraphQL r = new ObjenesisStd().newInstance(CostoPorProductoGraphQL.class);
        ReflectionTestUtils.setField(r, "seg", new PrecioSecurityFalso("VER PRODUCTOS"));
        ReflectionTestUtils.setField(r, "service", costos);

        assertThrows(GraphQLException.class, () -> r.costosPorProductoId(PRODUCTO, 0, 10));
        verifyNoInteractions(costos);
    }

    @Test
    void lucroPorProductoEsSoloAdmin() {
        ProductoGraphQL r = new ObjenesisStd().newInstance(ProductoGraphQL.class);
        ReflectionTestUtils.setField(r, "seg", new PrecioSecurityFalso("EDITAR PRODUCTOS", "VER PRECIO COSTO"));

        assertThrows(GraphQLException.class, () -> r.lucroPorProducto(null, null, null, 1L, null, null, null, null, null));
        assertThrows(GraphQLException.class,
                () -> r.lucroPorProductoList(null, null, null, null, null, null, null, null, null, null));
    }
}
