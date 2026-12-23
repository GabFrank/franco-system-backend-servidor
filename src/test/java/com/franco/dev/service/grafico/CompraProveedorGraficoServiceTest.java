package com.franco.dev.service.grafico;

import com.franco.dev.domain.grafico.CompraPorProveedor;
import com.franco.dev.domain.grafico.CompraProveedorDetalle;
import com.franco.dev.domain.grafico.CompraProveedorProducto;
import com.franco.dev.domain.grafico.DesglosePeriodoGrafico;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.service.financiero.MonedaDeSalida;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CompraProveedorGraficoServiceTest {

    @Test
    void parsearMesAceptaYyyyMmYFechaCompleta() {
        assertEquals(YearMonth.of(2026, 11), CompraProveedorGraficoService.parsearMes("2026-11"));
        assertEquals(YearMonth.of(2026, 11), CompraProveedorGraficoService.parsearMes(" 2026-11-01 00:00:00 "));
        assertThrows(IllegalArgumentException.class, () -> CompraProveedorGraficoService.parsearMes("11/2026"));
        assertThrows(IllegalArgumentException.class, () -> CompraProveedorGraficoService.parsearMes(null));
    }

    @Test
    void variacionSinMesAnteriorEsNula() {
        assertNull(CompraProveedorGraficoService.variacion(100, 0));
        assertEquals(50.0, CompraProveedorGraficoService.variacion(150, 100));
        assertEquals(-25.0, CompraProveedorGraficoService.variacion(75, 100));
        assertEquals(33.33, CompraProveedorGraficoService.variacion(4, 3));
    }

    @Test
    void completarTotalesRellenaLaEvolucionConCerosYTomaMesAnteriorYAnioAnterior() {
        YearMonth ym = YearMonth.of(2026, 11);
        Map<String, double[]> serie = new HashMap<>();
        serie.put("2026-11", new double[]{300, 3});
        serie.put("2026-10", new double[]{200, 2});
        serie.put("2025-11", new double[]{150, 1});
        serie.put("2026-05", new double[]{50, 1});

        CompraProveedorDetalle d = new CompraProveedorDetalle();
        CompraProveedorGraficoService.completarTotales(d, ym, serie);

        assertEquals(300.0, d.getTotal());
        assertEquals(3, d.getCantidadNotas());
        assertEquals(200.0, d.getTotalMesAnterior());
        assertEquals(50.0, d.getVariacionMesAnterior());
        assertEquals(150.0, d.getTotalMismoMesAnioAnterior());
        assertEquals(100.0, d.getVariacionAnioAnterior());

        List<DesglosePeriodoGrafico> ev = d.getEvolucion();
        assertEquals(12, ev.size());
        assertEquals("2025-12", ev.get(0).getEtiqueta(), "el año anterior queda fuera de la evolución");
        assertEquals("2026-11", ev.get(11).getEtiqueta());
        assertEquals(0.0, ev.get(0).getTotal());
        assertEquals(50.0, ev.get(5).getTotal());
        assertEquals(300.0, ev.get(11).getTotal());
    }

    @Test
    void mesSinComprasDaCerosYVariacionNula() {
        CompraProveedorDetalle d = new CompraProveedorDetalle();
        CompraProveedorGraficoService.completarTotales(d, YearMonth.of(2026, 1), new HashMap<>());
        assertEquals(0.0, d.getTotal());
        assertEquals(0, d.getCantidadNotas());
        assertNull(d.getVariacionMesAnterior());
        assertEquals(12, d.getEvolucion().size());
        assertEquals("2025-02", d.getEvolucion().get(0).getEtiqueta());
    }

    @Test
    void topPorIndiceOrdenaDescendenteDescartaCerosYCorta() {
        Map<Long, double[]> m = new HashMap<>();
        m.put(1L, new double[]{10, 500});
        m.put(2L, new double[]{30, 100});
        m.put(3L, new double[]{0, 900});
        m.put(4L, new double[]{30, 50});
        assertEquals(Arrays.asList(2L, 4L, 1L), CompraProveedorGraficoService.topPorIndice(m, 0, 10));
        assertEquals(Arrays.asList(3L, 1L), CompraProveedorGraficoService.topPorIndice(m, 1, 2));
    }

    @Test
    void armarProductosCruzaCompradoConVendido() {
        Map<Long, double[]> comprados = new HashMap<>();
        comprados.put(1L, new double[]{24, 120000});
        Map<Long, double[]> vendidos = new HashMap<>();
        vendidos.put(1L, new double[]{10, 80000});
        vendidos.put(2L, new double[]{5, 9000});
        Map<Long, String> desc = new HashMap<>();
        desc.put(1L, "COCA 2L");
        Map<Long, Integer> otros = new HashMap<>();
        otros.put(2L, 2);

        List<CompraProveedorProducto> lista = CompraProveedorGraficoService.armarProductos(
                Arrays.asList(1L, 2L), comprados, vendidos, desc, otros);

        CompraProveedorProducto p1 = lista.get(0);
        assertEquals("COCA 2L", p1.getDescripcion());
        assertEquals(24.0, p1.getCantidadComprada());
        assertEquals(10.0, p1.getCantidadVendida());
        assertEquals(0, p1.getOtrosProveedores());
        CompraProveedorProducto p2 = lista.get(1);
        assertEquals("Producto 2", p2.getDescripcion());
        assertEquals(0.0, p2.getCantidadComprada(), "vendido sin compra en el mes");
        assertEquals(2, p2.getOtrosProveedores());
    }

    @Test
    void ordenarYRecortarCalculaPorcentajeSobreTodosAntesDeCortar() {
        List<CompraPorProveedor> todos = Arrays.asList(prov(1, 600), prov(2, 300), prov(3, 100), prov(4, 0));
        List<CompraPorProveedor> top = CompraProveedorGraficoService.ordenarYRecortar(todos, 2);
        assertEquals(2, top.size());
        assertEquals(1L, top.get(0).getProveedorId());
        assertEquals(60.0, top.get(0).getPorcentaje());
        assertEquals(30.0, top.get(1).getPorcentaje());
    }

    @Test
    void limiteYSucursales() {
        assertEquals(10, CompraProveedorGraficoService.limite(null));
        assertEquals(10, CompraProveedorGraficoService.limite(0));
        assertEquals(100, CompraProveedorGraficoService.limite(5000));
        assertNull(CompraProveedorGraficoService.sucursalesFiltro(null));
        assertNull(CompraProveedorGraficoService.sucursalesFiltro(Arrays.asList(null, 0L)));
        assertEquals(Arrays.asList(2L, 5L), CompraProveedorGraficoService.sucursalesFiltro(Arrays.asList(2L, 5L, 2L)));
    }

    @Test
    void sinSucursalesSeCuentaLaNotaEnteraYConSucursalesSoloLoRepartido() {
        org.springframework.jdbc.core.namedparam.MapSqlParameterSource sin =
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource();
        CompraProveedorGraficoService.Alcance todo = CompraProveedorGraficoService.alcance(null, sin);
        assertFalse(todo.from.contains("distribucion"));
        assertEquals("", todo.filtro);
        assertTrue(todo.monto().startsWith("COALESCE(i.cantidad_en_nota, 0) *"), "sin multiplicar por la presentación");
        assertFalse(sin.hasValue("sucIds"));

        org.springframework.jdbc.core.namedparam.MapSqlParameterSource con =
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource();
        CompraProveedorGraficoService.Alcance parte =
                CompraProveedorGraficoService.alcance(Arrays.asList(3L, 12L), con);
        assertTrue(parte.from.contains("JOIN operaciones.nota_recepcion_item_distribucion dist"));
        assertTrue(parte.filtro.contains("dist.sucursal_influencia_id IN (:sucIds)"));
        assertTrue(parte.monto().startsWith("COALESCE(dist.cantidad, 0) *"));
        assertEquals(Arrays.asList(3L, 12L), con.getValue("sucIds"));
    }

    @Test
    void conProveedorDevuelveSoloEseConElPorcentajeSobreTodos() {
        List<CompraPorProveedor> todos = Arrays.asList(prov(1L, 600), prov(2L, 300), prov(3L, 100));
        List<CompraPorProveedor> solo = CompraProveedorGraficoService.ordenarYRecortar(todos, 10, 3L);
        assertEquals(1, solo.size());
        assertEquals(3L, solo.get(0).getProveedorId());
        assertEquals(10.0, solo.get(0).getPorcentaje(), 0.001);
        assertTrue(CompraProveedorGraficoService.ordenarYRecortar(todos, 10, 99L).isEmpty());
    }

    private static CompraPorProveedor prov(long id, double total) {
        CompraPorProveedor c = new CompraPorProveedor();
        c.setProveedorId(id);
        c.setTotal(total);
        c.setCantidadNotas(1);
        return c;
    }

    @Test
    void enOtraMonedaLaNotaEnEsaMonedaNoSeConvierteYElRestoVaALaCotizacionDeSuFecha() {
        MonedaDeSalida dolar = new MonedaDeSalida(new Moneda(), null, null);
        dolar.getMoneda().setId(3L);
        org.springframework.jdbc.core.namedparam.MapSqlParameterSource params =
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource();
        CompraProveedorGraficoService.Alcance a = CompraProveedorGraficoService.alcance(null, params, dolar);

        assertTrue(a.monto().contains("nr.moneda_id = :salidaId"), a.monto());
        assertTrue(a.from.contains("nr.fecha >= k.desde"), a.from);
        assertEquals(3L, params.getValue("salidaId"));
        assertFalse(CompraProveedorGraficoService.alcance(null,
                new org.springframework.jdbc.core.namedparam.MapSqlParameterSource(), null).monto().contains("salidaId"));
    }
}
