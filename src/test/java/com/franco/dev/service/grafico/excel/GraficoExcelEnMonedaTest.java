package com.franco.dev.service.grafico.excel;

import com.franco.dev.domain.financiero.GastoPorCategoria;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.grafico.IngresoGastoSerieGrafico;
import com.franco.dev.domain.grafico.VentasPorHoraSerieGrafico;
import com.franco.dev.domain.operaciones.VentaPorHora;
import com.franco.dev.domain.operaciones.VentaPorMes;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.graphql.grafico.input.GraficoExcelExportInput;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.graphql.financiero.dto.FormaPagoEstadistica;
import com.franco.dev.graphql.operaciones.dto.ProductoVendidoEstadistica;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaService;
import com.franco.dev.service.grafico.GraficoAggregationService;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/** El Excel de los graficos de ventas en US$ (#807): titulo, formato con decimales y montos. */
class GraficoExcelEnMonedaTest {

    private GraficoAggregationService aggregation;
    private MonedaDeSalidaService monedaDeSalidaService;
    private GraficoExcelExportService service;
    private MonedaDeSalida dolar;

    @BeforeEach
    void setUp() {
        aggregation = mock(GraficoAggregationService.class);
        monedaDeSalidaService = mock(MonedaDeSalidaService.class);
        service = new GraficoExcelExportService(aggregation, new GraficoDesgloseBarraExcelExporter(),
                new GraficoIngresoGastoExcelExporter(), new GraficoVentasHoraExcelExporter(), monedaDeSalidaService);
        Moneda m = new Moneda();
        m.setId(3L);
        m.setSimbolo("US$");
        m.setDecimales(2);
        dolar = new MonedaDeSalida(m, null, null);
        when(monedaDeSalidaService.resolver(3L)).thenReturn(Optional.of(dolar));
        when(monedaDeSalidaService.resolver(null)).thenReturn(Optional.empty());
    }

    private static GraficoExcelExportInput input(Long moneda) {
        PeriodoGraficoInput p = new PeriodoGraficoInput();
        p.setEtiqueta("Noviembre");
        p.setInicio("2026-11-01 00:00:00");
        p.setFin("2026-11-30 23:59:59");
        GraficoExcelExportInput i = new GraficoExcelExportInput();
        i.setPeriodos(Collections.singletonList(p));
        i.setMonedaSalidaId(moneda);
        return i;
    }

    private static List<VentaPorSucursal> sucursal(double total) {
        VentaPorSucursal v = new VentaPorSucursal();
        v.setSucId(1L);
        v.setNombre("CENTRAL");
        v.setTotal(total);
        v.setCantidadVentas(4.0);
        return Collections.singletonList(v);
    }

    private static XSSFCell celda(XSSFSheet s, int fila, int col) {
        return s.getRow(fila).getCell(col);
    }

