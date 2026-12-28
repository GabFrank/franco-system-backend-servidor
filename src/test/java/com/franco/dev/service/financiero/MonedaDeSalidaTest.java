package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Moneda;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

/** #745: la moneda de salida de un reporte (redondeo, formato del PDF y el corte sin cotización). */
public class MonedaDeSalidaTest {

    public static Moneda dolar() {
        Moneda m = new Moneda();
        m.setId(3L);
        m.setDenominacion("DOLAR");
        m.setSimbolo("US$");
        m.setCodigoIso("USD");
        m.setDecimales(2);
        return m;
    }

    @Test
    void sinCosteoQuedaUnaFechaQueNuncaLlegaYPartidaCero() {
        MonedaDeSalida s = new MonedaDeSalida(dolar(), null, null);
        assertEquals(MonedaDeSalida.SIN_COSTEO, s.getCosteoDesde());
        assertEquals(0, s.getPartida().signum());

        MonedaDeSalida negativa = new MonedaDeSalida(dolar(), null, new BigDecimal("-1"));
        assertEquals(0, negativa.getPartida().signum(), "una partida no positiva no se usa");
    }

    @Test
    void formatoYEtiquetaDelPdf() {
        MonedaDeSalida s = new MonedaDeSalida(dolar(), null, null);
        assertEquals("#,##0.00", s.getPatron());
        assertEquals("US$", s.getEtiqueta());

        Moneda sinSimbolo = dolar();
        sinSimbolo.setSimbolo(" ");
        sinSimbolo.setDecimales(null);
        MonedaDeSalida t = new MonedaDeSalida(sinSimbolo, null, null);
        assertEquals("DOLAR", t.getEtiqueta());
        assertEquals("#,##0.00", t.getPatron(), "sin decimales cargados, 2 para lo que no es guaraní");
    }

    @Test
    void redondeoConDecimalesEsHalfUpYSinDecimalesEsElDeSiempre() {
        assertEquals(1.23, MonedaDeSalida.redondear(1.225, 2), 1e-12);
        assertEquals(-1.23, MonedaDeSalida.redondear(-1.225, 2), 1e-12);
        assertEquals(-2.0, MonedaDeSalida.redondear(-2.5, 0), 1e-12, "Math.round, como el reporte en Gs");
        assertEquals(3.0, MonedaDeSalida.redondear(2.5, 0), 1e-12);
    }

    @Test
    void cortaSiAlgunaVentaNoTieneCotizacion() {
        MonedaDeSalida s = new MonedaDeSalida(dolar(), null, null);
        s.exigirCotizaciones(0);
        GraphQLException e = assertThrows(GraphQLException.class, () -> s.exigirCotizaciones(3));
        assertTrue(e.getMessage().startsWith("3 ventas del período no tienen cotización de DOLAR"), e.getMessage());
        GraphQLException una = assertThrows(GraphQLException.class, () -> s.exigirCotizaciones(1));
        assertTrue(una.getMessage().startsWith("1 venta del período no tiene cotización"), una.getMessage());
    }

    @Test
    void elAvisoNombraLoQueNoSePudoConvertir() {
        MonedaDeSalida s = new MonedaDeSalida(dolar(), null, null);
        s.exigirCotizaciones(0, "gasto", "gastos", "del gasto");
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> s.exigirCotizaciones(2, "gasto", "gastos", "del gasto"));
        assertTrue(e.getMessage().startsWith("2 gastos del período no tienen cotización de DOLAR cargada antes del gasto"),
                e.getMessage());
    }
}
