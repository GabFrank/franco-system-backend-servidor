package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.operaciones.Venta;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CotizacionesDeVentasTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 3, 8, 0);

    private static CotizacionesDeVentas cotizaciones() {
        MonedaDeSalida salida = new MonedaDeSalida(MonedaDeSalidaTest.dolar(), null, null);
        List<Object[]> filas = Arrays.asList(
                new Object[]{Timestamp.valueOf(T0), 5750.0},
                new Object[]{Timestamp.valueOf(T0.plusHours(5)), 5850.0},
                // dos filas en el mismo instante: rige la de mayor id, que viene después
                new Object[]{Timestamp.valueOf(T0.plusDays(1)), 6000.0},
                new Object[]{Timestamp.valueOf(T0.plusDays(1)), 6200.0});
        return new CotizacionesDeVentas(salida, filas);
    }

    private static Venta venta(long id, LocalDateTime creadoEn) {
        Venta v = new Venta();
        v.setId(id);
        v.setSucursalId(18L);
        v.setCreadoEn(creadoEn);
        return v;
    }

    @Test
    void cadaVentaTomaLaCotizacionVigenteAlCrearse() {
        CotizacionesDeVentas c = cotizaciones();
        assertEquals(5750.0, c.cotizacionDe(venta(1, T0)));
        assertEquals(5750.0, c.cotizacionDe(venta(2, T0.plusHours(4).plusMinutes(59))));
        assertEquals(5850.0, c.cotizacionDe(venta(3, T0.plusHours(5))));
        assertEquals(6200.0, c.cotizacionDe(venta(4, T0.plusDays(2))));
        assertEquals(1.0 / 5850.0, c.factor(venta(5, T0.plusHours(6))), 1e-15);
        c.exigirCotizaciones(); // todas tenían
    }

    @Test
    void laVentaEnLaMonedaDeSalidaUsaSuPropiaCotizacion() {
        Venta v = venta(1, T0.plusHours(6));
        v.setMoneda(MonedaDeSalidaTest.dolar());
        v.setCotizacion(new BigDecimal("6000"));
        CotizacionesDeVentas c = cotizaciones();
        assertTrue(c.enSalida(v));
        assertEquals(6000.0, c.cotizacionDe(v));
    }

    @Test
    void laVentaEnOtraMonedaUsaLaDelComercio() {
        Moneda real = new Moneda();
        real.setId(2L);
        real.setDenominacion("REAL");
        Venta v = venta(1, T0.plusHours(6));
        v.setMoneda(real);
        v.setCotizacion(new BigDecimal("1100"));
        CotizacionesDeVentas c = cotizaciones();
        assertFalse(c.enSalida(v));
        assertEquals(5850.0, c.cotizacionDe(v));
    }

    @Test
    void sinCotizacionAnteriorCortaElReporteContandoCadaVentaUnaVez() {
        CotizacionesDeVentas c = cotizaciones();
        Venta antes = venta(7, T0.minusMinutes(1));
        assertNull(c.cotizacionDe(antes));
        assertEquals(0.0, c.factor(antes));
        assertEquals(0.0, c.factor(venta(8, T0.minusDays(1))));
        GraphQLException e = assertThrows(GraphQLException.class, c::exigirCotizaciones);
        assertTrue(e.getMessage().startsWith("2 ventas del período no tienen cotización"), e.getMessage());
    }
}
