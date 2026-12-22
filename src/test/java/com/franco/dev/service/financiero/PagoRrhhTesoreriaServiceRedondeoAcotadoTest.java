package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.enums.FuentePago;
import com.franco.dev.domain.rrhh.LiquidacionSueldo;
import com.franco.dev.repository.rrhh.AguinaldoRepository;
import com.franco.dev.repository.rrhh.LiquidacionFinalRepository;
import com.franco.dev.repository.rrhh.LiquidacionSueldoRepository;
import com.franco.dev.service.operaciones.SolicitudPagoService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * El rol acotado paga RRHH en efectivo exacto, con un redondeo de hasta ₲ 1.000 por pago como descuento o
 * aumento (no hay monedas para entregar ₲ 583). Todo lo demás se sigue rechazando.
 */
class PagoRrhhTesoreriaServiceRedondeoAcotadoTest {

    private static final long GS = 1L;
    private static final long USD = 2L;

    private LiquidacionSueldoRepository liquidacionRepository;
    private PagoRrhhTesoreriaService service;
    private Moneda gs;
    private Moneda usd;

    @BeforeEach
    void setUp() {
        liquidacionRepository = mock(LiquidacionSueldoRepository.class);
        MonedaService monedaService = mock(MonedaService.class);
        service = new PagoRrhhTesoreriaService(liquidacionRepository, mock(LiquidacionFinalRepository.class),
                mock(AguinaldoRepository.class), mock(SolicitudPagoService.class), mock(PagoProveedorService.class),
                monedaService, mock(com.franco.dev.service.rrhh.PrestamoCuotaDescuentoService.class),
                mock(com.franco.dev.service.rrhh.ValeCuotaDescuentoService.class),
                mock(com.franco.dev.service.rrhh.ItemProgramadoAplicacionService.class));
        gs = new Moneda();
        gs.setId(GS);
        gs.setPrincipal(true);
        gs.setDenominacion("GUARANI");
        usd = new Moneda();
        usd.setId(USD);
        usd.setPrincipal(false);
        when(monedaService.findAll2()).thenReturn(List.of(gs, usd));
        liquidacion(10L, gs);
        liquidacion(11L, gs);
        liquidacion(20L, usd);
    }

    private void liquidacion(long id, Moneda moneda) {
        LiquidacionSueldo l = new LiquidacionSueldo();
        l.setId(id);
        l.setMoneda(moneda);
        when(liquidacionRepository.findById(id)).thenReturn(Optional.of(l));
    }

    private static PagoProveedorService.LineaPago efectivo(long moneda, long monto) {
        PagoProveedorService.LineaPago l = new PagoProveedorService.LineaPago();
        l.setFuente(FuentePago.CAJA_MAYOR);
        l.setCajaVirtualId(7L);
        l.setMonedaId(moneda);
        l.setMonto(BigDecimal.valueOf(monto));
        l.setMontoSolicitud(BigDecimal.valueOf(monto));
        return l;
    }

    /** Como la arma el desktop (distribuirFifo): sin caja, monto 0, el redondeo en montoSolicitud. */
    private static PagoProveedorService.LineaPago ajuste(long moneda, long monto, boolean descuento) {
        PagoProveedorService.LineaPago l = new PagoProveedorService.LineaPago();
        l.setFuente(FuentePago.AJUSTE);
        l.setMonedaId(moneda);
        l.setMonto(BigDecimal.ZERO);
        l.setCotizacion(BigDecimal.ONE);
        l.setMontoSolicitud(BigDecimal.valueOf(monto));
        l.setDescuento(descuento);
        l.setAumento(!descuento);
        return l;
    }

    private static PagoRrhhTesoreriaService.PagoRrhhConLineas pago(long liquidacionId, PagoProveedorService.LineaPago... lineas) {
        PagoRrhhTesoreriaService.PagoRrhhConLineas p = new PagoRrhhTesoreriaService.PagoRrhhConLineas();
        p.setConcepto(PagoRrhhTesoreriaService.ConceptoRrhh.LIQUIDACION);
        p.setDocumentoId(liquidacionId);
        p.setLineas(new ArrayList<>(List.of(lineas)));
        return p;
    }

