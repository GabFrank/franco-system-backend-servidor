package com.franco.dev.reports;

import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.data.JRBeanCollectionDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.util.ResourceUtils;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Valida que recibo-rrhh.jrxml (recibo firmable genérico de vale/penalización/
 * aguinaldo/préstamo/bono) compila, rellena y exporta a PDF con datos dummy.
 */
public class ReciboRrhhJrxmlTest {

    public static class Row {
        private final String concepto;
        private final String monto;
        public Row(String concepto, String monto) { this.concepto = concepto; this.monto = monto; }
        public String getConcepto() { return concepto; }
        public String getMonto() { return monto; }
    }

    @Test
    void compilaRellenaYExporta() throws Exception {
        // Valida las 3 plantillas de recibo firmable: A4 + ticket 58/80mm (mismos params/fields).
        for (String tpl : new String[]{"reports/recibo-rrhh.jrxml",
                "reports/recibo-ticket-58.jrxml", "reports/recibo-ticket-80.jrxml"}) {
            File f = ResourceUtils.getFile("classpath:" + tpl);
            JasperReport jr = JasperCompileManager.compileReport(f.getAbsolutePath());

            Map<String, Object> p = new HashMap<>();
            for (String k : new String[]{"empresa", "titulo", "funcionario", "documento",
                    "fecha", "clausula", "total", "totalEnLetras"}) {
                p.put(k, "DATO DUMMY DE PRUEBA UN POCO LARGO PARA VER WRAP");
            }
            List<Row> rows = Arrays.asList(
                    new Row("ADELANTO DE SALARIO (2026-07-28)", "400.000"),
                    new Row("DESCUENTO IPS", "(389.437)"));
            JasperPrint print = JasperFillManager.fillReport(jr, p, new JRBeanCollectionDataSource(rows));
            byte[] pdf = JasperExportManager.exportReportToPdf(print);
            org.junit.jupiter.api.Assertions.assertTrue(pdf != null && pdf.length > 0, "Fallo plantilla " + tpl);

            // Un staticText cuyo alto no alcanza para su fuente se rellena VACIO, sin error:
            // el recibo sale sin encabezado de columnas y solo se nota mirando el PDF.
            // Ver que el texto sobrevivio al fill, no solo que el PDF pesa algo.
            String textos = textosDelPrint(print);
            for (String esperado : new String[]{"Concepto", "Monto"}) {
                org.junit.jupiter.api.Assertions.assertTrue(textos.contains(esperado),
                        "La plantilla " + tpl + " no imprime el encabezado '" + esperado
                                + "'. Suele ser el alto del staticText, que no entra para su fuente"
                                + " y Jasper lo recorta a vacio. Textos: " + textos);
            }
        }
    }

    /**
     * El valor de la fila y la observacion tienen que llegar enteros al fill. Un concepto
     * largo cortado no da error ni deja el campo vacio: getFullText() devuelve el texto ya
     * recortado. Por eso el concepto termina en la fecha y se busca la fecha.
     */
    @Test
    void conceptoLargoYObservacionSalenCompletos() throws Exception {
        String concepto = "ANTICIPO SUELDO - pago de la cuota del colegio de los chicos y remedios de la abuela,"
                + " mas el pasaje del mes que viene (2026-09-19)";
        for (String tpl : new String[]{"reports/recibo-rrhh.jrxml",
                "reports/recibo-ticket-58.jrxml", "reports/recibo-ticket-80.jrxml"}) {
            String conObs = textosDelPrint(llenar(tpl, concepto, "ENTREGADO EN MANO AL ENCARGADO"));
            assertContiene(conObs, concepto, tpl);
            assertContiene(conObs, "1.234.567", tpl);
            assertContiene(conObs, "Obs.: ENTREGADO EN MANO AL ENCARGADO", tpl);

            String sinObs = textosDelPrint(llenar(tpl, concepto, null));
            org.junit.jupiter.api.Assertions.assertFalse(sinObs.contains("Obs."),
                    tpl + " imprime la linea de observacion vacia: " + sinObs);
        }
    }

