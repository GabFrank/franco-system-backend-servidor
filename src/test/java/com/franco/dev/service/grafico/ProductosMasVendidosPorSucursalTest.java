package com.franco.dev.service.grafico;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.grafico.DesgloseSucursalGrafico;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.graphql.operaciones.dto.ProductoVendidoEstadistica;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.GastoService;
import com.franco.dev.service.operaciones.CobroDetalleService;
import com.franco.dev.service.operaciones.DeliveryService;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.operaciones.VentaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProductosMasVendidosPorSucursalTest {

    private VentaItemService ventaItemService;
    private SucursalService sucursalService;
    private GraficoAggregationService service;

    @BeforeEach
    void setUp() {
        ventaItemService = mock(VentaItemService.class);
        sucursalService = mock(SucursalService.class);
        service = new GraficoAggregationService(
                mock(VentaService.class),
                mock(CobroDetalleService.class),
                ventaItemService,
                mock(GastoService.class),
                sucursalService,
                mock(DeliveryService.class),
                mock(GraficoVentasEnMonedaService.class));
        when(sucursalService.findById(anyLong())).thenAnswer(inv -> {
            Sucursal s = new Sucursal();
            s.setNombre("SUC " + inv.getArgument(0));
            return Optional.of(s);
        });
    }

    private static PeriodoGraficoInput periodo() {
        PeriodoGraficoInput p = new PeriodoGraficoInput();
        p.setEtiqueta("Dic 2026");
        p.setInicio("2026-12-01 00:00:00");
        p.setFin("2026-12-31 23:59:59");
        return p;
    }

    private static ProductoVendidoEstadistica item(long id, double cantidad, double total) {
        ProductoVendidoEstadistica e = new ProductoVendidoEstadistica();
        e.setProductoId(id);
        e.setDescripcion("P" + id);
        e.setCantidad(cantidad);
        e.setTotalMonto(total);
        return e;
    }

    @Test
    void conVariasSucursalesDesglosaYCompletaLoQueQuedoFueraDelTopDeUnaSucursal() {
        // Top 1 de cada sucursal: la 1 devuelve el producto 10, la 2 el producto 20.
        when(ventaItemService.obtenerProductosMasVendidos(any(), any(), eq(1), eq(1L), any(), any(), any(), any(), isNull(), isNull()))
                .thenReturn(Collections.singletonList(item(10, 50, 5000)));
        when(ventaItemService.obtenerProductosMasVendidos(any(), any(), eq(1), eq(2L), any(), any(), any(), any(), isNull(), isNull()))
                .thenReturn(Collections.singletonList(item(20, 30, 3000)));
        // El 10 también vendió en la 2, pero no entró en su top: se completa.
        when(ventaItemService.obtenerProductosMasVendidos(any(), any(), eq(1), eq(2L), any(), any(), any(), any(),
                eq(Collections.singletonList(10L)), isNull()))
                .thenReturn(Collections.singletonList(item(10, 5, 500)));

        List<ProductoVendidoEstadistica> res = service.productosMasVendidosMulti(
                Collections.singletonList(periodo()), Arrays.asList(1L, 2L), 1, null, null, false, null, null);

        assertEquals(1, res.size());
        ProductoVendidoEstadistica p = res.get(0);
        assertEquals(10L, p.getProductoId());
        assertEquals(55.0, p.getCantidad());
        assertEquals(5500.0, p.getTotalMonto());

        List<DesgloseSucursalGrafico> d = p.getDesgloseSucursales();
        assertEquals(2, d.size());
        assertEquals(1L, d.get(0).getSucursalId());
        assertEquals("SUC 1", d.get(0).getSucursal());
        assertEquals(50.0, d.get(0).getCantidad());
        assertEquals(5000.0, d.get(0).getTotal());
        assertEquals(2L, d.get(1).getSucursalId());
        assertEquals(5.0, d.get(1).getCantidad());
        assertEquals(500.0, d.get(1).getTotal());
    }

    @Test
    void conUnaSolaSucursalNoDesglosaNiConsultaDeMas() {
        when(ventaItemService.obtenerProductosMasVendidos(any(), any(), eq(10), eq(1L), any(), any(), any(), any(), isNull(), isNull()))
                .thenReturn(Arrays.asList(item(10, 50, 5000), item(20, 30, 3000)));

        List<ProductoVendidoEstadistica> res = service.productosMasVendidosMulti(
                Collections.singletonList(periodo()), Collections.singletonList(1L), 10, null, null, false, null, null);

        assertEquals(2, res.size());
        assertTrue(res.get(0).getDesgloseSucursales().isEmpty());
        assertEquals(62.5, res.get(0).getPorcentaje());
        verify(ventaItemService, times(1)).obtenerProductosMasVendidos(
                any(), any(), anyInt(), any(), any(), any(), any(), any(), any(), any());
    }
}
