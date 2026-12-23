package com.franco.dev.service.grafico;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.grafico.VentasPorHoraSerieGrafico;
import com.franco.dev.domain.operaciones.VentaPorCiudad;
import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorHora;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.GastoService;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.operaciones.CobroDetalleService;
import com.franco.dev.service.operaciones.DeliveryService;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.operaciones.VentaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Con moneda de salida, los graficos de ventas salen del service en moneda; sin ella, del de siempre (#807). */
class GraficoAggregationEnMonedaTest {

    private VentaService ventaService;
    private GraficoVentasEnMonedaService enMoneda;
    private GraficoAggregationService service;
    private MonedaDeSalida dolar;

    @BeforeEach
    void setUp() {
        ventaService = mock(VentaService.class);
        enMoneda = mock(GraficoVentasEnMonedaService.class);
        service = new GraficoAggregationService(ventaService, mock(CobroDetalleService.class),
                mock(VentaItemService.class), mock(GastoService.class), mock(SucursalService.class),
                mock(DeliveryService.class), enMoneda);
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
    void sin_moneda_de_salida_sigue_el_camino_de_siempre() {
        when(ventaService.ventaPorSucursal(any(), any())).thenReturn(Collections.singletonList(sucursal(50000)));

        assertEquals(50000.0, service.ventasPorSucursalMulti(
                Collections.singletonList(periodo("11")), null).get(0).getTotal());
        verifyNoInteractions(enMoneda);
    }
}
