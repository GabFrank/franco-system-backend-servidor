package com.franco.dev.service.grafico;

import com.franco.dev.domain.financiero.GastoPorCategoria;
import com.franco.dev.domain.financiero.GastoPorMes;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.grafico.IngresoGastoSerieGrafico;
import com.franco.dev.domain.grafico.VentasPorHoraSerieGrafico;
import com.franco.dev.domain.operaciones.VentaPorCiudad;
import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorHora;
import com.franco.dev.domain.operaciones.VentaPorMes;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.graphql.financiero.dto.FormaPagoEstadistica;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.graphql.operaciones.dto.ProductoVendidoEstadistica;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.GastoService;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.operaciones.CobroDetalleService;
import com.franco.dev.service.operaciones.DeliveryService;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.operaciones.VentaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/** Con moneda de salida, los graficos de ventas salen del service en moneda; sin ella, del de siempre (#807). */
class GraficoAggregationEnMonedaTest {

    private VentaService ventaService;
    private CobroDetalleService cobroDetalleService;
    private VentaItemService ventaItemService;
    private GastoService gastoService;
    private DeliveryService deliveryService;
    private GraficoVentasEnMonedaService enMoneda;
    private GraficoAggregationService service;
    private MonedaDeSalida dolar;

    @BeforeEach
    void setUp() {
        ventaService = mock(VentaService.class);
        enMoneda = mock(GraficoVentasEnMonedaService.class);
        cobroDetalleService = mock(CobroDetalleService.class);
        ventaItemService = mock(VentaItemService.class);
        gastoService = mock(GastoService.class);
        deliveryService = mock(DeliveryService.class);
        service = new GraficoAggregationService(ventaService, cobroDetalleService,
                ventaItemService, gastoService, mock(SucursalService.class),
                deliveryService, enMoneda);
        Moneda m = new Moneda();
        m.setId(3L);
        m.setDecimales(2);
        dolar = new MonedaDeSalida(m, null, null);
    }

    private static PeriodoGraficoInput periodo(String mes) {
        PeriodoGraficoInput p = new PeriodoGraficoInput();
        p.setEtiqueta(mes);
        p.setInicio("2026-" + mes + "-01 00:00:00");
        p.setFin("2026-" + mes + "-28 23:59:59");
        return p;
    }

    private static VentaPorSucursal sucursal(double total) {
        VentaPorSucursal v = new VentaPorSucursal();
        v.setSucId(1L);
        v.setNombre("A");
        v.setTotal(total);
        v.setCantidadVentas(1.0);
        return v;
    }

    @Test
    void por_sucursal_suma_los_periodos_en_la_moneda() {
        when(enMoneda.porSucursal(any(), any(), eq(dolar)))
                .thenReturn(Collections.singletonList(sucursal(10.25)), Collections.singletonList(sucursal(5.5)));

        List<VentaPorSucursal> l = service.ventasPorSucursalMulti(Arrays.asList(periodo("10"), periodo("11")), dolar);

        assertEquals(15.75, l.get(0).getTotal(), 0.001);
        verifyNoInteractions(ventaService);
    }

    @Test
    void por_ciudad_funcionario_y_hora_van_al_service_en_moneda() {
        VentaPorCiudad c = new VentaPorCiudad();
        c.setNombre("C");
        c.setTotal(7.5);
        when(enMoneda.porCiudad(any(), any(), eq(dolar))).thenReturn(Collections.singletonList(c));
        VentaPorFuncionario f = new VentaPorFuncionario();
        f.setId(9L);
        f.setTotal(3.25);
        when(enMoneda.porFuncionario(any(), any(), eq(1L), eq(Arrays.asList(9L, 8L)), eq(dolar)))
                .thenReturn(Collections.singletonList(f));
        VentaPorHora h = new VentaPorHora();
        h.setTotal(1.5);
        when(enMoneda.porHora("2026-11-01", 1L, dolar)).thenReturn(Collections.singletonList(h));
        List<PeriodoGraficoInput> p = Collections.singletonList(periodo("11"));

        assertEquals(7.5, service.ventasPorCiudadMulti(p, dolar).get(0).getTotal());
        assertEquals(3.25, service.ventasPorFuncionarioMulti(p, Collections.singletonList(1L),
                Arrays.asList(9L, 8L), dolar).get(0).getTotal());
        List<VentasPorHoraSerieGrafico> series = service.ventasPorHoraMulti(p, Collections.singletonList(1L), dolar);
        assertEquals(1.5, series.get(0).getDatos().get(0).getTotal());
        verifyNoInteractions(ventaService);
    }

