package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.FacturaLegal;
import com.franco.dev.domain.financiero.FacturaLegalItem;
import com.franco.dev.domain.financiero.FormaPago;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.Timbrado;
import com.franco.dev.domain.financiero.TimbradoDetalle;
import com.franco.dev.domain.operaciones.Cobro;
import com.franco.dev.domain.operaciones.CobroDetalle;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.CambioService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.operaciones.CobroDetalleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** #758: el ticket de factura en moneda extranjera con Gs., la otra moneda y el detalle de pagos, en 32 columnas. */
class FacturaLegalTicketMonedaExtranjeraTest {

    @Mock private SucursalService sucursalService;
    @Mock private CambioService cambioService;
    @Mock private MonedaService monedaService;
    @Mock private CobroDetalleService cobroDetalleService;
    @InjectMocks private FacturaLegalGraphQL facturaLegalGraphQL;

    private final Moneda gs = moneda(1L, "GUARANI");
    private final Moneda rs = moneda(2L, "REAL");
    private final Moneda us = moneda(3L, "DOLAR");
    private FacturaLegal factura;
    private List<FacturaLegalItem> items;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.initMocks(this);
        Sucursal sucursal = new Sucursal();
        sucursal.setCodigoEstablecimientoFactura("001");
        when(sucursalService.findById(anyLong())).thenReturn(Optional.of(sucursal));
        when(monedaService.findById(1L)).thenReturn(Optional.of(gs));
        when(monedaService.findById(2L)).thenReturn(Optional.of(rs));
        when(monedaService.findById(3L)).thenReturn(Optional.of(us));
        when(cambioService.findLastValorEnGsByMonedaIdOrDefault(eq(2L), any())).thenReturn(1200.0);
        when(cambioService.findLastValorEnGsByMonedaIdOrDefault(eq(3L), any())).thenReturn(6250.0);

        Timbrado timbrado = new Timbrado();
        timbrado.setRazonSocial("Empresa de prueba S.A.");
        timbrado.setRuc("80000000-1");
        timbrado.setNumero("12345678");
        timbrado.setIsElectronico(false);
        timbrado.setFechaInicio(LocalDateTime.of(2026, 1, 1, 0, 0));
        timbrado.setFechaFin(LocalDateTime.of(2027, 1, 1, 0, 0));
        TimbradoDetalle td = new TimbradoDetalle();
        td.setTimbrado(timbrado);
        td.setPuntoExpedicion("001");

        factura = new FacturaLegal();
        factura.setId(1L);
        factura.setSucursalId(13L);
        factura.setTimbradoDetalle(td);
        factura.setNumeroFactura(122);
        factura.setCredito(false);
        factura.setNombre("CLIENTE DE PRUEBA");
        factura.setRuc("1234567");
        factura.setCreadoEn(LocalDateTime.of(2026, 12, 9, 10, 30));
        factura.setTotalFinal(1922124.0);
        factura.setDescuento(12152.0);
        factura.setIvaParcial10(174739.0);
        factura.setIvaParcial5(0.0);
        factura.setTotalParcial0(0.0);

