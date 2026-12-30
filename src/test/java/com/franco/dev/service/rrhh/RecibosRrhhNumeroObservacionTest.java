package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.rrhh.*;
import com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo;
import com.franco.dev.repository.rrhh.*;
import com.franco.dev.service.empresarial.ConfiguracionGeneralService;
import com.franco.dev.service.general.CiudadService;
import com.franco.dev.utilitarios.NumeroALetrasService;
import com.franco.dev.utilitarios.print.ReciboTicketEscPosTest;
import com.itextpdf.text.pdf.PRStream;
import com.itextpdf.text.pdf.PdfName;
import com.itextpdf.text.pdf.PdfObject;
import com.itextpdf.text.pdf.PdfReader;
import com.itextpdf.text.pdf.parser.PdfTextExtractor;
import com.franco.dev.service.utils.ImageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Todos los recibos firmables de RRHH llevan el numero (id) del registro, y los que tienen
 * observacion la imprimen. Se mira el texto de lo que sale: el ticket ESC/POS decodificado
 * y el texto del PDF.
 */
class RecibosRrhhNumeroObservacionTest {

    private ValeRepository valeRepository;
    private PenalizacionRepository penalizacionRepository;
    private AguinaldoRepository aguinaldoRepository;
    private PrestamoRepository prestamoRepository;
    private BonoRepository bonoRepository;
    private LiquidacionFinalService liquidacionFinalService;
    private LiquidacionSueldoService liquidacionSueldoService;
    private ReporteRrhhService reportes;
    private ReciboLiquidacionService reciboLiquidacion;
    private ImageService imageService;

    @BeforeEach
    void setUp() {
        valeRepository = mock(ValeRepository.class);
        imageService = mock(ImageService.class);   // getMarcaAguaReporte() -> null: como un host sin logo.png
        penalizacionRepository = mock(PenalizacionRepository.class);
        aguinaldoRepository = mock(AguinaldoRepository.class);
        prestamoRepository = mock(PrestamoRepository.class);
        bonoRepository = mock(BonoRepository.class);
        liquidacionFinalService = mock(LiquidacionFinalService.class);
        liquidacionSueldoService = mock(LiquidacionSueldoService.class);
        ConfiguracionGeneralService configGeneral = mock(ConfiguracionGeneralService.class);
        when(configGeneral.findAll2()).thenReturn(Collections.emptyList());
        NumeroALetrasService letras = new NumeroALetrasService();
        ConfiguracionRrhhService configRrhh = mock(ConfiguracionRrhhService.class);
        when(configRrhh.getString(anyString(), any())).thenAnswer(i -> i.getArgument(1));

        reportes = new ReporteRrhhService(mock(LiquidacionSueldoRepository.class), configRrhh,
                liquidacionFinalService, valeRepository, prestamoRepository, aguinaldoRepository,
                penalizacionRepository, bonoRepository, letras, configGeneral, mock(CiudadService.class),
                mock(LiquidacionItemRepository.class), mock(LiquidacionFinalItemRepository.class),
                imageService, mock(ValeService.class));
        reciboLiquidacion = new ReciboLiquidacionService(liquidacionSueldoService, configGeneral, letras,
                valeRepository, bonoRepository, mock(VacacionVentaRepository.class),
                mock(PrestamoCuotaRepository.class), penalizacionRepository, configRrhh,
                mock(LiquidacionConceptoService.class), imageService, mock(ValeCuotaRepository.class));
    }

    @Test
    void valeConNumeroYObservacionEnTicketYEnPdf() throws Exception {
        Vale v = new Vale();
        v.setId(12L);
        v.setMonto(new BigDecimal("100000"));
        v.setFecha(LocalDate.of(2026, 9, 10));
        v.setEsAdelanto(true);
        MotivoVale m = new MotivoVale();
        m.setNombre("ANTICIPO SUELDO");
        v.setMotivo(m);
        v.setObservacion("PAGO DEL COLEGIO");
        when(valeRepository.findById(12L)).thenReturn(Optional.of(v));

        String ticket = String.join("\n", ReciboTicketEscPosTest.lineas(reportes.reciboValeBase64(12L, 80, true)));
        assertTrue(ticket.contains("RECIBO DE ADELANTO Nro. 12"), ticket);
        assertTrue(ticket.contains("ANTICIPO SUELDO (2026-09-10)"), ticket);
        assertTrue(ticket.contains("Obs.: PAGO DEL COLEGIO"), ticket);

        for (Integer ancho : new Integer[]{null, 58, 80}) {
            String pdf = textoPdf(reportes.reciboValeBase64(12L, ancho, false));
            assertTrue(pdf.contains("Nro. 12"), "PDF " + ancho + ": " + pdf);
            assertTrue(pdf.contains("PAGO DEL COLEGIO"), "PDF " + ancho + ": " + pdf);
        }
    }

