package com.franco.dev.reports;

import com.franco.dev.domain.operaciones.dto.MovimientoReporteDetalladoDto;
import com.franco.dev.domain.operaciones.dto.ReporteVentaDetalladoDto;
import com.franco.dev.domain.operaciones.dto.ReporteVentaItemDto;
import com.franco.dev.domain.operaciones.dto.VentaItemReporteDetalladoDto;
import com.franco.dev.domain.operaciones.dto.VentaObservacionReporteDetalladoDto;
import com.franco.dev.service.impresion.DatosCajaReporte;
import net.sf.jasperreports.engine.JRPrintElement;
import net.sf.jasperreports.engine.JRPrintFrame;
import net.sf.jasperreports.engine.JRPrintPage;
import net.sf.jasperreports.engine.JRPrintText;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.data.JRBeanCollectionDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.util.ResourceUtils;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * reporte-ventas.jrxml y reporte-ventas-detallado.jrxml con moneda de salida (#745): en US$ el título,
 * las etiquetas y los montos convertidos cambian; sin moneda (Gs) salen como siempre.
 */
class ReporteVentasEnMonedaJrxmlTest {

    private static Locale anterior;

    @BeforeAll
    static void locale() {
        anterior = Locale.getDefault();
        Locale.setDefault(new Locale("es", "PY"));
    }

    @AfterAll
    static void restaurar() {
        Locale.setDefault(anterior);
    }

    private static Map<String, Object> parametros(boolean enDolares) throws Exception {
        Map<String, Object> p = new HashMap<>();
        p.put("fechaReporte", "14/12/2026 10:00");
        p.put("usuario", "CG");
        p.put("logo", ResourceUtils.getFile("classpath:no-image.png").getAbsolutePath());
        for (String k : new String[]{"filtroIdVenta", "filtroFechaInicio", "filtroFechaFin", "filtroSucursal",
                "filtroFormaPago", "filtroMoneda", "filtroEstado", "filtroCliente", "filtroModo",
                "filtroConObservacion", "filtroConDescuento", "filtroConAumento"}) {
            p.put(k, "Todos");
        }
        for (String k : new String[]{"totalGeneral", "totalDescuentos", "totalCanceladas", "totalEfectivo",
                "totalTarjeta", "totalConvenio", "totalTransferencia", "totalOtros"}) {
            p.put(k, 1234.5);
        }
        p.put("cantidadVentas", 1L);
        if (enDolares) { // como ImpresionService con MonedaDeSalida
            p.put("moneda", "US$");
            p.put("patronMonto", "#,##0.00");
        }
        return p;
    }

    private static JasperPrint llenar(String plantilla, Map<String, Object> p, List<?> filas) throws Exception {
        JasperReport jr = JasperCompileManager.compileReport(
                ResourceUtils.getFile("classpath:reports/" + plantilla).getAbsolutePath());
        jr.setProperty("net.sf.jasperreports.awt.ignore.missing.font", "true");
        JasperPrint print = JasperFillManager.fillReport(jr, p, new JRBeanCollectionDataSource(filas));
        assertTrue(JasperExportManager.exportReportToPdf(print).length > 0);
        return print;
    }

    private static JasperPrint general(boolean enDolares) throws Exception {
        Map<String, Object> p = parametros(enDolares);
        Method poner = Class.forName("com.franco.dev.service.impresion.ImpresionService")
                .getDeclaredMethod("ponerDatosCaja", Map.class, DatosCajaReporte.class);
        poner.setAccessible(true);
        poner.invoke(null, p, null);
        ReporteVentaItemDto d = new ReporteVentaItemDto();
        d.setVentaId(232762L);
        d.setSucursal("SUC. CENTRAL");
        d.setCliente("SIN NOMBRE");
        d.setFecha("03/11/2026 08:47");
        d.setFormaPago("EFECTIVO");
        d.setMoneda("GUARANI");
        d.setEstado("CONCLUIDA");
        d.setTotalGs(2.75);
        return llenar("reporte-ventas.jrxml", p, Collections.singletonList(d));
    }

    private static JasperPrint detallado(boolean enDolares) throws Exception {
        ReporteVentaDetalladoDto d = new ReporteVentaDetalladoDto();
        d.setVentaId(232762L);
        d.setSucursal("SUC. CENTRAL");
        d.setCliente("SIN NOMBRE");
        d.setFecha("03/11/2026 08:47");
        d.setFormaPago("EFECTIVO");
        d.setMoneda("GUARANI");
        d.setEstado("CONCLUIDA");
        d.setResponsable("CG");
        d.setTotalGs(2.75);
        d.setTotalRecibidoGs(16000.0);
        d.setTotalRecibidoRs(0.0);
        d.setTotalRecibidoDs(0.0);
        d.setTotalRecibido(2.75);
        d.setTotalDescuento(0.25);
        d.setTotalAumento(0.0);
        d.setTotalFinal(2.75);
        d.setCostoTotalVenta(2.01);
        d.setItemsDataSource(new JRBeanCollectionDataSource(Collections.singletonList(
                new VentaItemReporteDetalladoDto("PILSEN 1L", "UNIDAD", 1.0, 2.07, 1.53, 1.53, 2.07))));
        d.setMovimientosDataSource(new JRBeanCollectionDataSource(Collections.singletonList(
                new MovimientoReporteDetalladoDto("PAGO", "EFECTIVO", "GUARANI", 16000.0, 2.76))));
        d.setObservacionesDataSource(new JRBeanCollectionDataSource(Collections.singletonList(
                new VentaObservacionReporteDetalladoDto("", "Sin observaciones", "Sin motivos"))));
        return llenar("reporte-ventas-detallado.jrxml", parametros(enDolares), Collections.singletonList(d));
    }

    private static String textos(JasperPrint print) {
        StringBuilder sb = new StringBuilder();
        for (JRPrintPage page : print.getPages()) textos(page.getElements(), sb);
        return sb.toString();
    }

    private static void textos(List<JRPrintElement> elementos, StringBuilder sb) {
        for (JRPrintElement e : elementos) {
            if (e instanceof JRPrintText) sb.append(((JRPrintText) e).getFullText()).append('\n');
            if (e instanceof JRPrintFrame) textos(((JRPrintFrame) e).getElements(), sb);
        }
    }

    @Test
    void reporteDeVentasEnDolares() throws Exception {
        String t = textos(general(true));
        assertTrue(t.contains("Reporte de Ventas en US$\n"), t);
        assertTrue(t.contains("Efectivo (US$):") && t.contains("TOTAL (US$):") && t.contains("Total (US$)"), t);
        assertTrue(t.contains("1.234,50") && t.contains("2,75"), t);
        assertFalse(t.contains("(Gs.)"), t);
    }

    @Test
    void reporteDeVentasEnGuaraniesQuedaComoSiempre() throws Exception {
        String t = textos(general(false));
        assertTrue(t.contains("Reporte de Ventas\n"), t);
        assertTrue(t.contains("Efectivo (Gs.):") && t.contains("TOTAL (Gs.):") && t.contains("Total (Gs.)"), t);
        assertTrue(t.contains("1.235\n") || t.contains("1.234\n"), t); // #,### sin decimales
        assertFalse(t.contains("US$"), t);
    }

    @Test
    void detalladoEnDolares() throws Exception {
        String t = textos(detallado(true));
        assertTrue(t.contains("Reporte Detallado de Ventas en US$\n"), t);
        assertTrue(t.contains("Valor en US$") && t.contains("Costo total venta (US$):")
                && t.contains("Total final (US$):"), t);
        // montos de los ítems y movimientos (subdatasets) con 2 decimales; lo recibido en Gs, en Gs
        assertTrue(t.contains("2,07") && t.contains("1,53") && t.contains("2,76") && t.contains("2,01"), t);
        assertTrue(t.contains("Total recibido Gs:") && t.contains("16.000"), t);
    }

    @Test
    void detalladoEnGuaraniesQuedaComoSiempre() throws Exception {
        String t = textos(detallado(false));
        assertTrue(t.contains("Reporte Detallado de Ventas\n") && t.contains("Valor en Gs\n")
                && t.contains("Total final (Gs.):"), t);
        assertFalse(t.contains("US$") || t.contains("2,07"), t);
    }
}
