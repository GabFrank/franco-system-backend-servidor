package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.PagoSolicitudDetalle;
import com.franco.dev.domain.rrhh.Vale;
import com.franco.dev.fmc.event.ValeResultadoEvent;
import com.franco.dev.domain.rrhh.enums.ValeEstado;
import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado;
import com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository;
import com.franco.dev.repository.operaciones.SolicitudPagoRepository;
import com.franco.dev.repository.rrhh.LiquidacionFinalItemRepository;
import com.franco.dev.repository.rrhh.LiquidacionItemRepository;
import com.franco.dev.repository.rrhh.ValeCuotaRepository;
import com.franco.dev.repository.rrhh.ValeRepository;
import com.franco.dev.service.financiero.CajaVirtualService;
import com.franco.dev.service.financiero.MovimientoCajaVirtualService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Un vale con obligacion de pago (creado desde tesoreria) se paga solo desde tesoreria.
 * Caso real: bodega, vale #140 confirmado por caja dejo SP-000062 abierta para siempre.
 */
class ValeServiceConfirmarTest {

    private static final com.franco.dev.domain.personas.Usuario QUIEN = new com.franco.dev.domain.personas.Usuario();

    private ValeRepository repository;
    private PagoSolicitudDetalleRepository detalleRepository;
    private MovimientoCajaVirtualService movimientoService;
    private SolicitudPagoRepository solicitudRepository;
    private final org.springframework.context.ApplicationEventPublisher publisher =
            mock(org.springframework.context.ApplicationEventPublisher.class);
    private final LiquidacionItemRepository liquidacionItems = mock(LiquidacionItemRepository.class);
    private final LiquidacionFinalItemRepository finiquitoItems = mock(LiquidacionFinalItemRepository.class);
    private ValeService service;

    @BeforeEach
    void setUp() {
        repository = mock(ValeRepository.class);
        detalleRepository = mock(PagoSolicitudDetalleRepository.class);
        movimientoService = mock(MovimientoCajaVirtualService.class);
        solicitudRepository = mock(SolicitudPagoRepository.class);
        CajaVirtualService cajaService = mock(CajaVirtualService.class);
        when(cajaService.findById(5L)).thenReturn(Optional.of(new CajaVirtual()));
        service = new ValeService(repository, cajaService, movimientoService, mock(UsuarioService.class),
                detalleRepository, mock(ValeCuotaRepository.class), liquidacionItems,
                finiquitoItems, solicitudRepository, publisher);
        when(repository.save(any(Vale.class))).thenAnswer(i -> i.getArgument(0));
        when(movimientoService.registrarMovimiento(any())).thenAnswer(i -> {
            MovimientoCajaVirtual m = i.getArgument(0);
            m.setId(900L);
            return m;
        });
        when(detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(anyLong())).thenReturn(List.of());
    }

    private Vale vale(ValeEstado estado, Long solicitudPagoId) {
        Vale v = new Vale();
        v.setId(140L); v.setEstado(estado); v.setMonto(BigDecimal.valueOf(200_000));
        v.setSolicitudPagoId(solicitudPagoId);
        when(repository.lockById(140L)).thenReturn(Optional.of(v));
        return v;
    }

    private PagoSolicitudDetalle detalle(boolean anulado) {
        PagoSolicitudDetalle d = new PagoSolicitudDetalle();
        d.setAnulado(anulado);
        return d;
    }

    @Test
    void confirmarRechazaUnValeConPagoPendienteEnTesoreria() {
        Vale v = vale(ValeEstado.SOLICITADO, 62L);

        GraphQLException ex = assertThrows(GraphQLException.class, () -> service.confirmar(140L, 5L, null, null, QUIEN));

        assertTrue(ex.getMessage().contains("tesoreria"));
        assertEquals(ValeEstado.SOLICITADO, v.getEstado());
        verifyNoInteractions(movimientoService);
        verify(repository, never()).save(any());
    }