    @Test
    void valeSinObservacionNoImprimeLaLinea() {
        Vale v = new Vale();
        v.setId(13L);
        v.setMonto(new BigDecimal("50000"));
        v.setObservacion("   ");
        when(valeRepository.findById(13L)).thenReturn(Optional.of(v));
        String ticket = String.join("\n", ReciboTicketEscPosTest.lineas(reportes.reciboValeBase64(13L, 58, true)));
        assertTrue(ticket.contains("RECIBO DE VALE Nro. 13"), ticket);
        assertFalse(ticket.contains("Obs."), ticket);
    }

    @Test
    void losDemasRecibosLlevanNumero() {
        Penalizacion p = new Penalizacion();
        p.setId(5L);
        p.setMonto(new BigDecimal("20000"));
        when(penalizacionRepository.findById(5L)).thenReturn(Optional.of(p));
        assertTicketContiene(reportes.reciboPenalizacionBase64(5L, 80, true), "RECIBO DE PENALIZACION Nro. 5");

        Aguinaldo a = new Aguinaldo();
        a.setId(3L);
        a.setMontoCalculado(new BigDecimal("3100000"));
        when(aguinaldoRepository.findById(3L)).thenReturn(Optional.of(a));
        assertTicketContiene(reportes.reciboAguinaldoBase64(3L, 80, true), "RECIBO DE AGUINALDO Nro. 3");

        Bono b = new Bono();
        b.setId(4L);
        b.setMonto(new BigDecimal("80000"));
        when(bonoRepository.findById(4L)).thenReturn(Optional.of(b));
        assertTicketContiene(reportes.reciboBonoBase64(4L, 80, true), "RECIBO DE BONO Nro. 4");
    }

    @Test
    void prestamoConNumeroYObservacion() {
        Prestamo p = new Prestamo();
        p.setId(9L);
        p.setMontoTotal(new BigDecimal("600000"));
        p.setObservacion("DESCONTAR DESDE OCTUBRE");
        when(prestamoRepository.findById(9L)).thenReturn(Optional.of(p));
        assertTicketContiene(reportes.reciboPrestamoBase64(9L, 80, true),
                "RECIBO DE PRESTAMO Nro. 9", "Obs.: DESCONTAR DESDE OCTUBRE");
    }

    @Test
    void finiquitoConNumeroYObservacionEnTicketYEnA4() throws Exception {
        LiquidacionFinal lf = new LiquidacionFinal();
        lf.setId(7L);
        lf.setTotalLiquidado(new BigDecimal("2500000"));
        lf.setObservacion("RENUNCIA VOLUNTARIA");
        when(liquidacionFinalService.findById(7L)).thenReturn(Optional.of(lf));
        LiquidacionFinalItem it = new LiquidacionFinalItem();
        it.setDescripcion("SALARIO DEL MES");
        it.setMonto(new BigDecimal("2500000"));
        it.setTipo(LiquidacionItemTipo.HABER);
        when(liquidacionFinalService.findItems(7L)).thenReturn(Collections.singletonList(it));

        assertTicketContiene(reportes.finiquitoBase64(7L, 80, true),
                "LIQUIDACION FINAL Nro. 7", "Obs.: RENUNCIA VOLUNTARIA");
        String a4 = textoPdf(reportes.finiquitoBase64(7L, null, false));
        assertTrue(a4.contains("Nro. 7") && a4.contains("RENUNCIA VOLUNTARIA"), a4);
    }

