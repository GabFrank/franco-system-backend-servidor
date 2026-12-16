package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.domain.financiero.Chequera;
import com.franco.dev.domain.financiero.CuentaBancaria;
import com.franco.dev.domain.financiero.enums.EstadoCheque;
import com.franco.dev.domain.financiero.enums.EstadoChequera;
import com.franco.dev.domain.financiero.enums.MovimientoBancarioTipo;
import com.franco.dev.service.financiero.ChequeService;
import com.franco.dev.service.financiero.ChequeraService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Cheques (F7): contado debita y queda cobrado; diferido reserva; cobro/anulación. */
class ChequeGestionServiceTest {

    private ChequeService chequeService;
    private ChequeraService chequeraService;
    private com.franco.dev.repository.financiero.ChequeRepository chequeRepository;
    private com.franco.dev.repository.financiero.ChequeraRepository chequeraRepository;
    private BancoLedgerService bancoLedgerService;
    private IdempotenciaService idempotenciaService;
    private ChequeGestionService service;

    private Chequera chequera;
    private CuentaBancaria cuenta;

    @BeforeEach
    void setUp() {
        chequeService = mock(ChequeService.class);
        chequeraService = mock(ChequeraService.class);
        chequeRepository = mock(com.franco.dev.repository.financiero.ChequeRepository.class);
        chequeraRepository = mock(com.franco.dev.repository.financiero.ChequeraRepository.class);
        com.franco.dev.repository.financiero.MovimientoBancarioRepository movBancarioRepo =
                mock(com.franco.dev.repository.financiero.MovimientoBancarioRepository.class);
        bancoLedgerService = mock(BancoLedgerService.class);
        // El refresh trae lo que hay en la base; por defecto, lo mismo que la instancia cargada.
        entityManager = mock(javax.persistence.EntityManager.class);
        doAnswer(i -> { if (enLaBase != null) enLaBase.accept(i.getArgument(0)); return null; }).when(entityManager).refresh(any());
        // Por defecto la clave es nueva (o no hay): la idempotencia deja correr la operacion.
        idempotenciaService = mock(IdempotenciaService.class);
        when(idempotenciaService.ejecutar(any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> inv.<java.util.function.Supplier<Object>>getArgument(4).get());
        inutilizadoRepository = mock(com.franco.dev.repository.financiero.ChequeraNumeroInutilizadoRepository.class);
        when(inutilizadoRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        pagoDetalleRepository = mock(com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository.class);
        configuracionSistema = mock(com.franco.dev.service.empresarial.ConfiguracionSistemaService.class);
        when(configuracionSistema.valor(any())).thenReturn(Optional.empty());
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(any())).thenReturn(Optional.empty());
        service = new ChequeGestionService(chequeService, chequeraService, chequeRepository, chequeraRepository,
                movBancarioRepo, bancoLedgerService, idempotenciaService, entityManager, pagoDetalleRepository,
                configuracionSistema, inutilizadoRepository);

        cuenta = new CuentaBancaria(); cuenta.setId(4L);
        chequera = new Chequera(); chequera.setId(1L); chequera.setSiguienteNumero(100L);
        chequera.setRangoHasta(105.0); chequera.setEstado(EstadoChequera.ACTIVA); chequera.setCuentaBancaria(cuenta);

        when(chequeraRepository.lockById(1L)).thenReturn(Optional.of(chequera));
        when(chequeraService.save(any())).thenAnswer(i -> i.getArgument(0));
        when(chequeService.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private javax.persistence.EntityManager entityManager;
    private com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository pagoDetalleRepository;
    private com.franco.dev.repository.financiero.ChequeraNumeroInutilizadoRepository inutilizadoRepository;
    private com.franco.dev.service.empresarial.ConfiguracionSistemaService configuracionSistema;
    /** Lo que el refresh le pone a la chequera: simula lo que otra transacción dejó en la base. */
    private java.util.function.Consumer<Object> enLaBase;

    private Cheque nuevo(boolean diferido) {
        Cheque c = new Cheque();
        c.setChequera(chequera); c.setTotal(500000.0); c.setDiferido(diferido);
        if (diferido) c.setFechaPago(java.time.LocalDateTime.now().plusDays(30));
        return c;
    }

    @Test
    void emitir_contado_debita_y_queda_cobrado() {
        Cheque c = service.emitir(nuevo(false), null);
        assertEquals(EstadoCheque.COBRADO, c.getEstado());
        assertNotNull(c.getFechaCobro());
        verify(bancoLedgerService).registrar(eq(4L), eq(MovimientoBancarioTipo.SALIDA_MANUAL), any(), any(), any(), any(), any());
        assertEquals(101L, chequera.getSiguienteNumero());
    }

    @Test
    void emitir_diferido_reserva_saldo() {
        Cheque c = service.emitir(nuevo(true), null);
        assertEquals(EstadoCheque.DIFERIDO, c.getEstado());
        verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0")));
        verify(bancoLedgerService, never()).registrar(anyLong(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void cobrar_diferido_debita_y_libera_reserva() {
        Cheque c = nuevo(true); c.setId(9L); c.setEstado(EstadoCheque.DIFERIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));

        Cheque r = service.cobrar(9L, null);
        assertEquals(EstadoCheque.COBRADO, r.getEstado());
        verify(bancoLedgerService).registrar(eq(4L), eq(MovimientoBancarioTipo.SALIDA_MANUAL), any(), any(), any(), any(), any());
        verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0").negate()));
    }

    @Test
    void anular_cobrado_falla() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.COBRADO);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        assertThrows(GraphQLException.class, () -> service.anular(9L, "x", null));
    }

    @Test
    void emitir_ultimo_numero_agota_chequera() {
        chequera.setSiguienteNumero(105L);
        service.emitir(nuevo(false), null);
        assertEquals(EstadoChequera.AGOTADA, chequera.getEstado());
    }

    // ── Idempotencia de la emision (issue #376) ──

    /** La clave ya esta registrada con el cheque #77: la idempotencia no corre la accion, carga lo ya emitido. */
    private void claveYaUsadaPorElCheque(EstadoCheque estado) {
        Cheque existente = new Cheque();
        existente.setId(77L);
        existente.setEstado(estado);
        when(chequeRepository.findById(77L)).thenReturn(Optional.of(existente));
        // doAnswer y no when(...): al re-stubear, when invocaria la respuesta por defecto con argumentos nulos.
        doAnswer(inv -> inv.<java.util.function.Function<Long, Object>>getArgument(6).apply(77L))
                .when(idempotenciaService).ejecutar(eq("clave-1"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void emitir_repetido_con_la_misma_clave_devuelve_el_cheque_original_sin_emitir_otro() {
        claveYaUsadaPorElCheque(EstadoCheque.COBRADO);

        Cheque c = service.emitir(nuevo(false), null, "clave-1");

        assertEquals(77L, c.getId());
        assertEquals(100L, chequera.getSiguienteNumero());   // el correlativo no avanza
        verify(chequeraRepository, never()).lockById(anyLong());
        verify(bancoLedgerService, never()).registrar(anyLong(), any(), any(), any(), any(), any(), any());
        verify(bancoLedgerService, never()).ajustarReservado(anyLong(), any());
        verify(chequeService, never()).save(any());
    }

    @Test
    void emitir_repetido_de_un_cheque_ya_anulado_se_rechaza_y_no_emite_otro() {
        claveYaUsadaPorElCheque(EstadoCheque.ANULADO);

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.emitir(nuevo(true), null, "clave-1"));

        assertTrue(e.getMessage().contains("anulado"), e.getMessage());
        assertEquals(100L, chequera.getSiguienteNumero());
        verify(bancoLedgerService, never()).ajustarReservado(anyLong(), any());
    }

    @Test
    void emitir_con_clave_nueva_emite_bajo_la_operacion_de_emision() {
        Cheque c = service.emitir(nuevo(true), null, "clave-2");

        assertEquals(EstadoCheque.DIFERIDO, c.getEstado());
        assertEquals(101L, chequera.getSiguienteNumero());
        verify(idempotenciaService).ejecutar(eq("clave-2"), eq(ChequeGestionService.OPERACION_EMITIR_CHEQUE),
                eq(ChequeGestionService.huellaDe(nuevo(true))), isNull(), any(), any(), any());
    }

    @Test
    void la_huella_de_emision_distingue_monto_y_tipo_y_no_la_hora_de_la_fecha_de_pago() {
        Cheque a = nuevo(true); a.setFechaPago(java.time.LocalDateTime.of(2026, 11, 8, 0, 0));
        Cheque b = nuevo(true); b.setFechaPago(java.time.LocalDateTime.of(2026, 11, 8, 15, 45));
        assertEquals(ChequeGestionService.huellaDe(a), ChequeGestionService.huellaDe(b));

        Cheque otroMonto = nuevo(true); otroMonto.setTotal(500001.0);
        assertNotEquals(ChequeGestionService.huellaDe(nuevo(true)), ChequeGestionService.huellaDe(otroMonto));
        assertNotEquals(ChequeGestionService.huellaDe(nuevo(true)), ChequeGestionService.huellaDe(nuevo(false)));
    }

    // ── La chequera se lee de la base y el cheque se valida en el central (issue #376) ──

    private void rechaza(Cheque c, String texto) {
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.emitir(c, null));
        assertTrue(e.getMessage().contains(texto), e.getMessage());
        verify(bancoLedgerService, never()).registrar(anyLong(), any(), any(), any(), any(), any(), any());
        verify(bancoLedgerService, never()).ajustarReservado(anyLong(), any());
        verify(chequeService, never()).save(any());
    }

    @Test
    void el_numero_sale_de_la_base_y_no_de_la_chequera_que_ya_estaba_cargada() {
        // Otra emisión commiteó el 100 mientras esta esperaba el lock: la instancia cargada todavía dice 100.
        enLaBase = x -> ((Chequera) x).setSiguienteNumero(101L);

        Cheque c = service.emitir(nuevo(false), null);

        assertEquals(101.0, c.getNumero());
        assertEquals(102L, chequera.getSiguienteNumero());
        org.mockito.InOrder orden = inOrder(chequeraRepository, entityManager);
        orden.verify(chequeraRepository).lockById(1L);
        orden.verify(entityManager).refresh(chequera);
    }

    @Test
    void una_chequera_que_otro_agoto_mientras_se_esperaba_ya_no_emite() {
        enLaBase = x -> ((Chequera) x).setEstado(EstadoChequera.AGOTADA);

        rechaza(nuevo(false), "no está activa");
    }

    @Test
    void un_total_nulo_cero_o_negativo_se_rechaza() {
        for (Double total : new Double[]{null, 0.0, -500.0, Double.NaN}) {
            Cheque c = nuevo(false);
            c.setTotal(total);
            rechaza(c, "mayor a cero");
        }
        Cheque conClave = nuevo(false);
        conClave.setTotal(Double.NaN);
        assertThrows(GraphQLException.class, () -> service.emitir(conClave, null, "clave"));
        verify(idempotenciaService, never()).ejecutar(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void un_diferido_sin_fecha_de_pago_o_con_una_anterior_a_su_emision_se_rechaza() {
        Cheque sinFecha = nuevo(true);
        sinFecha.setFechaPago(null);
        rechaza(sinFecha, "requiere fecha de pago");

        Cheque vencido = nuevo(true);
        vencido.setFechaPago(java.time.LocalDateTime.now().minusDays(1));
        rechaza(vencido, "anterior a su emisión");
    }

    @Test
    void un_diferido_registrado_con_fecha_retroactiva_se_mide_contra_su_emision_y_no_contra_hoy() {
        // Un cheque que ya se entregó hace diez días, con pago a los cinco: las dos fechas pasaron.
        Cheque c = nuevo(true);
        c.setFechaEntrega(java.time.LocalDateTime.now().minusDays(10));
        c.setFechaPago(java.time.LocalDateTime.now().minusDays(5));

        assertEquals(EstadoCheque.DIFERIDO, service.emitir(c, null).getEstado());
    }

    @Test
    void un_diferido_con_pago_el_mismo_dia_de_la_emision_pasa_aunque_la_hora_sea_anterior() {
        Cheque c = nuevo(true);
        c.setFechaEntrega(java.time.LocalDate.now().atTime(18, 0));
        c.setFechaPago(java.time.LocalDate.now().atStartOfDay());

        assertEquals(EstadoCheque.DIFERIDO, service.emitir(c, null).getEstado());
    }

    @Test
    void la_cuenta_es_la_de_la_chequera() {
        Cheque sinCuenta = nuevo(false);
        assertSame(cuenta, service.emitir(sinCuenta, null).getCuentaBancaria());

        CuentaBancaria otra = new CuentaBancaria(); otra.setId(9L);
        Cheque deOtra = nuevo(false);
        deOtra.setCuentaBancaria(otra);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.emitir(deOtra, null));
        assertTrue(e.getMessage().contains("no es la de la chequera"), e.getMessage());

        chequera.setCuentaBancaria(null);
        GraphQLException sin = assertThrows(GraphQLException.class, () -> service.emitir(nuevo(false), null));
        assertTrue(sin.getMessage().contains("no tiene una cuenta bancaria"), sin.getMessage());
    }

    @Test
    void la_moneda_del_cheque_tiene_que_ser_la_de_la_cuenta() {
        com.franco.dev.domain.financiero.Moneda gs = new com.franco.dev.domain.financiero.Moneda(); gs.setId(1L);
        com.franco.dev.domain.financiero.Moneda rs = new com.franco.dev.domain.financiero.Moneda(); rs.setId(2L);
        cuenta.setMoneda(gs);

        Cheque enReales = nuevo(false);
        enReales.setMoneda(rs);
        rechaza(enReales, "moneda del cheque");

        Cheque enGuaranies = nuevo(false);
        enGuaranies.setMoneda(gs);
        assertEquals(EstadoCheque.COBRADO, service.emitir(enGuaranies, null).getEstado());
    }

    @Test
    void un_numero_fuera_del_rango_de_la_chequera_no_se_emite() {
        chequera.setRangoDesde(100.0);
        chequera.setSiguienteNumero(106L);   // alguien editó el correlativo por encima del rango
        rechaza(nuevo(false), "no tiene más números (rango 100–105)");

        chequera.setSiguienteNumero(40L);
        rechaza(nuevo(false), "está fuera de su rango (100–105)");
    }

    @Test
    void una_chequera_que_todavia_no_emitio_arranca_en_el_primer_numero_de_su_rango() {
        chequera.setRangoDesde(100.0);
        chequera.setSiguienteNumero(null);

        assertEquals(100.0, service.emitir(nuevo(false), null).getNumero());
    }

    // ── Bloque 5 de la issue #376 ──

    @Test
    void un_cheque_al_dia_queda_con_la_fecha_de_emision_como_fecha_de_pago() {
        Cheque hoy = service.emitir(nuevo(false), null);
        assertNotNull(hoy.getFechaPago());
        assertEquals(java.time.LocalDate.now(), hoy.getFechaPago().toLocalDate());

        Cheque retroactivo = nuevo(false);
        retroactivo.setFechaEntrega(java.time.LocalDateTime.of(2026, 9, 20, 15, 0));
        assertEquals(java.time.LocalDateTime.of(2026, 9, 20, 15, 0), service.emitir(retroactivo, null).getFechaPago());
    }

    @Test
    void un_diferido_conserva_su_fecha_de_pago() {
        Cheque c = nuevo(true);
        java.time.LocalDateTime pago = c.getFechaPago();

        assertEquals(pago, service.emitir(c, null).getFechaPago());
    }

    @Test
    void si_el_numero_ya_existe_en_la_base_el_rechazo_dice_cual_y_de_que_chequera() {
        chequera.setNombre("CHEQUERA A");
        when(chequeService.save(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("x",
                new RuntimeException("ERROR: duplicate key value violates unique constraint \"uq_cheque_chequera_numero\"")));

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.emitir(nuevo(false), null));

        assertTrue(e.getMessage().contains("El número 100 de la chequera CHEQUERA A ya existe"), e.getMessage());
    }

    @Test
    void otra_falla_de_integridad_no_se_disfraza_de_numero_repetido() {
        when(chequeService.save(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("x",
                new RuntimeException("ERROR: null value in column \"total\"")));

        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> service.emitir(nuevo(false), null));
    }

    // ── Cheque al día EMITIDO, detrás de la bandera (issue #601) ──

    private void prenderAlDiaEmitido() {
        when(configuracionSistema.valor(ChequeGestionService.CLAVE_AL_DIA_EMITIDO)).thenReturn(Optional.of("true"));
    }

    @Test
    void con_la_bandera_apagada_el_cheque_al_dia_se_debita_como_siempre() {
        Cheque c = service.emitir(nuevo(false), null);
        assertEquals(EstadoCheque.COBRADO, c.getEstado());
        verify(bancoLedgerService, never()).ajustarReservado(anyLong(), any());
    }

    @Test
    void con_la_bandera_el_cheque_al_dia_queda_emitido_y_reserva_sin_debitar() {
        prenderAlDiaEmitido();
        cuenta.setSaldo(new BigDecimal("1000000"));
        Cheque c = service.emitir(nuevo(false), null);
        assertEquals(EstadoCheque.EMITIDO, c.getEstado());
        verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0")));
        verify(bancoLedgerService, never()).registrar(anyLong(), any(), any(), any(), any(), any(), any());
        assertNull(c.getAvisoFondos());
    }

    @Test
    void emitido_sin_fondos_se_emite_igual_con_aviso() {
        prenderAlDiaEmitido();
        cuenta.setSaldo(new BigDecimal("100"));
        Cheque c = service.emitir(nuevo(false), null);
        assertEquals(EstadoCheque.EMITIDO, c.getEstado());
        assertNotNull(c.getAvisoFondos());
    }

    @Test
    void cobrar_un_emitido_libera_la_reserva_antes_de_debitar_y_enlaza_el_pago() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.EMITIDO); c.setCuentaBancaria(cuenta);
        c.setNumero(1010d);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        com.franco.dev.domain.financiero.MovimientoBancario mov = new com.franco.dev.domain.financiero.MovimientoBancario();
        mov.setId(55L);
        when(bancoLedgerService.registrar(anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(mov);
        com.franco.dev.domain.financiero.PagoSolicitudDetalle d = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(9L)).thenReturn(Optional.of(d));

        Cheque r = service.cobrar(9L, null);

        assertEquals(EstadoCheque.COBRADO, r.getEstado());
        org.mockito.InOrder orden = inOrder(bancoLedgerService);
        orden.verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0").negate()));
        // El número es Double en la entidad: sin longValue la fila del banco decía «Cobro cheque 1010.0».
        orden.verify(bancoLedgerService).registrar(eq(4L), eq(MovimientoBancarioTipo.SALIDA_MANUAL), any(),
                eq("Cobro cheque 1010"), any(), any(), any());
        assertEquals(55L, d.getMovimientoBancarioId(), "la fila del banco sigue diciendo de qué pago es");
    }

    @Test
    void anular_un_emitido_suelto_libera_la_reserva() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.EMITIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        Cheque r = service.anular(9L, "hoja dañada", null);
        assertEquals(EstadoCheque.ANULADO, r.getEstado());
        verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0").negate()));
    }

    @Test
    void anular_un_emitido_por_el_pago_libera_la_reserva_sin_reversa() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.EMITIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        service.anularPorPago(9L, "anulación del pago", null);
        verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0").negate()));
        verify(bancoLedgerService, never()).revertir(any(), any(), any());
    }

    @Test
    void un_cheque_de_un_pago_no_se_anula_suelto() {
        Cheque c = nuevo(true); c.setId(9L); c.setEstado(EstadoCheque.DIFERIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        com.franco.dev.domain.financiero.PagoSolicitudDetalle d = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        d.setPagoId(31L);
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(9L)).thenReturn(Optional.of(d));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anular(9L, "x", null));
        assertTrue(e.getMessage().contains("pago #31"), e.getMessage());
        verify(bancoLedgerService, never()).ajustarReservado(anyLong(), any());
    }

    // ── Motivo de la lista, observación, fecha y usuario (#807) ──

    private static com.franco.dev.graphql.financiero.input.AnulacionChequeInput motivo(
            com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque m, String obs) {
        return new com.franco.dev.graphql.financiero.input.AnulacionChequeInput(m, obs);
    }

    @Test
    void anular_con_motivo_de_la_lista_guarda_tipo_observacion_fecha_y_usuario() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.EMITIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        com.franco.dev.domain.personas.Usuario u = new com.franco.dev.domain.personas.Usuario(); u.setId(77L);

        Cheque r = service.anular(9L, null, motivo(
                com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.MALA_IMPRESION, "  sin tinta "), u);

        assertEquals(EstadoCheque.ANULADO, r.getEstado());
        assertEquals(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.MALA_IMPRESION, r.getMotivoAnulacionTipo());
        assertEquals("sin tinta", r.getObservacionAnulacion());
        assertEquals("MALA IMPRESIÓN - sin tinta", r.getMotivoAnulacion(), "el texto que muestra el desktop viejo");
        assertNotNull(r.getFechaAnulacion());
        assertEquals(77L, r.getUsuarioAnulacion().getId());
    }

