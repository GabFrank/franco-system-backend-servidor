package com.franco.dev.service.activos.util;

import com.franco.dev.domain.activos.Mueble;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * #721: la regla de situacion de pago estaba copiada en los tres resolvers (vehiculo, mueble,
 * inmueble) y {@code normalizeFinancialData} en los tres servicios. Ahora vive aca; estos tests
 * fijan el comportamiento que tenian las copias.
 */
class ActivoPagoNormalizerSituacionTest {

    private static Mueble bien(String situacion, String total, String pagado, Integer cuotas, Integer pagadas) {
        Mueble m = new Mueble();
        m.setSituacionPago(situacion);
        m.setMontoTotal(total != null ? new BigDecimal(total) : null);
        m.setMontoYaPagado(pagado != null ? new BigDecimal(pagado) : null);
        m.setCantidadCuotas(cuotas);
        m.setCantidadCuotasPagadas(pagadas);
        return m;
    }

    private static void montoIgual(String esperado, BigDecimal real) {
        assertEquals(0, new BigDecimal(esperado).compareTo(real), "esperado " + esperado + ", vino " + real);
    }

    // --- formulario (resolvers) ---

    @Test
    void formularioPagadoCompletaCuotasYMonto() {
        Mueble m = bien("PAGADO", "1000", "200", 10, 2);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals(10, m.getCantidadCuotasPagadas());
        montoIgual("1000", m.getMontoYaPagado());
    }

    @Test
    void formularioPagadoSinDatosQuedaEnCero() {
        Mueble m = bien("PAGADO", null, null, null, null);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals(0, m.getCantidadCuotasPagadas());
        montoIgual("0", m.getMontoYaPagado());
    }

    @Test
    void formularioPagandoConMontoYCuotasCubiertosPasaAPagado() {
        Mueble m = bien("PAGANDO", "1000", "1000", 10, 10);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals("PAGADO", m.getSituacionPago());
    }

    @Test
    void formularioPagandoConMontoCubiertoPeroCuotasNoSigueEnPagando() {
        Mueble m = bien("PAGANDO", "1000", "1000", 10, 5);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals("PAGANDO", m.getSituacionPago());
        assertEquals(5, m.getCantidadCuotasPagadas());
    }

    @Test
    void formularioPagandoSoloConCuotasCubiertasPasaAPagado() {
        Mueble m = bien("PAGANDO", null, null, 6, 6);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals("PAGADO", m.getSituacionPago());
        assertEquals(6, m.getCantidadCuotasPagadas());
    }

    @Test
    void formularioPagandoSoloConMontoCubiertoPasaAPagadoConElTotal() {
        Mueble m = bien("PAGANDO", "1000", "1500", null, null);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals("PAGADO", m.getSituacionPago());
        montoIgual("1000", m.getMontoYaPagado());
    }

    @Test
    void formularioPagandoConSaldoNoCambia() {
        Mueble m = bien("PAGANDO", "1000", "300", 10, 3);
        ActivoPagoNormalizer.aplicarSituacionDelFormulario(m);
        assertEquals("PAGANDO", m.getSituacionPago());
        montoIgual("300", m.getMontoYaPagado());
        assertEquals(3, m.getCantidadCuotasPagadas());
    }

    // --- al guardar (servicios) ---

    @Test
    void alGuardarDadoCompletaElPagoYPoneCuotasEnCeroSiNoHay() {
        Mueble m = bien("DADO", "800", null, null, null);
        ActivoPagoNormalizer.normalizarAlGuardar(m);
        montoIgual("800", m.getMontoYaPagado());
        assertEquals(0, m.getCantidadCuotas());
        assertEquals(0, m.getCantidadCuotasPagadas());
    }

    @Test
    void alGuardarComodatoConCuotasLasDaPorPagadas() {
        Mueble m = bien("COMODATO", null, null, 4, 1);
        ActivoPagoNormalizer.normalizarAlGuardar(m);
        assertEquals(4, m.getCantidadCuotasPagadas());
    }

    @Test
    void alGuardarPagandoSinSaldoPasaAPagado() {
        Mueble m = bien("PAGANDO", "1000", "1000", 10, 5);
        ActivoPagoNormalizer.normalizarAlGuardar(m);
        assertEquals("PAGADO", m.getSituacionPago());
        assertEquals(10, m.getCantidadCuotasPagadas());
    }

    @Test
    void alGuardarPagandoConSaldoNoCambia() {
        Mueble m = bien("PAGANDO", "1000", "400", 10, 4);
        ActivoPagoNormalizer.normalizarAlGuardar(m);
        assertEquals("PAGANDO", m.getSituacionPago());
        assertEquals(4, m.getCantidadCuotasPagadas());
    }

    @Test
    void alGuardarSinSituacionNoToca() {
        Mueble m = bien(null, "1000", "1", null, null);
        ActivoPagoNormalizer.normalizarAlGuardar(m);
        montoIgual("1", m.getMontoYaPagado());
        assertEquals(null, m.getCantidadCuotas());
    }
}