    @Test
    void delivery_sale_del_service_en_moneda() {
        when(enMoneda.deliveryPorSucursal(any(), any(), eq(dolar)))
                .thenReturn(Collections.singletonList(sucursal(2.5)));

        assertEquals(2.5, service.deliveryPorSucursalMulti(
                Collections.singletonList(periodo("11")), dolar).get(0).getTotal());
        verifyNoInteractions(deliveryService);
    }

    @Test
    void formas_de_pago_en_moneda_con_su_porcentaje() {
        when(cobroDetalleService.obtenerEstadisticasFormaPagoEnMoneda(any(), any(), eq(1L), eq(dolar)))
                .thenReturn(Arrays.asList(formaPago("EFECTIVO", "30.00"), formaPago("TARJETA", "10.00")));

        List<FormaPagoEstadistica> l = service.formaPagoEstadisticasMulti(
                Collections.singletonList(periodo("11")), Collections.singletonList(1L), dolar);

        assertEquals(new BigDecimal("30.00"), l.get(0).getTotalMonto());
        assertEquals(new BigDecimal("75.00"), l.get(0).getPorcentaje());
        verify(cobroDetalleService, never()).obtenerEstadisticasFormaPagoConFiltros(any(), any(), any());
    }

    private static FormaPagoEstadistica formaPago(String descripcion, String total) {
        FormaPagoEstadistica f = new FormaPagoEstadistica();
        f.setDescripcion(descripcion);
        f.setTotalMonto(new BigDecimal(total));
        f.setCantidadTransacciones(1L);
        return f;
    }

    @Test
    void productos_pide_la_moneda_tambien_al_completar_lo_que_falta() {
        ProductoVendidoEstadistica p = new ProductoVendidoEstadistica();
        p.setProductoId(10L);
        p.setCantidad(4.0);
        p.setTotalMonto(8.5);
        when(ventaItemService.obtenerProductosMasVendidos(any(), any(), any(), eq(1L), any(), any(), any(), any(),
                isNull(), eq(dolar))).thenReturn(Collections.singletonList(p));

        List<ProductoVendidoEstadistica> l = service.productosMasVendidosMulti(Collections.singletonList(periodo("11")),
                Arrays.asList(1L, 2L), 1, null, null, false, null, dolar);

        assertEquals(8.5, l.get(0).getTotalMonto());
        verify(ventaItemService).obtenerProductosMasVendidos(any(), any(), any(), eq(2L), any(), any(), any(), any(),
                eq(Collections.singletonList(10L)), eq(dolar));
    }

    @Test
    void sin_moneda_de_salida_sigue_el_camino_de_siempre() {
        when(ventaService.ventaPorSucursal(any(), any())).thenReturn(Collections.singletonList(sucursal(50000)));

        assertEquals(50000.0, service.ventasPorSucursalMulti(
                Collections.singletonList(periodo("11")), null).get(0).getTotal());
        verifyNoInteractions(enMoneda);
    }

    @Test
    void gastos_por_categoria_en_moneda_con_el_servidor() {
        GastoPorCategoria g = new GastoPorCategoria();
        g.setCategoria("FLETE");
        g.setTotal(12.5);
        g.setCantidad(1L);
        when(gastoService.gastosPorCategoriaEnMoneda(any(), any(), eq(0L), eq(dolar)))
                .thenReturn(Collections.singletonList(g));

        assertEquals(12.5, service.gastosPorCategoriaMulti(Collections.singletonList(periodo("11")),
                Collections.singletonList(0L), dolar).get(0).getTotal());
        verify(gastoService, never()).gastosPorCategoria(any(), any(), any());
    }

    @Test
    void ingresos_y_gastos_en_moneda() {
        VentaPorMes v = new VentaPorMes();
        v.setTotal(100.5);
        GastoPorMes g = new GastoPorMes();
        g.setTotal(20.25);
        when(enMoneda.ingresosPorMes(2026, 1L, dolar)).thenReturn(Collections.singletonList(v));
        when(gastoService.gastosPorMesEnMoneda(2026, 1L, dolar)).thenReturn(Collections.singletonList(g));

        IngresoGastoSerieGrafico s = service.ingresosGastosPorMesMulti(
                Collections.singletonList(2026), Collections.singletonList(1L), dolar).get(0);

        assertEquals(100.5, s.getIngresos().get(0).getTotal());
        assertEquals(20.25, s.getGastos().get(0).getTotal());
        verifyNoInteractions(ventaService);
    }

    @Test
    void ingresos_y_gastos_sin_moneda_siguen_como_siempre() {
        service.ingresosGastosPorMesMulti(Collections.singletonList(2026), Collections.singletonList(1L), null);
        verify(ventaService).ventasPorMes(2026, 1L);
        verify(gastoService).gastosPorMes(2026, 1L);
        verifyNoInteractions(enMoneda);
    }
}