        FacturaLegalItem item = new FacturaLegalItem();
        item.setDescripcion("producto de prueba");
        item.setCantidad(2.0f);
        item.setPrecioUnitario(967138.0);
        item.setTotal(1934276.0);
        item.setIva(10);
        items = Collections.singletonList(item);
    }

    private static Moneda moneda(long id, String denominacion) {
        Moneda m = new Moneda();
        m.setId(id);
        m.setDenominacion(denominacion);
        return m;
    }

    private static CobroDetalle detalle(Moneda moneda, String formaPago, double valor, boolean vuelto, Double cambio) {
        FormaPago fp = new FormaPago();
        fp.setId("EFECTIVO".equals(formaPago) ? 1L : 2L);
        fp.setDescripcion(formaPago);
        CobroDetalle cd = new CobroDetalle();
        cd.setMoneda(moneda);
        cd.setFormaPago(fp);
        cd.setValor(valor);
        cd.setPago(!vuelto);
        cd.setVuelto(vuelto);
        cd.setCambio(cambio);
        return cd;
    }

    /** US$ 310,02 a 6.200, pagada R$ 340 en efectivo a 1.150 y vuelto en Gs. */
    private Venta ventaPagadaEnReales(CobroDetalle... detalles) {
        Cobro cobro = new Cobro();
        cobro.setId(77L);
        when(cobroDetalleService.findByCobroId(77L, 13L)).thenReturn(new ArrayList<>(Arrays.asList(detalles)));
        Venta venta = new Venta();
        venta.setId(223799L);
        venta.setSucursalId(13L);
        venta.setCobro(cobro);
        return venta;
    }

    private String ticket(Venta venta, String monedaExtranjera, double tipoCambio) throws Exception {
        ByteArrayOutputStream memoria = new ByteArrayOutputStream();
        facturaLegalGraphQL.printTicket58mmFacturaMonedaExtranjera(venta, factura, items, null, monedaExtranjera,
                tipoCambio, memoria);
        // Sin el prefijo de estilo que escpos-coffee pone en cada linea: queda el texto que sale en el papel.
        return new String(memoria.toByteArray(), StandardCharsets.ISO_8859_1)
                .replaceAll("\u001bM.\u001bE.\u001d!.\u001b-.\u001ba.\u001b2\u001dB.", "");
    }

    private static String seccion(String texto, String desde, String hasta) {
        int i = texto.indexOf(desde);
        assertTrue(i >= 0, "falta " + desde);
        return texto.substring(i, texto.indexOf(hasta, i));
    }

    @Test
    void totalesConLasTresMonedasYDetalles() throws Exception {
        Venta venta = ventaPagadaEnReales(detalle(rs, "EFECTIVO", 340.0, false, 1150.0),
                detalle(gs, "EFECTIVO", -1000.0, true, 1.0));
        String texto = ticket(venta, "USD", 6200.0);

        assertEquals("------------Totales-------------\n"
                + "      Parcial    Desc.     Final\n"
                + "Us.    311,98     1,96    310,02\n"
                + "Gs. 1.934.276   12.152 1.922.124\n"
                + "Rs.   1681,98    10,57   1671,41\n"
                + "------------Detalles------------\n"
                + "              Pago        Vuelto\n"
                + "Rs.         340,00 (E)         0\n"
                + "Gs.                        1.000\n", seccion(texto, "------------Totales", "--------Liquidacion"));
    }

    @Test
    void ningunaLineaPasaDe32Columnas() throws Exception {
        Venta venta = ventaPagadaEnReales(detalle(us, "EFECTIVO", 300.0, false, 6200.0),
                detalle(rs, "TARJETA", 25.5, false, 1150.0), detalle(gs, "EFECTIVO", -50000.0, true, 1.0));
        String texto = ticket(venta, "DOLAR", 6200.0);
        for (String linea : seccion(texto, "------------Totales", "--------Liquidacion").split("\n")) {
            assertTrue(linea.length() <= 32, "pasa de 32: [" + linea + "]");
        }
        assertTrue(texto.contains("Us.         300,00 (E)         0"), texto);
        assertTrue(texto.contains("Rs.         25,50 (TJ)         0"), texto);
    }

    @Test
    void dosPagosConLaMismaFormaSeSuman() {
        List<String> lineas = FacturaLegalGraphQL.lineasDetallesDePago(Arrays.asList(
                detalle(rs, "EFECTIVO", 100.0, false, 1150.0), detalle(rs, "EFECTIVO", 40.0, false, 1150.0)));
        assertEquals("Rs.         140,00 (E)         0", lineas.get(2));
        assertEquals(3, lineas.size());
    }

    @Test
    void detalleSinMonedaSeSalteaSinRomperElTicket() {
        CobroDetalle roto = detalle(rs, "EFECTIVO", 100.0, false, 1150.0);
        roto.setMoneda(null);
        roto.setFormaPago(null);
        assertTrue(FacturaLegalGraphQL.lineasDetallesDePago(Collections.singletonList(roto)).isEmpty());
        CobroDetalle sinForma = detalle(rs, "EFECTIVO", 100.0, false, 1150.0);
        sinForma.setFormaPago(null);
        assertEquals("Rs.         100,00 (?)         0",
                FacturaLegalGraphQL.lineasDetallesDePago(Collections.singletonList(sinForma)).get(2));
    }

    @Test
    void elAumentoVaComoAum() throws Exception {
        factura.setDescuento(-12152.0);
        factura.setTotalFinal(1946428.0);
        String totales = seccion(ticket(null, "USD", 6200.0), "------------Totales", "--------Liquidacion");
        assertTrue(totales.contains("      Parcial     Aum.     Final"), totales);
        assertFalse(totales.contains("-1"), totales);
    }

    @Test
    void sinVentaNoHayDetallesYLaOtraVaALaDelDia() throws Exception {
        String texto = ticket(null, "USD", 6200.0);
        assertFalse(texto.contains("Detalles"), texto);
        assertTrue(texto.contains("Rs.   1611,90    10,13   1601,77"), "R$ a 1.200 del dia: " + texto);
    }

    @Test
    void laOtraSinCotizacionNoSeImprime() throws Exception {
        when(cambioService.findLastValorEnGsByMonedaIdOrDefault(eq(2L), any())).thenReturn(null);
        String totales = seccion(ticket(null, "USD", 6200.0), "------------Totales", "--------Liquidacion");
        assertFalse(totales.contains("Rs."), totales);
        assertTrue(totales.contains("Gs. 1.934.276"), totales);
    }

    @Test
    void unaFallaAlLeerMonedasOCotizacionesNoTumbaElTicket() throws Exception {
        when(cambioService.findLastValorEnGsByMonedaIdOrDefault(eq(2L), any())).thenThrow(new RuntimeException("base caida"));
        String totales = seccion(ticket(null, "USD", 6200.0), "------------Totales", "--------Liquidacion");
        assertTrue(totales.contains("Us.    311,98"), totales);
        assertFalse(totales.contains("Rs."), totales);
        when(monedaService.findById(2L)).thenThrow(new RuntimeException("base caida"));
        String sinOtras = seccion(ticket(null, "USD", 6200.0), "------------Totales", "--------Liquidacion");
        assertTrue(sinOtras.contains("Gs. 1.934.276"), sinOtras);
    }

    @Test
    void monedaDesconocidaVaConSuIsoYLasDosOtras() throws Exception {
        String texto = ticket(null, "EUR", 7000.0);
        assertTrue(texto.contains("EUR.   276,33     1,74    274,59"), texto);
        assertTrue(texto.contains("Rs."), texto);
        assertTrue(texto.contains("Us."), texto);
    }

    @Test
    void montoQueNoEntraSaleEnVariasLineas() {
        assertEquals("Gs.\nParcial: 12.345.678\nDesc.: 0\nFinal: 12.345.678",
                FacturaLegalGraphQL.filaTotales("Gs. ", "12.345.678", "0", "12.345.678", false));
        assertEquals("Gs.\nParcial: 1.000\nAum.: 1.200.000\nFinal: 2.200.000",
                FacturaLegalGraphQL.filaTotales("Gs. ", "1.000", "1.200.000", "2.200.000", true));
        assertEquals("Gs. 9.999.999  999.999 9.999.999",
                FacturaLegalGraphQL.filaTotales("Gs. ", "9.999.999", "999.999", "9.999.999", false));
    }

    @Test
    void cotizacionDelPagoAntesQueLaDeLaVentaYLaDelDia() {
        Venta venta = new Venta();
        venta.setMoneda(rs);
        venta.setCotizacion(new BigDecimal("1180"));
        CobroDetalle pago = detalle(rs, "EFECTIVO", 100.0, false, 1150.0);
        assertEquals(1150.0, FacturaLegalGraphQL.cotizacionParaTicket(rs, Collections.singletonList(pago), venta, 1200.0));
        pago.setCotizacion(new BigDecimal("1140"));
        assertEquals(1140.0, FacturaLegalGraphQL.cotizacionParaTicket(rs, Collections.singletonList(pago), venta, 1200.0));
        assertEquals(1180.0, FacturaLegalGraphQL.cotizacionParaTicket(rs, Collections.emptyList(), venta, 1200.0));
        assertEquals(1200.0, FacturaLegalGraphQL.cotizacionParaTicket(rs, Collections.emptyList(), null, 1200.0));
        assertNull(FacturaLegalGraphQL.cotizacionParaTicket(rs, Collections.emptyList(), null, null));
    }
}