    @Test
    void una_observacion_larga_queda_entera_y_el_texto_viejo_se_recorta_a_200() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.EMITIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        String larga = new String(new char[500]).replace('\0', 'X');

        Cheque r = service.anular(9L, null, motivo(
                com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.PROVEEDOR_INCORRECTO, larga), null);

        assertEquals(500, r.getObservacionAnulacion().length());
        assertEquals(200, r.getMotivoAnulacion().length(), "motivo_anulacion es varchar(200)");
        assertTrue(r.getMotivoAnulacion().startsWith("PROVEEDOR INCORRECTO - X"));
    }

    @Test
    void motivo_otro_sin_observacion_se_rechaza_antes_de_tomar_el_cheque() {
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.anular(9L, null,
                motivo(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.OTRO, " "), null));
        assertTrue(e.getMessage().contains("Otro"), e.getMessage());
        verify(chequeRepository, never()).lockById(anyLong());
        verify(bancoLedgerService, never()).ajustarReservado(anyLong(), any());
    }

    @Test
    void un_motivo_sin_valor_se_rechaza() {
        assertThrows(GraphQLException.class, () -> service.anular(9L, null, motivo(null, "x"), null));
        verify(chequeRepository, never()).lockById(anyLong());
    }

    @Test
    void sin_motivo_de_la_lista_queda_como_antes_pero_con_fecha_y_usuario() {
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.EMITIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));

        Cheque r = service.anular(9L, "HOJA DAÑADA", null);

        assertEquals("HOJA DAÑADA", r.getMotivoAnulacion());
        assertNull(r.getMotivoAnulacionTipo());
        assertNotNull(r.getFechaAnulacion());
    }

    @Test
    void anular_por_pago_guarda_el_motivo_de_la_lista() {
        Cheque c = nuevo(true); c.setId(9L); c.setEstado(EstadoCheque.DIFERIDO); c.setCuentaBancaria(cuenta);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));

        Cheque r = service.anularPorPago(9L, "ANULACION LIQUIDACION #3",
                motivo(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.EFECTIVIZACION, null), null);

        assertEquals(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.EFECTIVIZACION, r.getMotivoAnulacionTipo());
        assertEquals("EFECTIVIZACIÓN", r.getMotivoAnulacion());
    }

    @Test
    void un_cheque_ya_anulado_conserva_los_datos_de_su_anulacion() {
        java.time.LocalDateTime antes = java.time.LocalDateTime.now().minusDays(3);
        Cheque c = nuevo(false); c.setId(9L); c.setEstado(EstadoCheque.ANULADO);
        c.setMotivoAnulacionTipo(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.DEVOLUCION);
        c.setFechaAnulacion(antes);
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));

        Cheque r = service.anularPorPago(9L, "otro pago",
                motivo(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.MONTO_INCORRECTO, null), null);

        assertEquals(com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque.DEVOLUCION, r.getMotivoAnulacionTipo());
        assertEquals(antes, r.getFechaAnulacion());
        verify(chequeService, never()).save(any());
    }

    @Test
    void cheques_a_anular_son_los_de_detalles_vivos_que_no_estan_ya_anulados() {
        com.franco.dev.domain.financiero.PagoSolicitudDetalle vivo = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        vivo.setChequeId(1L);
        com.franco.dev.domain.financiero.PagoSolicitudDetalle cobrado = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        cobrado.setChequeId(2L);
        com.franco.dev.domain.financiero.PagoSolicitudDetalle deUnPagoAnulado = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        deUnPagoAnulado.setChequeId(3L); deUnPagoAnulado.setAnulado(true);
        com.franco.dev.domain.financiero.PagoSolicitudDetalle chequeYaAnulado = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        chequeYaAnulado.setChequeId(4L);
        com.franco.dev.domain.financiero.PagoSolicitudDetalle efectivo = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        when(pagoDetalleRepository.findByPagoIdOrderByCreadoEnAsc(600L))
                .thenReturn(java.util.Arrays.asList(vivo, cobrado, deUnPagoAnulado, chequeYaAnulado, efectivo));
        Cheque c1 = nuevo(true); c1.setId(1L); c1.setNumero(12.0); c1.setEstado(EstadoCheque.DIFERIDO);
        Cheque c2 = nuevo(false); c2.setId(2L); c2.setNumero(11.0); c2.setEstado(EstadoCheque.COBRADO);
        Cheque c4 = nuevo(false); c4.setId(4L); c4.setNumero(13.0); c4.setEstado(EstadoCheque.ANULADO);
        when(chequeRepository.findAllById(argThat(ids -> ids != null && new java.util.HashSet<>((java.util.Collection<Long>) ids)
                .equals(new java.util.HashSet<>(java.util.Arrays.asList(1L, 2L, 4L)))))).thenReturn(java.util.Arrays.asList(c1, c2, c4));

        java.util.List<Cheque> r = service.chequesAAnular(java.util.Collections.singletonList(600L));

        assertEquals(java.util.Arrays.asList(2L, 1L), r.stream().map(Cheque::getId).collect(java.util.stream.Collectors.toList()),
                "el cobrado entra (se revierte su débito), por número; el de un pago anulado y el ya anulado no");
    }

    @Test
    void sin_cheques_en_el_pago_no_consulta_cheques() {
        assertTrue(service.chequesAAnular(java.util.Collections.singletonList(601L)).isEmpty());
        verify(chequeRepository, never()).findAllById(any());
    }

    @Test
    void la_fecha_de_emision_siempre_queda() {
        Cheque c = service.emitir(nuevo(true), null);
        assertNotNull(c.getFechaEntrega());
    }

    // ── Emisión en lote ──

    private ChequeGestionService.DatosLote lote() {
        ChequeGestionService.DatosLote d = new ChequeGestionService.DatosLote();
        d.setChequeraId(1L);
        d.setDiferido(true);
        d.setBeneficiario("AGUA SALTO");
        return d;
    }

    private java.util.List<ChequeGestionService.CuotaCheque> cuotas(int n) {
        java.util.List<ChequeGestionService.CuotaCheque> l = new java.util.ArrayList<>();
        for (int i = 1; i <= n; i++) l.add(new ChequeGestionService.CuotaCheque(100000.0, java.time.LocalDateTime.now().plusDays(30L * i)));
        return l;
    }

    @Test
    void el_lote_emite_numeros_seguidos_con_el_mismo_lote() {
        long[] ids = {700};
        when(chequeService.save(any())).thenAnswer(i -> { Cheque c = i.getArgument(0); if (c.getId() == null) c.setId(ids[0]++); return c; });
        java.util.List<Cheque> out = service.emitirLote(lote(), cuotas(3), null, null);
        assertEquals(3, out.size());
        assertEquals(java.util.Arrays.asList(100.0, 101.0, 102.0),
                out.stream().map(Cheque::getNumero).collect(java.util.stream.Collectors.toList()));
        assertTrue(out.stream().allMatch(c -> Long.valueOf(700L).equals(c.getLoteId())), "todos llevan el id del primero");
        assertTrue(out.stream().allMatch(c -> "AGUA SALTO".equals(c.getBeneficiario())));
    }

    @Test
    void el_lote_sin_hojas_para_todos_no_emite_ninguno() {
        // Rango hasta 105 desde el 100: 6 hojas.
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.emitirLote(lote(), cuotas(7), null, null));
        assertTrue(e.getMessage().contains("6 hoja"), e.getMessage());
        verify(chequeService, never()).save(any());
    }

    @Test
    void el_lote_se_emite_bajo_su_propia_operacion_de_idempotencia() {
        service.emitirLote(lote(), cuotas(1), null, "clave-1");
        verify(idempotenciaService).ejecutar(eq("clave-1"), eq(ChequeGestionService.OPERACION_EMITIR_CHEQUES), any(), any(),
                any(), any(), any());
    }

    // ── Inutilizar números (issue #603) ──

    private static final com.franco.dev.domain.financiero.enums.AccionChequeInutilizado NINGUNA =
            com.franco.dev.domain.financiero.enums.AccionChequeInutilizado.NINGUNA;
    private static final com.franco.dev.domain.financiero.enums.AccionChequeInutilizado ANULADO =
            com.franco.dev.domain.financiero.enums.AccionChequeInutilizado.ANULADO;
    private static final com.franco.dev.domain.financiero.enums.AccionChequeInutilizado RENUMERADO =
            com.franco.dev.domain.financiero.enums.AccionChequeInutilizado.RENUMERADO;

    private void inutilizados(Long... numeros) {
        when(inutilizadoRepository.numerosVigentesDesde(eq(1L), anyLong())).thenReturn(java.util.Arrays.asList(numeros));
    }

    @Test
    void la_emision_saltea_los_inutilizados_seguidos() {
        inutilizados(100L, 101L);
        Cheque c = service.emitir(nuevo(true), null);
        assertEquals(102.0, c.getNumero());
        assertEquals(103L, chequera.getSiguienteNumero());
    }

    @Test
    void proximos_libres_saltea_inutilizados_y_numeros_con_cheque() {
        inutilizados(101L);
        when(chequeRepository.numerosDesde(eq(1L), anyDouble())).thenReturn(java.util.Collections.singletonList(103.0));
        assertEquals(java.util.Arrays.asList(100L, 102L, 104L), service.proximosLibres(chequera, 3));
        assertEquals(4, service.hojasLibres(chequera), "100..105 son 6; menos 101 y 103 quedan 4");
    }

    @Test
    void inutilizar_el_ultimo_libre_agota_la_chequera_y_revertir_la_reactiva() {
        chequera.setSiguienteNumero(105L);
        // Lo que la base devuelve una vez guardada la inutilización (el repositorio es un mock).
        inutilizados(105L);
        service.inutilizar(1L, 105L, "hoja dañada", null, null, null);
        assertEquals(EstadoChequera.AGOTADA, chequera.getEstado());

        com.franco.dev.domain.financiero.ChequeraNumeroInutilizado i = new com.franco.dev.domain.financiero.ChequeraNumeroInutilizado();
        i.setId(5L); i.setChequera(chequera); i.setNumero(105L);
        when(inutilizadoRepository.findById(5L)).thenReturn(Optional.of(i));
        inutilizados();
        service.revertirInutilizacion(5L, null);
        assertNotNull(i.getRevertidoEn());
        assertEquals(EstadoChequera.ACTIVA, chequera.getEstado());
    }

    @Test
    void sin_motivo_o_fuera_del_rango_se_rechaza() {
        assertThrows(GraphQLException.class, () -> service.inutilizar(1L, 101L, "  ", null, null, null));
        assertThrows(GraphQLException.class, () -> service.inutilizar(1L, 106L, "x", null, null, null));
    }

    private Cheque chequeConNumero(long numero, EstadoCheque estado) {
        Cheque c = nuevo(estado == EstadoCheque.DIFERIDO); c.setId(9L); c.setNumero((double) numero); c.setEstado(estado);
        c.setCuentaBancaria(cuenta);
        when(chequeRepository.ocupantesDelNumero(1L, (double) numero)).thenReturn(java.util.Collections.singletonList(c));
        when(chequeRepository.lockById(9L)).thenReturn(Optional.of(c));
        return c;
    }

    @Test
    void un_numero_con_cheque_exige_que_hacer_con_el() {
        chequeConNumero(98, EstadoCheque.DIFERIDO);
        chequera.setRangoDesde(90.0);
        assertThrows(GraphQLException.class, () -> service.inutilizar(1L, 98L, "x", NINGUNA, null, null));
    }

    @Test
    void anular_el_cheque_diferido_libera_la_reserva() {
        chequera.setRangoDesde(90.0);
        Cheque c = chequeConNumero(98, EstadoCheque.DIFERIDO);
        com.franco.dev.domain.financiero.ChequeraNumeroInutilizado i = service.inutilizar(1L, 98L, "mal llenado", ANULADO, null, null);
        assertEquals(EstadoCheque.ANULADO, c.getEstado());
        assertEquals(ANULADO, i.getAccionCheque());
        verify(bancoLedgerService).ajustarReservado(eq(4L), eq(new BigDecimal("500000.0").negate()));
    }

    @Test
    void anular_el_cheque_cobrado_revierte_su_debito() {
        chequera.setRangoDesde(90.0);
        Cheque c = chequeConNumero(98, EstadoCheque.COBRADO);
        c.setMovimientoBancarioId(77L);
        service.inutilizar(1L, 98L, "hoja perdida", ANULADO, null, null);
        assertEquals(EstadoCheque.ANULADO, c.getEstado());
    }

    @Test
    void el_cheque_de_un_pago_no_se_anula_al_inutilizar() {
        chequera.setRangoDesde(90.0);
        chequeConNumero(98, EstadoCheque.DIFERIDO);
        com.franco.dev.domain.financiero.PagoSolicitudDetalle d = new com.franco.dev.domain.financiero.PagoSolicitudDetalle();
        d.setPagoId(31L);
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(9L)).thenReturn(Optional.of(d));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.inutilizar(1L, 98L, "x", ANULADO, null, null));
        assertTrue(e.getMessage().contains("pago #31"), e.getMessage());
    }

    @Test
    void renumerar_a_un_numero_ocupado_se_rechaza_y_a_uno_libre_mueve_el_cheque() {
        chequera.setRangoDesde(90.0);
        Cheque c = chequeConNumero(98, EstadoCheque.DIFERIDO);
        when(chequeRepository.ocupantesDelNumero(1L, 99.0)).thenReturn(java.util.Collections.singletonList(new Cheque()));
        assertThrows(GraphQLException.class, () -> service.inutilizar(1L, 98L, "x", RENUMERADO, 99L, null));
        service.inutilizar(1L, 98L, "hoja rota", RENUMERADO, 100L, null);
        assertEquals(100.0, c.getNumero());
    }

    @Test
    void el_cheque_sin_moneda_toma_la_de_la_cuenta_de_la_chequera() {
        com.franco.dev.domain.financiero.Moneda gs = new com.franco.dev.domain.financiero.Moneda(); gs.setId(1L);
        cuenta.setMoneda(gs);
        java.util.List<Cheque> out = service.emitirLote(lote(), cuotas(2), null, null);
        assertTrue(out.stream().allMatch(c -> c.getMoneda() == gs), "los cheques del lote llevan la moneda de la cuenta");
    }
}