    /**
     * El titulo del A4 tiene ancho fijo y no estira: Jasper recorta sin error. El mas largo
     * que se emite hoy es el de la constancia de descuento de un item de liquidacion, con
     * un numero de 6 digitos de margen.
     */
    @Test
    void tituloMasLargoSaleCompleto() throws Exception {
        String titulo = "CONSTANCIA DE DESCUENTO Nro. 123456";
        for (String tpl : new String[]{"reports/recibo-rrhh.jrxml",
                "reports/recibo-ticket-58.jrxml", "reports/recibo-ticket-80.jrxml"}) {
            JasperReport jr = JasperCompileManager.compileReport(ResourceUtils.getFile("classpath:" + tpl).getAbsolutePath());
            Map<String, Object> p = new HashMap<>();
            p.put("titulo", titulo);
            JasperPrint print = JasperFillManager.fillReport(jr, p,
                    new JRBeanCollectionDataSource(Arrays.asList(new Row("DESCUENTO IPS", "250.000"))));
            assertContiene(textosDelPrint(print), titulo, tpl);
        }
    }

    /**
     * El fill mide con la fuente de la JVM y el PDF dibuja con Helvetica: un concepto que el fill mide
     * en una linea («COMPRAS EN LA BODEGA», #764) sale en dos en el PDF de 58mm, y la segunda quedaba
     * fuera de un campo de una linea. El concepto de los tickets reserva dos lineas.
     */
    @Test
    void conceptoDeLosTicketsReservaDosLineas() throws Exception {
        Map<String, Integer> minimo = new HashMap<>();
        minimo.put("reports/recibo-ticket-58.jrxml", 22);
        minimo.put("reports/recibo-ticket-80.jrxml", 24);
        for (Map.Entry<String, Integer> e : minimo.entrySet()) {
            JasperPrint print = llenar(e.getKey(), "COMPRAS EN LA BODEGA", null);
            int alto = -1;
            for (Object o : print.getPages().get(0).getElements()) {
                if (o instanceof net.sf.jasperreports.engine.JRPrintText
                        && "COMPRAS EN LA BODEGA".equals(((net.sf.jasperreports.engine.JRPrintText) o).getFullText())) {
                    alto = ((net.sf.jasperreports.engine.JRPrintText) o).getHeight();
                }
            }
            org.junit.jupiter.api.Assertions.assertTrue(alto >= e.getValue(),
                    e.getKey() + ": el concepto mide " + alto + ", tiene que reservar dos lineas (" + e.getValue() + ")");
        }
    }

    private JasperPrint llenar(String tpl, String concepto, String observacion) throws Exception {
        JasperReport jr = JasperCompileManager.compileReport(ResourceUtils.getFile("classpath:" + tpl).getAbsolutePath());
        Map<String, Object> p = new HashMap<>();
        p.put("empresa", "FRANCO SA");
        p.put("titulo", "RECIBO DE VALE Nro. 12");
        p.put("funcionario", "JUAN PEREZ");
        p.put("documento", "1234567");
        p.put("fecha", "2026-09-19");
        p.put("clausula", "Recibi conforme, en concepto de vale,");
        p.put("total", "1.234.567");
        p.put("totalEnLetras", "UN MILLON");
        p.put("observacion", observacion);
        return JasperFillManager.fillReport(jr, p,
                new JRBeanCollectionDataSource(Arrays.asList(new Row(concepto, "1.234.567"))));
    }

    private void assertContiene(String textos, String esperado, String tpl) {
        org.junit.jupiter.api.Assertions.assertTrue(textos.contains(esperado),
                tpl + " no imprime completo [" + esperado + "]. Textos: " + textos);
    }

    /** Concatena el texto de todos los elementos del print, para aseverar sobre el resultado del fill. */
    static String textosDelPrint(JasperPrint print) {
        StringBuilder sb = new StringBuilder();
        for (net.sf.jasperreports.engine.JRPrintPage page : print.getPages()) {
            for (Object o : page.getElements()) {
                if (o instanceof net.sf.jasperreports.engine.JRPrintText) {
                    sb.append(((net.sf.jasperreports.engine.JRPrintText) o).getFullText()).append(" | ");
                }
            }
        }
        return sb.toString();
    }
}
