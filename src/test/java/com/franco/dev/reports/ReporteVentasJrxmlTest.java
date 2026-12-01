package com.franco.dev.reports;

import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.impresion.DatosCajaReporte;
import com.franco.dev.domain.operaciones.dto.ReporteVentaItemDto;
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

import java.io.File;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * reporte-ventas.jrxml con y sin el bloque «Caja». Se miran los textos llenados y no el peso del PDF: un campo con
 * alto insuficiente sale vacío sin error. La plantilla es la misma de la lista general de ventas: sin caja no
 * puede cambiar nada.
 */
class ReporteVentasJrxmlTest {

    private static Locale anterior;

    @BeforeAll
    static void locale() {
        anterior = Locale.getDefault();
        Locale.setDefault(new Locale("es", "PY")); // la JVM de los servidores; los montos usan su locale
    }

    @AfterAll
    static void restaurar() {
        Locale.setDefault(anterior);
    }

    private static JasperPrint llenar(DatosCajaReporte caja, int filas) throws Exception {
        File f = ResourceUtils.getFile("classpath:reports/reporte-ventas.jrxml");
        JasperReport jr = JasperCompileManager.compileReport(f.getAbsolutePath());
        // El runner de CI no tiene Verdana (los servidores sí); el test lee textos y posiciones, no mide la fuente
        jr.setProperty("net.sf.jasperreports.awt.ignore.missing.font", "true");
        Map<String, Object> p = new HashMap<>();
        p.put("fechaReporte", "01/12/2026 10:00");
        p.put("usuario", "MR");
        p.put("logo", ResourceUtils.getFile("classpath:no-image.png").getAbsolutePath());
        for (String k : new String[]{"filtroIdVenta", "filtroFechaInicio", "filtroFechaFin", "filtroSucursal",
                "filtroFormaPago", "filtroMoneda", "filtroEstado", "filtroCliente", "filtroModo",
                "filtroConObservacion", "filtroConDescuento", "filtroConAumento"}) {
            p.put(k, "Todos");
        }
        for (String k : new String[]{"totalGeneral", "totalDescuentos", "totalCanceladas", "totalEfectivo",
                "totalTarjeta", "totalConvenio", "totalTransferencia", "totalOtros"}) {
            p.put(k, 1000.0);
        }
        p.put("cantidadVentas", (long) filas);
        // Mismo armado de parámetros que ImpresionService.imprimirReporteGenericVentas
        Method poner = Class.forName("com.franco.dev.service.impresion.ImpresionService")
                .getDeclaredMethod("ponerDatosCaja", Map.class, DatosCajaReporte.class);
        poner.setAccessible(true);
        poner.invoke(null, p, caja);
        List<ReporteVentaItemDto> items = new ArrayList<>();
        for (long i = 0; i < filas; i++) {
            ReporteVentaItemDto d = new ReporteVentaItemDto();
            d.setVentaId(129168 + i);
            d.setSucursal("NUEVA ESPERANZA RUTA 7");
            d.setCliente("SIN NOMBRE");
            d.setFecha("04/04/2026 08:47");
            d.setFormaPago("EFECTIVO");
            d.setMoneda("GUARANI");
            d.setEstado("CONCLUIDA");
            d.setTotalGs(64000.0);
            items.add(d);
        }
        return JasperFillManager.fillReport(jr, p, new JRBeanCollectionDataSource(items));
    }

    static PdvCaja caja(LocalDateTime cierre, String cajero) {
        PdvCaja c = new PdvCaja();
        c.setId(1461L);
        c.setSucursalId(23L);
        c.setFechaApertura(LocalDateTime.of(2026, 4, 4, 8, 20));
        c.setFechaCierre(cierre);
        if (cajero != null) {
            Persona p = new Persona();
            p.setNombre(cajero);
            Usuario u = new Usuario();
            u.setPersona(p);
            c.setUsuario(u);
        }
        return c;
    }

    private static String textos(JasperPrint print) {
        StringBuilder sb = new StringBuilder();
        for (JRPrintPage page : print.getPages()) textos(page.getElements(), sb);
        return sb.toString();
    }