    @Test
    void confirmarSinSolicitudSigueEgresandoPorCaja() {
        Vale v = vale(ValeEstado.SOLICITADO, null);

        service.confirmar(140L, 5L, null, null, QUIEN);

        assertEquals(ValeEstado.CONFIRMADO, v.getEstado());
        assertEquals(900L, v.getMovimientoCajaVirtualId());
        verify(movimientoService).registrarMovimiento(any());
    }

    @Test
    void anularRechazaSiTesoreriaTieneUnPagoVivo() {
        vale(ValeEstado.CONFIRMADO, 62L);
        when(detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(62L))
                .thenReturn(List.of(detalle(true), detalle(false)));

        Vale v = repository.lockById(140L).get();

        assertThrows(GraphQLException.class, () -> service.anular(140L, QUIEN));
        assertEquals(ValeEstado.CONFIRMADO, v.getEstado());
        verify(repository, never()).save(any());
        verify(movimientoService, never()).revertirMovimiento(anyLong(), anyString(), any());
    }

    @Test
    void anularConSolicitudSinPagoRevierteElEgresoDirecto() {
        // El vale #140: confirmado por caja antes del fix, solicitud sin pagos (o solo anulados).
        Vale v = vale(ValeEstado.CONFIRMADO, 62L);
        v.setCajaVirtualId(5L); v.setMovimientoCajaVirtualId(777L);
        when(detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(62L)).thenReturn(List.of(detalle(true)));

        service.anular(140L, QUIEN);

        assertEquals(ValeEstado.ANULADO, v.getEstado());
        verify(movimientoService).revertirMovimiento(eq(777L), anyString(), any());
    }

    @Test
    void anularUnValePendienteCancelaSuSolicitud() {
        Vale v = vale(ValeEstado.SOLICITADO, 62L);
        SolicitudPago sp = new SolicitudPago();
        sp.setId(62L); sp.setEstado(SolicitudPagoEstado.SOLICITADO);
        when(solicitudRepository.findById(62L)).thenReturn(Optional.of(sp));

        service.anular(140L, QUIEN);

        assertEquals(ValeEstado.ANULADO, v.getEstado());
        assertEquals(SolicitudPagoEstado.CANCELADO, sp.getEstado());
        assertTrue(sp.getObservaciones().contains("#140"));
        verify(solicitudRepository).save(sp);
        verifyNoInteractions(movimientoService);
    }

    @Test
    void anularRechazaUnValePendienteConPagoParcialVivo() {
        vale(ValeEstado.SOLICITADO, 62L);
        when(detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(62L)).thenReturn(List.of(detalle(false)));

        assertThrows(GraphQLException.class, () -> service.anular(140L, QUIEN));
        verify(solicitudRepository, never()).save(any());
    }

    @Test
    void rechazarGuardaElMotivoCancelaLaSolicitudYAvisa() {
        Vale v = vale(ValeEstado.SOLICITADO, 62L);
        SolicitudPago sp = new SolicitudPago();
        sp.setId(62L); sp.setEstado(SolicitudPagoEstado.SOLICITADO);
        when(solicitudRepository.findById(62L)).thenReturn(Optional.of(sp));

        service.rechazar(140L, "  Ya tenés dos vales este mes ", QUIEN);

        assertEquals(ValeEstado.ANULADO, v.getEstado());
        assertEquals("Ya tenés dos vales este mes", v.getMotivoRechazo());
        assertEquals(SolicitudPagoEstado.CANCELADO, sp.getEstado());
        verify(publisher).publishEvent(argThat((org.springframework.context.ApplicationEvent e) ->
                "Ya tenés dos vales este mes".equals(((ValeResultadoEvent) e).getMotivoRechazo())));
        verifyNoInteractions(movimientoService);
    }