    private void acepta(PagoRrhhTesoreriaService.PagoRrhhConLineas... pagos) {
        assertDoesNotThrow(() -> service.exigirEfectivoEnLaMonedaDelDocumento(List.of(pagos)));
    }

    private void rechaza(PagoRrhhTesoreriaService.PagoRrhhConLineas... pagos) {
        assertThrows(GraphQLException.class, () -> service.exigirEfectivoEnLaMonedaDelDocumento(List.of(pagos)));
    }

    @Test
    void efectivoExacto_sinRedondeo_comoHastaAhora() {
        acepta(pago(10L, efectivo(GS, 3_191_583)));
    }

    @Test
    void redondeaHaciaAbajoConDescuento() {
        acepta(pago(10L, efectivo(GS, 3_191_000), ajuste(GS, 583, true)));
    }

    @Test
    void redondeaHaciaArribaConAumento() {
        acepta(pago(10L, efectivo(GS, 3_192_000), ajuste(GS, 417, false)));
    }

    @Test
    void elTopeEsMilJusto() {
        acepta(pago(10L, efectivo(GS, 3_190_583), ajuste(GS, 1_000, true)));
        rechaza(pago(10L, efectivo(GS, 3_190_582), ajuste(GS, 1_001, true)));
    }

    @Test
    void elTopeEsPorPago_noPorLineaNiPorDocumento() {
        rechaza(pago(10L, efectivo(GS, 1_000_000), ajuste(GS, 600, true), ajuste(GS, 600, true)));
        rechaza(pago(10L, efectivo(GS, 1_000_000), ajuste(GS, 600, true)),
                pago(11L, efectivo(GS, 1_000_000), ajuste(GS, 600, true)));
        acepta(pago(10L, efectivo(GS, 1_000_000), ajuste(GS, 500, true)),
                pago(11L, efectivo(GS, 1_000_000), ajuste(GS, 500, false)));
    }

    @Test
    void soloEnLaMonedaPrincipal() {
        rechaza(pago(20L, efectivo(USD, 500), ajuste(USD, 1, true)));
        rechaza(pago(10L, efectivo(GS, 3_191_000), ajuste(USD, 583, true)));
    }

    @Test
    void elRedondeoNoMueveNiNombraUnaCaja() {
        PagoProveedorService.LineaPago conCaja = ajuste(GS, 583, true);
        conCaja.setCajaVirtualId(7L);
        rechaza(pago(10L, efectivo(GS, 3_191_000), conCaja));

        PagoProveedorService.LineaPago conMonto = ajuste(GS, 583, true);
        conMonto.setMonto(BigDecimal.valueOf(583));
        rechaza(pago(10L, efectivo(GS, 3_191_000), conMonto));

        PagoProveedorService.LineaPago conCuenta = ajuste(GS, 583, true);
        conCuenta.setCuentaBancariaId(3L);
        rechaza(pago(10L, efectivo(GS, 3_191_000), conCuenta));
    }

    @Test
    void elRedondeoEsDescuentoOAumento_unoSolo_yPositivo() {
        PagoProveedorService.LineaPago sinMarca = ajuste(GS, 583, true);
        sinMarca.setDescuento(false);
        rechaza(pago(10L, efectivo(GS, 3_191_000), sinMarca));

        PagoProveedorService.LineaPago lasDos = ajuste(GS, 583, true);
        lasDos.setAumento(true);
        rechaza(pago(10L, efectivo(GS, 3_191_000), lasDos));

        rechaza(pago(10L, efectivo(GS, 3_191_000), ajuste(GS, 0, true)));
        rechaza(pago(10L, efectivo(GS, 3_191_000), ajuste(GS, -583, true)));
    }

    @Test
    void elEfectivoSigueSinPoderLlevarDescuentoNiAumento() {
        PagoProveedorService.LineaPago conAumento = efectivo(GS, 3_192_000);
        conAumento.setAumento(true);
        rechaza(pago(10L, conAumento));
    }

    @Test
    void elEfectivoSigueSaliendoPorLoQueSaleDeLaCaja() {
        PagoProveedorService.LineaPago otroMonto = efectivo(GS, 3_191_000);
        otroMonto.setMontoSolicitud(BigDecimal.valueOf(3_191_583));
        rechaza(pago(10L, otroMonto));
    }
}