    @Test
    void liquidacionDeSueldoConNumeroYObservacionEnLosTresFormatos() throws Exception {
        LiquidacionSueldo liq = new LiquidacionSueldo();
        liq.setId(486L);
        liq.setPeriodo("2026-09");
        liq.setTotalHaberes(new BigDecimal("3100000"));
        liq.setTotalNeto(new BigDecimal("3100000"));
        liq.setObservacion("PAGO POR TRANSFERENCIA");
        when(liquidacionSueldoService.findById(486L)).thenReturn(Optional.of(liq));
        LiquidacionItem it = new LiquidacionItem();
        it.setCodigo("SALARIO_BASE");
        it.setDescripcion("SALARIO BASE");
        it.setMonto(new BigDecimal("3100000"));
        it.setTipo(LiquidacionItemTipo.HABER);
        when(liquidacionSueldoService.findItems(486L)).thenReturn(Collections.singletonList(it));

        assertTicketContiene(reciboLiquidacion.generarBase64(486L, 80, true),
                "RECIBO DE SUELDO 2026-09 Nro. 486", "Obs.: PAGO POR TRANSFERENCIA");
        String ticketPdf = textoPdf(reciboLiquidacion.generarBase64(486L, 80, false));
        assertTrue(ticketPdf.contains("Nro. 486") && ticketPdf.contains("PAGO POR TRANSFERENCIA"), ticketPdf);
        String a4 = textoPdf(reciboLiquidacion.generarBase64(486L, null, false));
        assertTrue(a4.contains("Nro. 486") && a4.contains("PAGO POR TRANSFERENCIA"), a4);
    }

    /** El A4 de sueldo tiene alto fijo: la observacion larga se recorta ahi; el ticket la imprime entera. */
    @Test
    void liquidacionConObservacionLargaSeRecortaSoloEnA4() throws Exception {
        StringBuilder larga = new StringBuilder();
        for (int i = 0; larga.length() < 600; i++) larga.append("TRAMO").append(i).append(' ');
        String obs = larga.toString().trim();
        LiquidacionSueldo liq = new LiquidacionSueldo();
        liq.setId(487L);
        liq.setPeriodo("2026-09");
        liq.setObservacion(obs);
        when(liquidacionSueldoService.findById(487L)).thenReturn(Optional.of(liq));
        when(liquidacionSueldoService.findItems(487L)).thenReturn(Collections.emptyList());

        String a4 = textoPdf(reciboLiquidacion.generarBase64(487L, null, false));
        String ultimo = obs.substring(obs.lastIndexOf(' ') + 1);
        assertTrue(a4.contains("..."), "el A4 tiene que marcar el recorte: " + a4);
        assertFalse(a4.contains(ultimo), "el A4 no deberia llegar al final [" + ultimo + "]: " + a4);

        String ticket = String.join(" ", ReciboTicketEscPosTest.lineas(reciboLiquidacion.generarBase64(487L, 80, true)));
        assertTrue(ticket.contains(ultimo), "el ticket imprime la observacion entera: " + ticket);
    }

    /**
     * Los cuatro documentos A4 llevan la marca de agua que da ImageService (el sueldo, una por via);
     * los tickets no. Los tests de plantilla
     * no ven un service que se olvida el put: esto se mira en el PDF que devuelve cada camino.
     */
    @Test
    void losA4LlevanMarcaDeAguaYLosTicketsNo() throws Exception {
        when(imageService.getMarcaAguaReporte()).thenReturn(new BufferedImage(400, 242, BufferedImage.TYPE_INT_RGB));

        Vale v = new Vale();
        v.setId(12L);
        v.setMonto(new BigDecimal("100000"));
        when(valeRepository.findById(12L)).thenReturn(Optional.of(v));
        assertEquals(1, imagenesPdf(reportes.reciboValeBase64(12L, null, false)), "vale A4");
        assertEquals(0, imagenesPdf(reportes.reciboValeBase64(12L, 80, false)), "vale ticket 80");

        LiquidacionFinal lf = new LiquidacionFinal();
        lf.setId(7L);
        lf.setTotalLiquidado(new BigDecimal("2500000"));
        when(liquidacionFinalService.findById(7L)).thenReturn(Optional.of(lf));
        when(liquidacionFinalService.findItems(7L)).thenReturn(Collections.emptyList());
        assertEquals(1, imagenesPdf(reportes.finiquitoBase64(7L, null, false)), "finiquito A4");

        Penalizacion adv = new Penalizacion();
        adv.setId(8L);
        adv.setTipo(com.franco.dev.domain.rrhh.enums.PenalizacionTipo.ADVERTENCIA);
        when(penalizacionRepository.findById(8L)).thenReturn(Optional.of(adv));
        assertEquals(1, imagenesPdf(reportes.actaAdvertenciaBase64(8L)), "acta");

        LiquidacionSueldo liq = new LiquidacionSueldo();
        liq.setId(486L);
        liq.setPeriodo("2026-09");
        when(liquidacionSueldoService.findById(486L)).thenReturn(Optional.of(liq));
        when(liquidacionSueldoService.findItems(486L)).thenReturn(Collections.emptyList());
        assertEquals(2, imagenesPdf(reciboLiquidacion.generarBase64(486L, null, false)),
                "sueldo A4: una marca por via");
        assertEquals(0, imagenesPdf(reciboLiquidacion.generarBase64(486L, 80, false)), "sueldo ticket 80");
    }