    @Test
    void rechazarExigeMotivoYQueSigaPendiente() {
        Vale v = vale(ValeEstado.SOLICITADO, null);
        assertThrows(GraphQLException.class, () -> service.rechazar(140L, "   ", QUIEN));
        assertThrows(GraphQLException.class, () -> service.rechazar(140L, "x".repeat(201), QUIEN));
        assertEquals(ValeEstado.SOLICITADO, v.getEstado());

        for (ValeEstado e : new ValeEstado[]{ValeEstado.CONFIRMADO, ValeEstado.DESCONTADO, ValeEstado.ANULADO}) {
            v.setEstado(e);
            assertThrows(GraphQLException.class, () -> service.rechazar(140L, "No corresponde", QUIEN));
            assertEquals(e, v.getEstado());
        }
        assertNull(v.getMotivoRechazo());
        verifyNoInteractions(publisher, movimientoService);
    }

    @Test
    void confirmarAvisaYAnularNo() {
        vale(ValeEstado.SOLICITADO, null);
        service.confirmar(140L, 5L, null, null, QUIEN);
        service.anular(140L, QUIEN);
        verify(publisher, times(1)).publishEvent(any(ValeResultadoEvent.class));
    }

    /** #794: en un vale pedido por la app, vale.usuario es el funcionario; la caja la firma quien mueve la plata. */
    @Test
    void laCajaLaFirmaQuienConfirmaYQuienAnula() {
        Vale v = vale(ValeEstado.SOLICITADO, null);
        v.setUsuario(new com.franco.dev.domain.personas.Usuario());
        v.getUsuario().setId(77L);
        com.franco.dev.domain.personas.Usuario rrhh = new com.franco.dev.domain.personas.Usuario();
        rrhh.setId(1L);

        service.confirmar(140L, 5L, null, null, rrhh);
        verify(movimientoService).registrarMovimiento(argThat(m -> m.getUsuario() == rrhh));

        service.anular(140L, rrhh);
        verify(movimientoService).revertirMovimiento(eq(900L), anyString(), same(rrhh));
    }

    @Test
    void crearConfirmadoTambienFirmaConQuienPaga() {
        Vale v = vale(ValeEstado.SOLICITADO, null);
        service.crearConfirmado(v, 5L, null, QUIEN);
        verify(movimientoService).registrarMovimiento(argThat(m -> m.getUsuario() == QUIEN));
    }

    // ---- #794: RRHH aprueba menos de lo pedido desde la app ----

    private Vale pedidoPorApp(Long solicitudPagoId) {
        Vale v = vale(ValeEstado.SOLICITADO, solicitudPagoId);
        com.franco.dev.domain.financiero.Moneda gs = new com.franco.dev.domain.financiero.Moneda();
        gs.setDecimales(0);
        v.setMoneda(gs);
        v.setMontoSolicitado(new BigDecimal("200000.00"));
        return v;
    }

    private SolicitudPago orden(SolicitudPagoEstado estado) {
        SolicitudPago sp = new SolicitudPago();
        sp.setId(62L); sp.setEstado(estado);
        when(solicitudRepository.findById(62L)).thenReturn(Optional.of(sp));
        return sp;
    }

    @Test
    void cambiarMontoBajaYVuelveASubirHastaLoPedido() {
        Vale v = pedidoPorApp(null);
        service.cambiarMonto(140L, new BigDecimal("50000.0"), QUIEN);
        assertEquals(0, new BigDecimal(50_000).compareTo(v.getMonto()));
        assertSame(QUIEN, v.getAutorizadoPor());
        service.cambiarMonto(140L, new BigDecimal("200000.0"), QUIEN);
        assertEquals(0, v.getMontoSolicitado().compareTo(v.getMonto()));
        assertEquals(ValeEstado.SOLICITADO, v.getEstado());
        verifyNoInteractions(publisher, movimientoService);
    }

