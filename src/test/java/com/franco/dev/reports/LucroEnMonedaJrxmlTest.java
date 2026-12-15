package com.franco.dev.reports;

import com.franco.dev.domain.operaciones.dto.LucroPorFuncionarioDto;
import com.franco.dev.domain.operaciones.dto.LucroPorProductosDto;
import net.sf.jasperreports.engine.JRParameter;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.data.JRBeanCollectionDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.util.ResourceUtils;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #745: los PDF de lucro dicen la moneda de salida y muestran los centavos en dólares. En Gs quedan
 * como siempre (sin moneda en el título, montos enteros). Las plantillas se compilan en runtime: este
 * test las compila, rellena y exporta.
 */
class LucroEnMonedaJrxmlTest {

    private static final Locale ES_PY = new Locale("es", "PY");

    private JasperPrint llenar(String plantilla, List<?> filas, String moneda, String patron) throws Exception {
        JasperReport jr = JasperCompileManager.compileReport(
                ResourceUtils.getFile("classpath:reports/" + plantilla).getAbsolutePath());
        // La plantilla usa Verdana y el runner del CI no la tiene: sin esto el fill tira JRFontNotFoundException.
        jr.setProperty("net.sf.jasperreports.awt.ignore.missing.font", "true");
        Map<String, Object> p = new HashMap<>();
        p.put("filtroFechaInicio", "01/12/2026");
        p.put("filtroFechaFin", "14/12/2026");
        p.put("filtroTexto", "Sucursales: Todas");
        p.put("filtroSucursales", "");
        p.put("cantProductos", 1L);
        p.put("cantFuncionarios", 1L);
        p.put("lucroTotalPorcentaje", 40.0);
        p.put("lucroTotalGs", 1234.56);
        p.put("costoTotal", 1851.84);
        p.put("ventaTotal", 3086.4);
        p.put("descuentoTotal", 0.25);
        p.put("aumentoTotal", 0.0);
        p.put("fechaReporte", "14/12/2026");
        p.put("usuario", "PRUEBA");
        p.put("moneda", moneda);
        p.put("patronMonto", patron);
        p.put(JRParameter.REPORT_LOCALE, ES_PY);
        JasperPrint print = JasperFillManager.fillReport(jr, p, new JRBeanCollectionDataSource(filas));
        assertTrue(JasperExportManager.exportReportToPdf(print).length > 0);
        return print;
    }

    private static LucroPorProductosDto producto() {
        LucroPorProductosDto d = new LucroPorProductosDto(1L, "PRODUCTO DE PRUEBA", 1851.84, 10.0, 3086.4, 1234.56,
                40.0, 308.64, 66.67, 0.25, 0.0);
        d.setCostoUnitario(185.184);
        return d;
    }

    private static LucroPorFuncionarioDto funcionario() {
        LucroPorFuncionarioDto d = new LucroPorFuncionarioDto();
        d.setUsuarioId(7L);
        d.setNombreFuncionario("ANA");
        d.setCostoTotal(1851.84);
        d.setCantidad(10.0);
        d.setTotalVenta(3086.4);
        d.setLucro(1234.56);
        d.setPercent(40.0);
        d.setVentaMedia(308.64);
        d.setMargen(66.67);
        d.setCostoUnitario(185.184);
        d.setTotalDescuento(0.25);
        d.setTotalAumento(0.0);
        return d;
    }

    @Test
    void lucroPorProductoEnDolares() throws Exception {
        String t = ReciboRrhhJrxmlTest.textosDelPrint(llenar("lucro-por-producto.jrxml",
                Collections.singletonList(producto()), "US$", "#,##0.00"));
        assertTrue(t.contains("Reporte de lucro por productos en US$"), t);
        assertTrue(t.contains("1.234,56"), "el lucro con centavos: " + t);
        assertTrue(t.contains("185,18"), "el costo unitario con centavos: " + t);
    }

    @Test
    void lucroPorProductoEnGuaraniesQuedaComoSiempre() throws Exception {
        String t = ReciboRrhhJrxmlTest.textosDelPrint(llenar("lucro-por-producto.jrxml",
                Collections.singletonList(producto()), null, null));
        assertTrue(t.contains("Reporte de lucro por productos |"), "sin moneda en el título: " + t);
        assertTrue(t.contains("1.235"), "el total de lucro entero, con el patrón de siempre: " + t);
    }

    @Test
    void lucroPorFuncionarioEnDolares() throws Exception {
        String t = ReciboRrhhJrxmlTest.textosDelPrint(llenar("lucro-por-funcionario.jrxml",
                Collections.singletonList(funcionario()), "US$", "#,##0.00"));
        assertTrue(t.contains("Reporte de lucro por funcionario en US$"), t);
        assertTrue(t.contains("1.234,56"), t);
    }

    @Test
    void lucroPorFuncionarioEnGuaraniesQuedaComoSiempre() throws Exception {
        String t = ReciboRrhhJrxmlTest.textosDelPrint(llenar("lucro-por-funcionario.jrxml",
                Collections.singletonList(funcionario()), null, null));
        assertTrue(t.contains("Reporte de lucro por funcionario |"), t);
        assertTrue(t.contains("1.235"), t);
    }
}