    @Test
    void sinLogoEnElHostLosA4SalenIgual() throws Exception {
        // setUp deja getMarcaAguaReporte() en null: un host sin logo.png.
        Vale v = new Vale();
        v.setId(12L);
        v.setMonto(new BigDecimal("100000"));
        when(valeRepository.findById(12L)).thenReturn(Optional.of(v));
        assertEquals(0, imagenesPdf(reportes.reciboValeBase64(12L, null, false)));
    }

    /** Vale y prestamo en otra moneda (#836): simbolo, decimales y letras de esa moneda, en los cuatro formatos. */
    @Test
    void valeYPrestamoSalenEnSuMoneda() throws Exception {
        Moneda dolar = moneda("DOLAR", "US$", "USD", 2);
        assertImporte(vale("100.50", dolar), "US$ 100,50", "CIEN DOLARES CON 50/100");
        assertTicket(vale("1.00", dolar), "US$ 1,00", "UN DOLAR CON 00/100");
        assertTicket(vale("0.75", dolar), "US$ 0,75", "CERO DOLARES CON 75/100");
        assertTicket(vale("1250.05", moneda("REAL", "R$", "BRL", 2)), "R$ 1.250,05", "REALES CON 05/100");
        // Sin simbolo va la denominacion. Siete cifras: el ancho de 58mm no recorta ni el total ni las letras.
        assertImporte(vale("1234567.89", moneda("PESO ARG", null, null, 2)), "PESO ARG 1.234.567,89", "PESOS ARG CON 89/100");
        assertTicket(vale("20.00", moneda("EURO", null, "EUR", null)), "EURO 20,00", "VEINTE EUROS CON 00/100");
        assertTicket(vale("1000000.00", moneda("PESO ARG", null, null, 2)), "PESO ARG 1.000.000,00",
                "UN MILLON DE PESOS ARG CON 00/100");
        // Numero y letras se redondean una sola vez.
        assertTicket(vale("100.50", moneda("YEN", "JPY", "JPY", 0)), "JPY 101", "CIENTO UN YENES");

        Prestamo p = new Prestamo();
        p.setId(9L);
        p.setMontoTotal(new BigDecimal("600.25"));
        p.setMoneda(dolar);
        when(prestamoRepository.findById(9L)).thenReturn(Optional.of(p));
        assertImporte((ancho, escpos) -> reportes.reciboPrestamoBase64(9L, ancho, escpos),
                "US$ 600,25", "SEISCIENTOS DOLARES CON 25/100");

        // El aguinaldo no lleva moneda: se paga en la del funcionario.
        com.franco.dev.domain.personas.Funcionario f = new com.franco.dev.domain.personas.Funcionario();
        f.setMoneda(dolar);
        Aguinaldo a = new Aguinaldo();
        a.setId(3L);
        a.setMontoCalculado(new BigDecimal("300.10"));
        a.setFuncionario(f);
        when(aguinaldoRepository.findById(3L)).thenReturn(Optional.of(a));
        assertTicket((ancho, escpos) -> reportes.reciboAguinaldoBase64(3L, ancho, escpos),
                "US$ 300,10", "TRESCIENTOS DOLARES CON 10/100");
    }

    /** En guaranies o sin moneda el recibo es el de siempre. */
    @Test
    void valeEnGuaraniesOSinMonedaNoCambia() throws Exception {
        String miles = new java.text.DecimalFormat("#,##0").format(100000);
        for (Moneda m : new Moneda[]{null, moneda("GUARANI", "Gs.", "PYG", 0)}) {
            Recibo r = vale("100000.00", m);
            for (Integer ancho : new Integer[]{null, 58, 80}) {
                String pdf = textoPdf(r.base64(ancho, false));
                assertTrue(pdf.contains("Gs. " + miles) && pdf.contains("CIEN MIL GUARANIES (Gs. " + miles + ")"), pdf);
            }
            String ticket = String.join(" ", ReciboTicketEscPosTest.lineas(r.base64(80, true)));
            assertTrue(ticket.contains("Gs " + miles) && ticket.contains("CIEN MIL GUARANIES."), ticket);
        }
        // Medio guarani: el numero sube como las letras y como lo que se paga.
        String medio = String.join(" ", ReciboTicketEscPosTest.lineas(vale("100000.50", null).base64(80, true)));
        assertTrue(medio.contains("Gs " + new java.text.DecimalFormat("#,##0").format(100001))
                && medio.contains("CIEN MIL UN"), medio);
    }