    /** El bloque «Caja» es un frame: sus textos vienen anidados. */
    private static void textos(List<JRPrintElement> elementos, StringBuilder sb) {
        for (JRPrintElement e : elementos) {
            if (e instanceof JRPrintText) sb.append(((JRPrintText) e).getFullText()).append('\n');
            if (e instanceof JRPrintFrame) textos(((JRPrintFrame) e).getElements(), sb);
        }
    }

    /** Y de la cabecera de la tabla en la página 1: dice cuánto alto ocupa el encabezado. */
    private static int yCabeceraTabla(JasperPrint print) {
        for (JRPrintElement e : print.getPages().get(0).getElements())
            if (e instanceof JRPrintText && "Total (Gs.)".equals(((JRPrintText) e).getFullText())) return e.getY();
        throw new AssertionError("no está la cabecera de la tabla");
    }

    /** Medido con la plantilla anterior al bloque «Caja»: la lista general no puede cambiar de lugar. */
    private static final int Y_CABECERA_SIN_CAJA = 170; // medido con la plantilla vieja (develop 4d2de7db)

    @Test
    void sinCajaElReporteQuedaComoAntes() throws Exception {
        JasperPrint print = llenar(null, 3);
        assertTrue(JasperExportManager.exportReportToPdf(print).length > 0);
        String t = textos(print);
        assertFalse(t.contains("Cajero:"), "sin caja no hay bloque");
        assertTrue(t.contains("Filtros aplicados") && t.contains("Resumen General") && t.contains("129170"));
        assertEquals(Y_CABECERA_SIN_CAJA, yCabeceraTabla(print));
    }

    @Test
    void conCajaImprimeElBloqueDebajoDelEncabezado() throws Exception {
        DatosCajaReporte d = DatosCajaReporte.de(caja(LocalDateTime.of(2026, 4, 4, 16, 55), "DIEGO RAFAEL CACERES"),
                new Double[]{2021000.0, 10.5, 0.0}, new Double[]{1197000.0, 0.0, 20.0}, 5226500.0);
        JasperPrint print = llenar(d, 3);
        String t = textos(print);
        for (String esperado : new String[]{"1461", "DIEGO RAFAEL CACERES", "04/04/2026 08:20", "04/04/2026 16:55",
                "Gs. 2.021.000  ·  Rs. 10,50  ·  Ds. 0,00", "Gs. 1.197.000  ·  Rs. 0,00  ·  Ds. 20,00",
                "5.226.500", "Total ventas de la caja (Gs.):", "Filtros aplicados", "129170"}) {
            assertTrue(t.contains(esperado), "falta en el PDF: " + esperado);
        }
        assertTrue(yCabeceraTabla(print) > Y_CABECERA_SIN_CAJA, "el bloque corre la tabla hacia abajo");
    }

    @Test
    void cajaAbiertaYSinDatosNoRompe() throws Exception {
        DatosCajaReporte d = DatosCajaReporte.de(caja(null, null), null, new Double[]{1.0, 1.0, 1.0}, null);
        String t = textos(llenar(d, 0));
        assertTrue(t.contains("Abierta"));
        assertTrue(t.contains("Total ventas de la caja (Gs.):"));
        assertFalse(t.contains("Gs. 1  ·"), "una caja abierta no muestra el conteo de cierre que haya quedado");
    }

    /** Jasper mide con la fuente del sistema y el PDF dibuja en otra: se lee el PDF exportado. */
    @Test
    void enElPdfNoSePierdeUnNombreLargoDeCajero() throws Exception {
        String largo = "MARIA DE LOS ANGELES FERNANDEZ GONZALEZ DE ESPINOLA";
        DatosCajaReporte d = DatosCajaReporte.de(caja(LocalDateTime.of(2026, 4, 5, 0, 50), largo),
                new Double[]{1462000.0, 0.0, 0.0}, new Double[]{1533000.0, 0.0, 0.0}, 6509008.0);
        byte[] pdf = JasperExportManager.exportReportToPdf(llenar(d, 1));
        String texto = com.itextpdf.text.pdf.parser.PdfTextExtractor.getTextFromPage(
                new com.itextpdf.text.pdf.PdfReader(pdf), 1);
        for (String esperado : new String[]{"ESPINOLA", "6.509.008", "Ds. 0,00", "05/04/2026 00:50"}) {
            assertTrue(texto.contains(esperado), "el PDF perdió: " + esperado);
        }
    }
}
