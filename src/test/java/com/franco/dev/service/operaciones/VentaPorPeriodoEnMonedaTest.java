package com.franco.dev.service.operaciones;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.operaciones.CobroDetalle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@code VentaService.valorEnSalida}: cada movimiento del cobro en la moneda de salida (#745). */
class VentaPorPeriodoEnMonedaTest {

    private static final Long DOLAR = 3L;

    private static Moneda moneda(long id, String denominacion) {
        Moneda m = new Moneda();
        m.setId(id);
        m.setDenominacion(denominacion);
        return m;
    }

    private static CobroDetalle cd(Moneda m, double valor, Double cambio, boolean descuento) {
        CobroDetalle cd = new CobroDetalle();
        cd.setMoneda(m);
        cd.setValor(valor);
        cd.setCambio(cambio);
        cd.setDescuento(descuento);
        return cd;
    }

    @Test
    void loCobradoEnDolaresVaTalCual() {
        assertEquals(10.0, VentaService.valorEnSalida(cd(moneda(3, "DOLAR"), 10, 5900.0, false), DOLAR, 6000.0));
    }

    @Test
    void guaraniesYRealesPasanPorGuaraniesALaCotizacionDeLaVenta() {
        assertEquals(2.0, VentaService.valorEnSalida(cd(moneda(1, "GUARANI"), 12000, 1.0, false), DOLAR, 6000.0), 1e-12);
        assertEquals(1.1, VentaService.valorEnSalida(cd(moneda(2, "REAL"), 6, 1100.0, false), DOLAR, 6000.0), 1e-12);
    }

    @Test
    void elDescuentoRestaComoEnGuaranies() {
        assertEquals(-0.5, VentaService.valorEnSalida(cd(moneda(1, "GUARANI"), 3000, 1.0, true), DOLAR, 6000.0), 1e-12);
    }

    @Test
    void sinCotizacionOMonedaDesconocidaNoSuma() {
        assertEquals(0.0, VentaService.valorEnSalida(cd(moneda(1, "GUARANI"), 12000, 1.0, false), DOLAR, null));
        assertEquals(0.0, VentaService.valorEnSalida(cd(moneda(9, "PESO"), 100, 50.0, false), DOLAR, 6000.0));
    }
}
