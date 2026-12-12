package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.enums.*;
import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.repository.financiero.CajaVirtualRepository;
import com.franco.dev.repository.financiero.MonedaRepository;
import com.franco.dev.service.operaciones.SolicitudPagoService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** CPP (F6): pago simple/mixto, transición de estado, ajuste Fx, tope por saldo. Sin ledger de proveedor. */
class PagoProveedorServiceTest {

    private SolicitudPagoService solicitudPagoService;
    private com.franco.dev.service.operaciones.PagoService pagoService;
    private TesoreriaService tesoreriaService;
    private BancoLedgerService bancoLedgerService;
    private CajaVirtualRepository cajaVirtualRepository;
    private MonedaRepository monedaRepository;
    private ChequeGestionService chequeGestionService;
    private com.franco.dev.repository.financiero.ChequeraRepository chequeraRepo;
    private IdempotenciaService idempotenciaService;
    private PagoProveedorService service;

    private SolicitudPago sp;

    private TesoreriaSecurityService seguridad;
    private com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository detalleRepo;

    @BeforeEach
    void setUp() {
        solicitudPagoService = mock(SolicitudPagoService.class);
        pagoService = mock(com.franco.dev.service.operaciones.PagoService.class);
        tesoreriaService = mock(TesoreriaService.class);
        bancoLedgerService = mock(BancoLedgerService.class);
        cajaVirtualRepository = mock(CajaVirtualRepository.class);
        monedaRepository = mock(MonedaRepository.class);
        com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository detalleRepo =
                mock(com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository.class);
        when(detalleRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        com.franco.dev.repository.financiero.MovimientoBancarioRepository movBancarioRepo =
                mock(com.franco.dev.repository.financiero.MovimientoBancarioRepository.class);
        chequeGestionService = mock(ChequeGestionService.class);
        chequeraRepo = mock(com.franco.dev.repository.financiero.ChequeraRepository.class);
        com.franco.dev.domain.operaciones.Pago pagoEvento = new com.franco.dev.domain.operaciones.Pago();
        pagoEvento.setId(500L);
        when(pagoService.save(any())).thenReturn(pagoEvento);
        PreGastoService preGastoService = mock(PreGastoService.class);
        com.franco.dev.service.rrhh.ValeService valeService = mock(com.franco.dev.service.rrhh.ValeService.class);
        // Los otros conceptos de RRHH pagables desde el hub. Los mocks devuelven false en
        // tieneSolicitud, asi que el evento se clasifica como compra/gasto, que es lo que
        // ejercitan estos tests.
        com.franco.dev.service.rrhh.LiquidacionSueldoService liquidacionSueldoService =
                mock(com.franco.dev.service.rrhh.LiquidacionSueldoService.class);
        com.franco.dev.service.rrhh.LiquidacionFinalService liquidacionFinalService =
                mock(com.franco.dev.service.rrhh.LiquidacionFinalService.class);
        com.franco.dev.service.rrhh.AguinaldoService aguinaldoService =
                mock(com.franco.dev.service.rrhh.AguinaldoService.class);
        // Espeja el gasto pagado desde la caja mayor en financiero.gasto; estos tests miran el
        // motor de pago, no el espejo.
        GastoTesoreriaService gastoTesoreriaService = mock(GastoTesoreriaService.class);
        // El ACL de cajas acota detalleDePago; estos tests no lo ejercitan.
        seguridad = mock(TesoreriaSecurityService.class);
        this.detalleRepo = detalleRepo;
        // Por defecto la clave es nueva (o no hay): la idempotencia deja correr la operacion.
        idempotenciaService = mock(IdempotenciaService.class);
        when(idempotenciaService.ejecutar(any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> inv.<java.util.function.Supplier<Object>>getArgument(4).get());
        service = new PagoProveedorService(solicitudPagoService, pagoService, tesoreriaService, bancoLedgerService,
                chequeGestionService, chequeraRepo, cajaVirtualRepository, monedaRepository, detalleRepo,
                seguridad, movBancarioRepo,
                preGastoService, gastoTesoreriaService, valeService, liquidacionSueldoService,
                liquidacionFinalService, aguinaldoService, idempotenciaService);

        com.franco.dev.domain.personas.Persona persona = new com.franco.dev.domain.personas.Persona(); persona.setNombre("PROV X");
        Proveedor prov = new Proveedor(); prov.setId(7L); prov.setPersona(persona);
        sp = new SolicitudPago(); sp.setId(1L); sp.setMontoTotal(new java.math.BigDecimal("100000.0"));
        sp.setMontoPagado(BigDecimal.ZERO); sp.setEstado(SolicitudPagoEstado.PENDIENTE); sp.setProveedor(prov);

        com.franco.dev.repository.operaciones.SolicitudPagoRepository spRepo =
                mock(com.franco.dev.repository.operaciones.SolicitudPagoRepository.class);
        when(solicitudPagoService.getRepository()).thenReturn(spRepo);
        when(spRepo.lockById(1L)).thenReturn(Optional.of(sp));
        when(spRepo.findById(1L)).thenReturn(Optional.of(sp));
        // La guarda de #302 lee solo el tipo; se resuelve en el momento para ver el tipo que fija cada test.
        when(spRepo.findTipoById(anyLong())).thenAnswer(inv ->
                spRepo.lockById(inv.getArgument(0)).map(SolicitudPago::getTipo));
        when(solicitudPagoService.save(any())).thenAnswer(i -> i.getArgument(0));
        // FIX #1: la conclusión del pago delega en actualizarEstado (que en prod fija el estado
        // y marca las notas como pagadas). El mock reproduce el efecto de estado sobre la solicitud
        // resuelta por id (lockById cubre sp y sp2), para que las aserciones de estado sigan valiendo.
        when(solicitudPagoService.actualizarEstado(anyLong(), any())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            SolicitudPagoEstado est = inv.getArgument(1);
            SolicitudPago target = spRepo.lockById(id).orElseGet(() -> spRepo.findById(id).orElse(null));
            if (target != null) target.setEstado(est);
            return target;
        });
        com.franco.dev.domain.financiero.MovimientoCajaVirtual mcv = new com.franco.dev.domain.financiero.MovimientoCajaVirtual();
        mcv.setId(888L);
        when(tesoreriaService.registrar(any())).thenReturn(mcv);
        com.franco.dev.domain.financiero.MovimientoBancario mb = new com.franco.dev.domain.financiero.MovimientoBancario();
        mb.setId(999L);
        when(bancoLedgerService.registrar(anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(mb);
        when(cajaVirtualRepository.findById(anyLong())).thenReturn(Optional.of(new com.franco.dev.domain.financiero.CajaVirtual()));
    }

    private PagoProveedorService.LineaPago linea(FuentePago fuente, double monto) {
        PagoProveedorService.LineaPago l = new PagoProveedorService.LineaPago();
        l.setFuente(fuente); l.setMonto(BigDecimal.valueOf(monto));
        l.setCajaVirtualId(9L); l.setCuentaBancariaId(4L);
        return l;
    }

    @Test
    void pago_total_caja_concluye() {
        service.pagar(1L, Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 100000)), null);
        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        assertEquals(0, sp.getMontoPagado().compareTo(new BigDecimal("100000")));
        verify(tesoreriaService).registrar(any());
    }

    @Test
    void pago_con_ajuste_descuento_concluye_sin_mover_efectivo_extra() {
        // Efectivo 99.872 + ajuste descuento 128 = deuda 100.000 → CONCLUIDO, el ajuste no postea movimiento.
        PagoProveedorService.LineaPago fisica = linea(FuentePago.CAJA_MAYOR, 99872);
        fisica.setMontoSolicitud(new BigDecimal("99872"));
        PagoProveedorService.LineaPago ajuste = new PagoProveedorService.LineaPago();
        ajuste.setFuente(FuentePago.AJUSTE); ajuste.setDescuento(true);
        ajuste.setMonto(BigDecimal.ZERO); ajuste.setMontoSolicitud(new BigDecimal("128"));
        service.pagar(1L, Arrays.asList(fisica, ajuste), null);
        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        assertEquals(0, sp.getMontoPagado().compareTo(new BigDecimal("100000")));
        verify(tesoreriaService, times(1)).registrar(any()); // solo la línea física
    }

    @Test
    void pago_total_delega_en_actualizar_estado() {
        // FIX #1: al concluir, el pago pasa por actualizarEstado(CONCLUIDO), que marca las
        // notas de recepción como pagadas. Sin esto, las notas quedaban "disponibles para pago".
        service.pagar(1L, Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 100000)), null);
        verify(solicitudPagoService).actualizarEstado(1L, SolicitudPagoEstado.CONCLUIDO);
    }

    @Test
    void pago_parcial_no_delega_en_actualizar_estado() {
        // FIX #1: la rama parcial NO pasa por actualizarEstado (PARCIAL→PARCIAL no es transición válida).
        service.pagar(1L, Collections.singletonList(linea(FuentePago.CUENTA_BANCARIA, 40000)), null);
        verify(solicitudPagoService, never()).actualizarEstado(anyLong(), any());
    }

    @Test
    void pago_parcial_deja_parcial() {
        service.pagar(1L, Collections.singletonList(linea(FuentePago.CUENTA_BANCARIA, 40000)), null);
        assertEquals(SolicitudPagoEstado.PARCIAL, sp.getEstado());
        assertEquals(0, sp.getMontoPagado().compareTo(new BigDecimal("40000")));
        verify(bancoLedgerService).registrar(eq(4L), eq(MovimientoBancarioTipo.SALIDA_MANUAL),
                argThat(v -> v.compareTo(new BigDecimal("40000")) == 0), any(), any(), any(), any());
    }

    @Test
    void pago_mixto_dos_lineas_suma_ambas() {
        service.pagar(1L, Arrays.asList(linea(FuentePago.CAJA_MAYOR, 60000), linea(FuentePago.CUENTA_BANCARIA, 40000)), null);
        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        verify(tesoreriaService).registrar(any());
        verify(bancoLedgerService).registrar(anyLong(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void pago_dos_solicitudes_misma_fuente_consolida_un_movimiento() {
        SolicitudPago sp2 = new SolicitudPago(); sp2.setId(2L); sp2.setMontoTotal(new java.math.BigDecimal("50000.0"));
        sp2.setMontoPagado(BigDecimal.ZERO); sp2.setEstado(SolicitudPagoEstado.PENDIENTE); sp2.setProveedor(sp.getProveedor());
        com.franco.dev.repository.operaciones.SolicitudPagoRepository spRepo = solicitudPagoService.getRepository();
        when(spRepo.lockById(2L)).thenReturn(Optional.of(sp2));

        PagoProveedorService.SolicitudConLineas s1 = new PagoProveedorService.SolicitudConLineas();
        s1.setSolicitudId(1L); s1.setLineas(Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 100000)));
        PagoProveedorService.SolicitudConLineas s2 = new PagoProveedorService.SolicitudConLineas();
        s2.setSolicitudId(2L); s2.setLineas(Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 50000)));

        service.pagarLoteMixto(Arrays.asList(s1, s2), null);

        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp2.getEstado());
        verify(tesoreriaService, times(1)).registrar(any()); // ambas notas → un solo movimiento consolidado
    }

    @Test
    void pago_con_cheque_emite_cheque_y_liga_detalle() {
        // Una línea CHEQUE emite 1 cheque (vía ChequeGestionService) y no se consolida como banco.
        com.franco.dev.domain.financiero.Chequera chq = new com.franco.dev.domain.financiero.Chequera();
        chq.setId(3L);
        when(chequeraRepo.findById(3L)).thenReturn(Optional.of(chq));
        com.franco.dev.domain.financiero.Cheque emitido = new com.franco.dev.domain.financiero.Cheque();
        emitido.setId(77L);
        when(chequeGestionService.emitir(any(), any())).thenReturn(emitido);

        PagoProveedorService.LineaPago l = new PagoProveedorService.LineaPago();
        l.setFuente(FuentePago.CHEQUE); l.setChequeraId(3L); l.setDiferido(true);
        l.setMonto(BigDecimal.valueOf(100000)); l.setMontoSolicitud(BigDecimal.valueOf(100000));

        service.pagar(1L, Collections.singletonList(l), null);

        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        verify(chequeGestionService, times(1)).emitir(any(), any());
        verify(tesoreriaService, never()).registrar(any());          // no toca caja
        verify(bancoLedgerService, never()).registrar(anyLong(), any(), any(), any(), any(), any(), any()); // el banco lo toca emitir, no el pago
    }

    @Test
    void pago_mayor_al_saldo_falla() {
        assertThrows(GraphQLException.class,
                () -> service.pagar(1L, Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 150000)), null));
    }

    @Test
    void solicitud_repetida_en_el_evento_falla() {
        PagoProveedorService.SolicitudConLineas s1 = new PagoProveedorService.SolicitudConLineas();
        s1.setSolicitudId(1L); s1.setLineas(Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 50000)));
        PagoProveedorService.SolicitudConLineas s2 = new PagoProveedorService.SolicitudConLineas();
        s2.setSolicitudId(1L); s2.setLineas(Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 50000)));
        assertThrows(GraphQLException.class, () -> service.pagarLoteMixto(Arrays.asList(s1, s2), null));
    }

    @Test
    void linea_con_monto_inconsistente_falla() {
        // monto 40000 × cotiz 1 = 40000, pero montoSolicitud dice 100000 → inconsistente.
        PagoProveedorService.LineaPago l = linea(FuentePago.CAJA_MAYOR, 40000);
        l.setCotizacion(BigDecimal.ONE); l.setMontoSolicitud(BigDecimal.valueOf(100000));
        assertThrows(GraphQLException.class, () -> service.pagar(1L, Collections.singletonList(l), null));
    }

    @Test
    void solicitud_concluida_falla() {
        sp.setEstado(SolicitudPagoEstado.CONCLUIDO);
        assertThrows(GraphQLException.class,
                () -> service.pagar(1L, Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 1)), null));
    }

    // ── Issue #302: obligaciones de RRHH por el camino generico de compras ──

    private PagoProveedorService.SolicitudConLineas conLineas(long solicitudId) {
        PagoProveedorService.SolicitudConLineas s = new PagoProveedorService.SolicitudConLineas();
        s.setSolicitudId(solicitudId);
        s.setLineas(Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 100000)));
        return s;
    }

    @Test
    void listar_pendientes_excluye_obligaciones_rrhh_y_gastos() {
        SolicitudPago compra = new SolicitudPago(); compra.setId(11L);
        compra.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.COMPRA);
        SolicitudPago gasto = new SolicitudPago(); gasto.setId(12L);
        gasto.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO);
        SolicitudPago rrhh = new SolicitudPago(); rrhh.setId(13L);
        rrhh.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH);
        SolicitudPago sinTipo = new SolicitudPago(); sinTipo.setId(14L);
        when(solicitudPagoService.getRepository().findByEstadoIn(any())).thenReturn(Arrays.asList(compra, gasto, rrhh, sinTipo));

        assertEquals(Arrays.asList(compra, sinTipo), service.listarPendientes(null));
    }

    @Test
    void pagar_rechaza_una_obligacion_rrhh_sin_mover_plata() {
        sp.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH);

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.pagar(1L, Collections.singletonList(linea(FuentePago.CAJA_MAYOR, 100000)), null));
        assertTrue(e.getMessage().contains("obligación de pago de RRHH"), e.getMessage());
        verify(tesoreriaService, never()).registrar(any());
    }

    @Test
    void pago_lote_mixto_rechaza_una_obligacion_rrhh_sin_mover_plata() {
        sp.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH);

        assertThrows(GraphQLException.class, () -> service.pagarLoteMixto(Collections.singletonList(conLineas(1L)), null));
        verify(tesoreriaService, never()).registrar(any());
        verify(pagoService, never()).save(any());
    }

    @Test
    void pago_lote_caja_mayor_rechaza_una_obligacion_rrhh_sin_mover_plata() {
        sp.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH);
        PagoProveedorService.PagoLote p = new PagoProveedorService.PagoLote();
        p.setSolicitudId(1L);
        p.setMonto(new BigDecimal("100000"));

        assertThrows(GraphQLException.class, () -> service.pagarLoteCajaMayor(9L, Collections.singletonList(p), null));
        verify(tesoreriaService, never()).registrar(any());
    }

    @Test
    void los_hubs_de_rrhh_pagan_la_obligacion_por_el_metodo_explicito() {
        sp.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH);

        service.pagarLoteMixtoObligacionesRrhh(Collections.singletonList(conLineas(1L)), null);

        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        verify(tesoreriaService).registrar(any());
    }

    @Test
    void un_gasto_se_sigue_pagando_por_el_camino_generico() {
        sp.setTipo(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO);

        service.pagarLoteMixto(Collections.singletonList(conLineas(1L)), null);

        assertEquals(SolicitudPagoEstado.CONCLUIDO, sp.getEstado());
        // La guarda no carga la entidad antes del lock del motor (evita un saldo viejo en pagos concurrentes).
        verify(solicitudPagoService.getRepository()).findTipoById(1L);
        verify(solicitudPagoService.getRepository(), never()).findById(1L);
    }

    @Test
    void un_id_inexistente_da_el_error_de_siempre() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.pagarLoteMixto(Collections.singletonList(conLineas(99L)), null));
        assertTrue(e.getMessage().contains("no encontrada"), e.getMessage());
    }

    // ── Anulación por evento ──

    @Test
    void anular_sin_acceso_a_la_caja_del_pago_responde_el_permiso_antes_de_mirar_el_estado() {
        // Pago ya anulado: todos sus detalles lo estan, y la caja igual se valida primero.
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);
        com.franco.dev.domain.operaciones.Pago anulado = new com.franco.dev.domain.operaciones.Pago();
        anulado.setId(501L);
        anulado.setEstado(com.franco.dev.domain.operaciones.enums.PagoEstado.CANCELADO);
        when(pagoRepo.lockById(501L)).thenReturn(Optional.of(anulado));
        com.franco.dev.domain.financiero.PagoSolicitudDetalle d = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        d.setAnulado(true);
        d.setCajaVirtualId(4L);
        d.setMovimientoCajaVirtualId(70L);
        when(detalleRepo.findByPagoIdOrderByCreadoEnAsc(501L)).thenReturn(java.util.Collections.singletonList(d));
        doThrow(new GraphQLException("No tenes permiso para mover plata en esta caja.")).when(seguridad).requireEscrituraCaja(4L);

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anularPagoCpp(501L, "X", null));

        assertTrue(e.getMessage().contains("No tenes permiso"), e.getMessage());
        verify(pagoRepo, never()).findEstadoById(501L);
        verify(tesoreriaService, never()).revertir(any(), any(), any());
    }

    @Test
    void anular_toma_el_pago_con_lock_y_un_pago_ya_anulado_no_toca_el_ledger() {
        // Un pago se anula desde su fila de caja y desde su fila de banco: la segunda anulacion
        // espera el lock, ve CANCELADO y corta antes de revertir nada.
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);
        com.franco.dev.domain.operaciones.Pago anulado = new com.franco.dev.domain.operaciones.Pago();
        anulado.setId(500L);
        anulado.setEstado(com.franco.dev.domain.operaciones.enums.PagoEstado.CANCELADO);
        when(pagoRepo.lockById(500L)).thenReturn(Optional.of(anulado));

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anularPagoCpp(500L, "X", null));

        assertTrue(e.getMessage().contains("ya está anulado"), e.getMessage());
        verify(pagoRepo).lockById(500L);
        verify(pagoService, never()).findById(anyLong());
        verify(tesoreriaService, never()).revertir(any(), any(), any());
        verify(bancoLedgerService, never()).revertir(any(), any(), any());
        verify(chequeGestionService, never()).anularPorPago(anyLong(), any(), any(), any());
    }

    @Test
    void anular_un_pago_mas_viejo_que_el_limite_se_rechaza_por_la_fecha_del_pago_antes_de_tocar_nada() {
        // Issue #370. Se mide el pago y no sus movimientos: el debito de un cheque nace al cobrarlo, y un
        // pago viejo con un cheque cobrado hace poco tendria ese movimiento dentro del limite.
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);
        com.franco.dev.domain.operaciones.Pago viejo = new com.franco.dev.domain.operaciones.Pago();
        viejo.setId(501L);
        viejo.setEstado(com.franco.dev.domain.operaciones.enums.PagoEstado.CONCLUIDO);
        java.time.LocalDateTime fecha = java.time.LocalDateTime.now().minusDays(40);
        viejo.setCreadoEn(fecha);
        when(pagoRepo.lockById(501L)).thenReturn(Optional.of(viejo));
        org.mockito.Mockito.doThrow(new GraphQLException("TOPE")).when(tesoreriaService)
                .requireDentroDelLimiteDeAnulacion(org.mockito.ArgumentMatchers.eq(fecha),
                        org.mockito.ArgumentMatchers.eq("El pago #501"));

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anularPagoCpp(501L, "X", null));

        assertEquals("TOPE", e.getMessage());
        verify(tesoreriaService, never()).revertir(any(), any(), any());
        verify(bancoLedgerService, never()).revertir(any(), any(), any());
        verify(chequeGestionService, never()).anularPorPago(anyLong(), any(), any(), any());
        verify(pagoService, never()).save(any());
    }

    @Test
    void anular_no_confia_en_el_estado_de_un_pago_que_ya_estaba_cargado() {
        // Anular desde RRHH carga el pago antes de pedir el lock: lockById devuelve esa instancia,
        // que sigue diciendo CONCLUIDO aunque otra transaccion lo haya anulado mientras se esperaba.
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);
        com.franco.dev.domain.operaciones.Pago viejo = new com.franco.dev.domain.operaciones.Pago();
        viejo.setId(500L);
        viejo.setEstado(com.franco.dev.domain.operaciones.enums.PagoEstado.CONCLUIDO);
        when(pagoRepo.lockById(500L)).thenReturn(Optional.of(viejo));
        when(pagoRepo.findEstadoById(500L))
                .thenReturn(Optional.of(com.franco.dev.domain.operaciones.enums.PagoEstado.CANCELADO));

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anularPagoCpp(500L, "X", null));

        assertTrue(e.getMessage().contains("ya está anulado"), e.getMessage());
        verify(tesoreriaService, never()).revertir(any(), any(), any());
        verify(bancoLedgerService, never()).revertir(any(), any(), any());
    }

    // ── Motivo de la lista para los cheques del pago (#807) ──

    @Test
    void anular_con_motivo_otro_sin_observacion_se_rechaza_antes_de_tomar_el_pago() {
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anularPagoCpp(500L, "X",
                new com.franco.dev.graphql.financiero.input.AnulacionChequeInput(
                        com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.OTRO, "  "), null));

        assertTrue(e.getMessage().contains("Otro"), e.getMessage());
        verify(pagoRepo, never()).lockById(anyLong());
    }

    @Test
    void anular_un_pago_con_cheque_le_pasa_el_motivo_de_la_lista_al_cheque() {
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);
        com.franco.dev.domain.operaciones.Pago pago = new com.franco.dev.domain.operaciones.Pago();
        pago.setId(600L);
        pago.setEstado(com.franco.dev.domain.operaciones.enums.PagoEstado.CONCLUIDO);
        pago.setCreadoEn(java.time.LocalDateTime.now());
        when(pagoRepo.lockById(600L)).thenReturn(Optional.of(pago));
        when(pagoRepo.findEstadoById(600L)).thenReturn(Optional.of(com.franco.dev.domain.operaciones.enums.PagoEstado.CONCLUIDO));
        com.franco.dev.domain.financiero.PagoSolicitudDetalle d = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        d.setPagoId(600L);
        d.setChequeId(9L);
        d.setSolicitudPagoId(3L);
        d.setMonto(new java.math.BigDecimal("1000"));
        when(detalleRepo.findByPagoIdOrderByCreadoEnAsc(600L)).thenReturn(java.util.Collections.singletonList(d));
        com.franco.dev.graphql.financiero.input.AnulacionChequeInput motivo =
                new com.franco.dev.graphql.financiero.input.AnulacionChequeInput(
                        com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.EFECTIVIZACION, null);

        try { service.anularPagoCpp(600L, "X", motivo, null); } catch (RuntimeException ignorado) {
            // Lo que pase después de anular el cheque (reabrir solicitudes) no es lo que mide este test.
        }

        verify(chequeGestionService).anularPorPago(org.mockito.ArgumentMatchers.eq(9L), any(),
                org.mockito.ArgumentMatchers.same(motivo), any());
    }

    // ── Idempotencia del pago mixto (issue #376) ──

    private PagoProveedorService.SolicitudConLineas parcial(double monto) {
        PagoProveedorService.SolicitudConLineas s = new PagoProveedorService.SolicitudConLineas();
        s.setSolicitudId(1L);
        s.setLineas(Collections.singletonList(linea(FuentePago.CAJA_MAYOR, monto)));
        return s;
    }

    /** La clave ya esta registrada con el pago #500: la idempotencia no corre la accion, carga lo ya creado. */
    private void claveYaUsadaPorElPago(com.franco.dev.domain.operaciones.enums.PagoEstado estado) {
        com.franco.dev.domain.operaciones.Pago existente = new com.franco.dev.domain.operaciones.Pago();
        existente.setId(500L);
        existente.setEstado(estado);
        com.franco.dev.repository.operaciones.PagoRepository pagoRepo =
                mock(com.franco.dev.repository.operaciones.PagoRepository.class);
        when(pagoService.getRepository()).thenReturn(pagoRepo);
        when(pagoRepo.findById(500L)).thenReturn(Optional.of(existente));
        // doAnswer y no when(...): al re-stubear, when invocaria la respuesta por defecto con argumentos nulos.
        doAnswer(inv -> inv.<java.util.function.Function<Long, Object>>getArgument(6).apply(500L))
                .when(idempotenciaService).ejecutar(eq("clave-1"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void pago_parcial_repetido_con_la_misma_clave_devuelve_el_pago_original_sin_mover_plata() {
        claveYaUsadaPorElPago(com.franco.dev.domain.operaciones.enums.PagoEstado.CONCLUIDO);

        com.franco.dev.domain.operaciones.Pago r =
                service.pagarLoteMixto(Collections.singletonList(parcial(40000)), null, "clave-1");

        assertEquals(500L, r.getId());
        verify(tesoreriaService, never()).registrar(any());
        verify(bancoLedgerService, never()).registrar(anyLong(), any(), any(), any(), any(), any(), any());
        verify(chequeGestionService, never()).emitir(any(), any());
        verify(solicitudPagoService.getRepository(), never()).lockById(anyLong());
        assertEquals(0, sp.getMontoPagado().signum());
    }

    @Test
    void pago_repetido_de_un_evento_ya_anulado_se_rechaza_y_no_se_vuelve_a_ejecutar() {
        claveYaUsadaPorElPago(com.franco.dev.domain.operaciones.enums.PagoEstado.CANCELADO);

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.pagarLoteMixto(Collections.singletonList(parcial(40000)), null, "clave-1"));

        assertTrue(e.getMessage().contains("#500") && e.getMessage().contains("anulado"), e.getMessage());
        verify(tesoreriaService, never()).registrar(any());
    }

    @Test
    void pago_con_clave_nueva_se_procesa_bajo_la_operacion_del_pago_mixto() {
        service.pagarLoteMixto(Collections.singletonList(parcial(40000)), null, "clave-2");

        verify(idempotenciaService).ejecutar(eq("clave-2"), eq(PagoProveedorService.OPERACION_PAGAR_MIXTO),
                eq(PagoProveedorService.huellaDe(Collections.singletonList(parcial(40000)))),
                isNull(), any(), any(), any());
        verify(tesoreriaService).registrar(any());
        assertEquals(SolicitudPagoEstado.PARCIAL, sp.getEstado());
    }

    @Test
    void la_guarda_de_rrhh_corre_dentro_de_la_operacion_idempotente() {
        // Con la clave ya usada no se evalua nada del pedido: ni siquiera el tipo de la solicitud.
        claveYaUsadaPorElPago(com.franco.dev.domain.operaciones.enums.PagoEstado.CONCLUIDO);
        service.pagarLoteMixto(Collections.singletonList(parcial(40000)), null, "clave-1");
        verify(solicitudPagoService.getRepository(), never()).findTipoById(anyLong());
    }

    @Test
    void la_huella_no_cambia_si_el_cliente_rearma_el_mismo_pedido() {
        PagoProveedorService.LineaPago a = linea(FuentePago.CHEQUE, 40000);
        a.setChequeraId(3L);
        a.setFechaEmision(java.time.LocalDateTime.of(2026, 10, 8, 9, 0, 1));
        a.setFechaPago(java.time.LocalDateTime.of(2026, 11, 8, 0, 0));
        a.setDescuento(false); a.setAumento(false);
        PagoProveedorService.LineaPago b = linea(FuentePago.CHEQUE, 40000);
        b.setMonto(new BigDecimal("40000.00"));
        b.setChequeraId(3L);
        b.setFechaEmision(java.time.LocalDateTime.of(2026, 10, 8, 9, 0, 47));   // «ahora», otra vez
        b.setFechaPago(java.time.LocalDateTime.of(2026, 11, 8, 13, 30));
        b.setNominal(true);                                                       // el default, explicito
        PagoProveedorService.SolicitudConLineas sa = new PagoProveedorService.SolicitudConLineas();
        sa.setSolicitudId(1L); sa.setLineas(Collections.singletonList(a));
        PagoProveedorService.SolicitudConLineas sb = new PagoProveedorService.SolicitudConLineas();
        sb.setSolicitudId(1L); sb.setLineas(Collections.singletonList(b));

        assertEquals(PagoProveedorService.huellaDe(Collections.singletonList(sa)),
                PagoProveedorService.huellaDe(Collections.singletonList(sb)));
    }

    @Test
    void la_huella_cambia_con_el_monto_la_fuente_o_la_solicitud() {
        String base = PagoProveedorService.huellaDe(Collections.singletonList(parcial(40000)));
        assertNotEquals(base, PagoProveedorService.huellaDe(Collections.singletonList(parcial(40001))));

        PagoProveedorService.SolicitudConLineas otraFuente = parcial(40000);
        otraFuente.getLineas().get(0).setFuente(FuentePago.CUENTA_BANCARIA);
        assertNotEquals(base, PagoProveedorService.huellaDe(Collections.singletonList(otraFuente)));

        PagoProveedorService.SolicitudConLineas otraSolicitud = parcial(40000);
        otraSolicitud.setSolicitudId(2L);
        assertNotEquals(base, PagoProveedorService.huellaDe(Collections.singletonList(otraSolicitud)));
    }

    private PagoProveedorService.SolicitudConLineas conCheques(Long refA, Long refB, Long refC) {
        PagoProveedorService.SolicitudConLineas s = new PagoProveedorService.SolicitudConLineas();
        s.setSolicitudId(1L);
        java.util.List<PagoProveedorService.LineaPago> ls = new java.util.ArrayList<>();
        for (Long ref : Arrays.asList(refA, refB, refC)) {
            PagoProveedorService.LineaPago l = linea(FuentePago.CHEQUE, 10000);
            l.setChequeraId(3L); l.setChequeRef(ref);
            ls.add(l);
        }
        s.setLineas(ls);
        return s;
    }

    @Test
    void la_huella_cuenta_como_se_agrupan_los_cheques_y_no_el_numero_de_chequeRef() {
        // El contador de chequeRef del cliente sigue avanzando si el pago se rearma: 1,1,2 pasa a ser 5,5,6.
        assertEquals(PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 1L, 2L))),
                PagoProveedorService.huellaDe(Collections.singletonList(conCheques(5L, 5L, 6L))));
        // Otro agrupamiento es otro pedido: (20.000 + 10.000) no es (10.000 + 20.000) ni tres cheques.
        assertNotEquals(PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 1L, 2L))),
                PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 2L, 2L))));
        assertNotEquals(PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 1L, 2L))),
                PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 2L, 3L))));
        // Sin chequeRef cada linea es un cheque aparte: no es lo mismo que un solo cheque en tres partes.
        assertEquals(PagoProveedorService.huellaDe(Collections.singletonList(conCheques(null, null, null))),
                PagoProveedorService.huellaDe(Collections.singletonList(conCheques(null, null, null))));
        assertNotEquals(PagoProveedorService.huellaDe(Collections.singletonList(conCheques(null, null, null))),
                PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 1L, 1L))));
    }

    @Test
    void la_huella_cambia_con_la_chequera_el_tipo_o_el_dia_de_pago_del_cheque() {
        String base = PagoProveedorService.huellaDe(Collections.singletonList(conCheques(1L, 1L, 2L)));

        PagoProveedorService.SolicitudConLineas otraChequera = conCheques(1L, 1L, 2L);
        otraChequera.getLineas().get(2).setChequeraId(4L);
        assertNotEquals(base, PagoProveedorService.huellaDe(Collections.singletonList(otraChequera)));

        PagoProveedorService.SolicitudConLineas diferido = conCheques(1L, 1L, 2L);
        diferido.getLineas().get(2).setDiferido(true);
        assertNotEquals(base, PagoProveedorService.huellaDe(Collections.singletonList(diferido)));

        PagoProveedorService.SolicitudConLineas otroDia = conCheques(1L, 1L, 2L);
        otroDia.getLineas().get(2).setFechaPago(java.time.LocalDateTime.of(2026, 11, 9, 0, 0));
        assertNotEquals(base, PagoProveedorService.huellaDe(Collections.singletonList(otroDia)));
    }
}