    // ===== helpers =====

    private interface Recibo { String base64(Integer anchoMm, boolean escpos); }

    private Recibo vale(String monto, Moneda moneda) {
        Vale v = new Vale();
        v.setId(12L);
        v.setMonto(new BigDecimal(monto));
        v.setMoneda(moneda);
        when(valeRepository.findById(12L)).thenReturn(Optional.of(v));
        return (ancho, escpos) -> reportes.reciboValeBase64(12L, ancho, escpos);
    }

    private static Moneda moneda(String denominacion, String simbolo, String iso, Integer decimales) {
        Moneda m = new Moneda();
        m.setDenominacion(denominacion);
        m.setSimbolo(simbolo);
        m.setCodigoIso(iso);
        m.setDecimales(decimales);
        return m;
    }

    /** El total y las letras, en los tres PDF y en los dos tickets, sin rastro de guaranies. */
    private static void assertImporte(Recibo r, String total, String letras) throws Exception {
        for (Integer ancho : new Integer[]{null, 58, 80}) {
            String pdf = textoPdf(r.base64(ancho, false));
            assertTrue(pdf.contains("TOTAL " + total), "PDF " + ancho + " sin [" + total + "]: " + pdf);
            assertTrue(pdf.contains(letras + " (" + total + ")"), "PDF " + ancho + " sin [" + letras + "]: " + pdf);
            assertFalse(pdf.contains("Gs") || pdf.contains("GUARANI"), "PDF " + ancho + ": " + pdf);
        }
        assertTicket(r, total, letras);
    }

    /** Lo mismo en ESC/POS; no compila plantillas, asi que los casos de letras se prueban aca. */
    private static void assertTicket(Recibo r, String total, String letras) {
        for (int ancho : new int[]{58, 80}) {
            List<String> lineas = ReciboTicketEscPosTest.lineas(r.base64(ancho, true));
            String ticket = String.join(" ", lineas);
            assertTrue(ticket.contains(total) && ticket.contains(letras + "."), ancho + "mm: " + lineas);
            assertFalse(ticket.contains("Gs") || ticket.contains("GUARANI"), ancho + "mm: " + lineas);
            String numero = total.substring(total.lastIndexOf(' '));
            assertTrue(lineas.stream().anyMatch(l -> !l.startsWith("TOTAL") && l.endsWith(numero)),
                    ancho + "mm: la fila no lleva el monto [" + numero + "]: " + lineas);
            for (String l : lineas) assertTrue(l.length() <= (ancho == 80 ? 48 : 32), ancho + "mm se pasa: [" + l + "]");
        }
    }

    private static void assertTicketContiene(String base64, String... esperados) {
        List<String> lineas = ReciboTicketEscPosTest.lineas(base64);
        String texto = String.join("\n", lineas);
        for (String e : esperados) assertTrue(texto.contains(e), "falta [" + e + "] en el ticket:\n" + texto);
    }

    /** Cantidad de imagenes embebidas en el PDF. */
    private static int imagenesPdf(String base64) throws Exception {
        PdfReader r = new PdfReader(Base64.getDecoder().decode(base64));
        int n = 0;
        for (int i = 0; i < r.getXrefSize(); i++) {
            PdfObject o = r.getPdfObject(i);
            if (o != null && o.isStream() && PdfName.IMAGE.equals(((PRStream) o).getAsName(PdfName.SUBTYPE))) n++;
        }
        r.close();
        return n;
    }

    /** Texto de todas las paginas del PDF, con los saltos de linea como espacios. */
    private static String textoPdf(String base64) throws Exception {
        PdfReader r = new PdfReader(Base64.getDecoder().decode(base64));
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= r.getNumberOfPages(); i++) sb.append(PdfTextExtractor.getTextFromPage(r, i)).append(' ');
        r.close();
        return sb.toString().replaceAll("\\s+", " ");
    }
}