    @Test
    void cambiarMontoRechazaMontosInvalidos() {
        Vale v = pedidoPorApp(null);
        for (BigDecimal m : new BigDecimal[]{null, BigDecimal.ZERO, BigDecimal.valueOf(-1), BigDecimal.valueOf(200_001),
                new BigDecimal("1000.5")}) {
            assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, m, QUIEN));
        }
        assertEquals(BigDecimal.valueOf(200_000), v.getMonto());
    }

    @Test
    void cambiarMontoSoloEnUnoPendienteYPedidoPorLaApp() {
        Vale v = pedidoPorApp(null);
        for (ValeEstado e : new ValeEstado[]{ValeEstado.CONFIRMADO, ValeEstado.DESCONTADO, ValeEstado.ANULADO}) {
            v.setEstado(e);
            assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, BigDecimal.TEN, QUIEN));
        }
        v.setEstado(ValeEstado.SOLICITADO);
        v.setMontoSolicitado(null);
        assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, BigDecimal.TEN, QUIEN));
        verify(repository, never()).save(any());
    }

    @Test
    void cambiarMontoNoTocaUnValeQueYaEstaEnUnaLiquidacionOFiniquito() {
        Vale v = pedidoPorApp(null);
        when(liquidacionItems.findLiquidacionesVivasConVale(140L)).thenReturn(List.of(8L));
        assertTrue(assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, BigDecimal.TEN, QUIEN))
                .getMessage().contains("liquidación #8"));
        when(liquidacionItems.findLiquidacionesVivasConVale(140L)).thenReturn(List.of());
        when(finiquitoItems.findFiniquitosVivosConVale(140L)).thenReturn(List.of(9L));
        assertTrue(assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, BigDecimal.TEN, QUIEN))
                .getMessage().contains("finiquito #9"));
        assertEquals(BigDecimal.valueOf(200_000), v.getMonto());
    }

    /** El pago se anulo: la orden vieja tiene el total anterior y pagarla dejaria el vale sin confirmar. */
    @Test
    void cambiarMontoCancelaLaOrdenSinPagos() {
        Vale v = pedidoPorApp(62L);
        SolicitudPago sp = orden(SolicitudPagoEstado.SOLICITADO);
        when(detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(62L)).thenReturn(List.of(detalle(true)));
        service.cambiarMonto(140L, BigDecimal.valueOf(50_000), QUIEN);
        assertEquals(SolicitudPagoEstado.CANCELADO, sp.getEstado());
        assertEquals(BigDecimal.valueOf(50_000), v.getMonto());
    }

    @Test
    void cambiarMontoNoTocaUnaOrdenConPagos() {
        Vale v = pedidoPorApp(62L);
        SolicitudPago sp = orden(SolicitudPagoEstado.PARCIAL);
        assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, BigDecimal.TEN, QUIEN));
        sp.setEstado(SolicitudPagoEstado.SOLICITADO);
        when(detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(62L)).thenReturn(List.of(detalle(false)));
        assertThrows(GraphQLException.class, () -> service.cambiarMonto(140L, BigDecimal.TEN, QUIEN));
        assertEquals(SolicitudPagoEstado.SOLICITADO, sp.getEstado());
        assertEquals(BigDecimal.valueOf(200_000), v.getMonto());
    }

    @Test
    void confirmarExigeElMontoQueSeVe() {
        Vale v = pedidoPorApp(null);
        v.setMonto(new BigDecimal("50000.00"));
        assertThrows(GraphQLException.class, () -> service.confirmar(140L, 5L, null, BigDecimal.valueOf(200_000), QUIEN));
        // Un desktop viejo no lo manda: puede estar mostrando el monto anterior.
        assertThrows(GraphQLException.class, () -> service.confirmar(140L, 5L, null, null, QUIEN));
        verifyNoInteractions(movimientoService);
        service.confirmar(140L, 5L, null, new BigDecimal("50000.0"), QUIEN);
        assertEquals(ValeEstado.CONFIRMADO, v.getEstado());
    }
}