    @Test
    void en_dolares_lleva_la_moneda_en_el_titulo_y_dos_decimales() throws Exception {
        when(aggregation.ventasPorSucursalMulti(any(), eq(dolar))).thenReturn(sucursal(841.92));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(
                service.exportar(GraficoExcelTipo.VENTA_SUCURSAL, input(3L))))) {
            XSSFSheet s = wb.getSheetAt(0);
            int datos = GraficoExcelWorkbookSupport.filaInicioTablas() + 1;
            assertEquals("Ventas por Sucursal en US$", celda(s, 0, 0).getStringCellValue());
            assertEquals(841.92, celda(s, datos, 1).getNumericCellValue(), 0.001);
            assertEquals("#,##0.00", celda(s, datos, 1).getCellStyle().getDataFormatString());
            assertEquals("#,##0.00", celda(s, datos + 1, 1).getCellStyle().getDataFormatString(), "fila Total");
            assertEquals("#,##0", celda(s, datos, 2).getCellStyle().getDataFormatString(), "la cantidad sigue entera");
            assertEquals("#,##0", celda(s, datos + 1, 2).getCellStyle().getDataFormatString());
        }
    }

    @Test
    void por_hora_en_dolares() throws Exception {
        VentaPorHora h = new VentaPorHora();
        h.setHora(0);
        h.setTotal(12.34);
        h.setCantidad(2L);
        VentasPorHoraSerieGrafico serie = new VentasPorHoraSerieGrafico();
        serie.setEtiqueta("Hoy");
        serie.setDatos(Collections.singletonList(h));
        when(aggregation.ventasPorHoraMulti(any(), any(), eq(dolar))).thenReturn(Collections.singletonList(serie));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(
                service.exportar(GraficoExcelTipo.VENTAS_HORA, input(3L))))) {
            XSSFSheet s = wb.getSheetAt(0);
            int datos = GraficoExcelWorkbookSupport.filaInicioTablas() + 1;
            assertEquals("Ventas por Hora en US$", celda(s, 0, 0).getStringCellValue());
            assertEquals(12.34, celda(s, datos, 1).getNumericCellValue(), 0.001);
            assertEquals("#,##0.00", celda(s, datos, 1).getCellStyle().getDataFormatString());
        }
    }

    @Test
    void en_guaranies_queda_como_siempre() throws Exception {
        when(aggregation.ventasPorSucursalMulti(any(), isNull())).thenReturn(sucursal(50000));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(
                service.exportar(GraficoExcelTipo.VENTA_SUCURSAL, input(null))))) {
            XSSFSheet s = wb.getSheetAt(0);
            assertEquals("Ventas por Sucursal", celda(s, 0, 0).getStringCellValue());
            assertEquals("#,##0", celda(s, GraficoExcelWorkbookSupport.filaInicioTablas() + 1, 1)
                    .getCellStyle().getDataFormatString());
        }
    }

    @Test
    void productos_formas_de_pago_y_delivery_en_dolares() throws Exception {
        ProductoVendidoEstadistica p = new ProductoVendidoEstadistica();
        p.setDescripcion("COCA");
        p.setCantidad(3.0);
        p.setTotalMonto(4.75);
        when(aggregation.productosMasVendidosMulti(any(), any(), any(), any(), any(), any(), any(), eq(dolar)))
                .thenReturn(Collections.singletonList(p));
        FormaPagoEstadistica f = new FormaPagoEstadistica();
        f.setDescripcion("EFECTIVO");
        f.setCantidadTransacciones(2L);
        f.setTotalMonto(new BigDecimal("4.75"));
        when(aggregation.formaPagoEstadisticasMulti(any(), any(), eq(dolar))).thenReturn(Collections.singletonList(f));
        when(aggregation.deliveryPorSucursalMulti(any(), eq(dolar))).thenReturn(sucursal(4.75));

        esperar(GraficoExcelTipo.PRODUCTOS_VENDIDOS, "Productos Vendidos en US$");
        esperar(GraficoExcelTipo.FORMA_PAGO, "Formas de Pago en US$");
        esperar(GraficoExcelTipo.DELIVERY_SUCURSAL, "Ventas con Delivery en US$");
    }

    private void esperar(GraficoExcelTipo tipo, String titulo) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(service.exportar(tipo, input(3L))))) {
            XSSFSheet s = wb.getSheetAt(0);
            XSSFCell monto = celda(s, GraficoExcelWorkbookSupport.filaInicioTablas() + 1, 1);
            assertEquals(titulo, celda(s, 0, 0).getStringCellValue());
            assertEquals(4.75, monto.getNumericCellValue(), 0.001);
            assertEquals("#,##0.00", monto.getCellStyle().getDataFormatString());
        }
    }

    @Test
    void gastos_por_categoria_en_dolares() throws Exception {
        GastoPorCategoria g = new GastoPorCategoria();
        g.setCategoria("FLETE");
        g.setCantidad(2L);
        g.setTotal(4.75);
        when(aggregation.gastosPorCategoriaMulti(any(), any(), eq(dolar))).thenReturn(Collections.singletonList(g));

        esperar(GraficoExcelTipo.GASTO_CATEGORIA, "Gastos por Categoría en US$");
    }

    @Test
    void ingresos_y_gastos_en_dolares() throws Exception {
        VentaPorMes v = new VentaPorMes();
        v.setMes(1);
        v.setTotal(4.75);
        v.setCantidad(3L);
        IngresoGastoSerieGrafico serie = new IngresoGastoSerieGrafico();
        serie.setIngresos(Collections.singletonList(v));
        when(aggregation.ingresosGastosPorMesMulti(any(), any(), eq(dolar))).thenReturn(Collections.singletonList(serie));
        GraficoExcelExportInput i = input(3L);
        i.setAnios(Collections.singletonList(2026));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(
                service.exportar(GraficoExcelTipo.INGRESO_GASTO, i)))) {
            XSSFSheet s = wb.getSheetAt(0);
            int datos = GraficoExcelWorkbookSupport.filaInicioTablas() + 1;
            assertEquals("Ingresos vs Gastos en US$", celda(s, 0, 0).getStringCellValue());
            assertEquals(4.75, celda(s, datos, 1).getNumericCellValue(), 0.001);
            assertEquals("#,##0.00", celda(s, datos, 1).getCellStyle().getDataFormatString());
            assertEquals("#,##0.00", celda(s, datos, 9).getCellStyle().getDataFormatString(), "gastos del detalle");
            assertEquals("#,##0", celda(s, datos, 8).getCellStyle().getDataFormatString(), "la cantidad sigue entera");
        }
    }
}
