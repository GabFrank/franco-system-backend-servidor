package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.domain.financiero.ChequeEdicion;
import com.franco.dev.domain.financiero.Chequera;
import com.franco.dev.domain.financiero.CuentaBancaria;
import com.franco.dev.domain.financiero.PagoSolicitudDetalle;
import com.franco.dev.domain.financiero.enums.ConflictoNumeroCheque;
import com.franco.dev.domain.financiero.enums.EstadoCheque;
import com.franco.dev.domain.financiero.enums.EstadoChequera;
import com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque;
import com.franco.dev.graphql.financiero.input.AnulacionChequeInput;
import com.franco.dev.graphql.financiero.input.EdicionChequeInput;
import com.franco.dev.repository.financiero.*;
import com.franco.dev.repository.personas.ProveedorRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Editar un cheque (issue #786) y liberar el número al anular con la hoja sin usar. */
class ChequeEdicionServiceTest {

    private ChequeRepository chequeRepository;
    private ChequeraRepository chequeraRepository;
    private ChequeraNumeroInutilizadoRepository inutilizadoRepository;
    private PagoSolicitudDetalleRepository pagoDetalleRepository;
    private ChequeEdicionRepository edicionRepository;
    private BancoLedgerService bancoLedgerService;
    private ChequeGestionService gestion;
    private ChequeEdicionService service;

    private Chequera chequera;
    private CuentaBancaria cuenta;
    /** Los cheques «en la base»: los que ocupan un número salen de acá. */
    private final List<Cheque> cheques = new ArrayList<>();

    @BeforeEach
    void setUp() {
        chequeRepository = mock(ChequeRepository.class);
        chequeraRepository = mock(ChequeraRepository.class);
        inutilizadoRepository = mock(ChequeraNumeroInutilizadoRepository.class);
        pagoDetalleRepository = mock(PagoSolicitudDetalleRepository.class);
        edicionRepository = mock(ChequeEdicionRepository.class);
        bancoLedgerService = mock(BancoLedgerService.class);
        ChequeService chequeService = mock(ChequeService.class);
        ChequeraService chequeraService = mock(ChequeraService.class);
        javax.persistence.EntityManager em = mock(javax.persistence.EntityManager.class);
        com.franco.dev.service.empresarial.ConfiguracionSistemaService conf = mock(com.franco.dev.service.empresarial.ConfiguracionSistemaService.class);
        when(conf.valor(any())).thenReturn(Optional.empty());
        when(chequeService.save(any())).thenAnswer(i -> i.getArgument(0));
        when(chequeraService.save(any())).thenAnswer(i -> i.getArgument(0));
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(any())).thenReturn(Optional.empty());
        when(inutilizadoRepository.findFirstByChequeraIdAndNumeroAndRevertidoEnIsNull(any(), any())).thenReturn(Optional.empty());
        when(inutilizadoRepository.numerosVigentesDesde(any(), any())).thenReturn(Collections.emptyList());
        when(chequeRepository.ocupantesDelNumero(eq(1L), anyDouble())).thenAnswer(i -> {
            double n = i.getArgument(1);
            List<Cheque> out = new ArrayList<>();
            for (Cheque c : cheques) {
                if (c.getNumero() != null && c.getNumero() == n && !Boolean.TRUE.equals(c.getNumeroLiberado())) out.add(c);
            }
            return out;
        });
        when(chequeRepository.numerosDesde(eq(1L), anyDouble())).thenAnswer(i -> {
            double desde = i.getArgument(1);
            List<Double> out = new ArrayList<>();
            for (Cheque c : cheques) {
                if (c.getNumero() != null && c.getNumero() >= desde && !Boolean.TRUE.equals(c.getNumeroLiberado())) out.add(c.getNumero());
            }
            return out;
        });

        gestion = new ChequeGestionService(chequeService, chequeraService, chequeRepository, chequeraRepository,
                mock(MovimientoBancarioRepository.class), bancoLedgerService, mock(IdempotenciaService.class), em,
                pagoDetalleRepository, conf, inutilizadoRepository);
        service = new ChequeEdicionService(chequeRepository, chequeraRepository, inutilizadoRepository, pagoDetalleRepository,
                edicionRepository, mock(ProveedorRepository.class), gestion, chequeService, chequeraService,
                bancoLedgerService, em);

        cuenta = new CuentaBancaria(); cuenta.setId(4L);
        chequera = new Chequera(); chequera.setId(1L);
        chequera.setRangoDesde(100.0); chequera.setRangoHasta(110.0);
        chequera.setSiguienteNumero(105L); chequera.setEstado(EstadoChequera.ACTIVA); chequera.setCuentaBancaria(cuenta);
        when(chequeraRepository.lockById(1L)).thenReturn(Optional.of(chequera));
    }

    private Cheque cheque(long id, long numero, EstadoCheque estado) {
        Cheque c = new Cheque();
        c.setId(id); c.setNumero((double) numero); c.setEstado(estado); c.setChequera(chequera); c.setCuentaBancaria(cuenta);
        c.setTotal(1000.0); c.setBeneficiario("NUTRI S.A.");
        c.setDiferido(estado == EstadoCheque.DIFERIDO);
        c.setFechaEntrega(LocalDateTime.of(2026, 12, 16, 10, 0));
        c.setFechaPago(estado == EstadoCheque.DIFERIDO ? LocalDateTime.of(2027, 1, 16, 0, 0) : c.getFechaEntrega());
        cheques.add(c);
        when(chequeRepository.findById(id)).thenReturn(Optional.of(c));
        when(chequeRepository.lockById(id)).thenReturn(Optional.of(c));
        return c;
    }

    private EdicionChequeInput edicion(long chequeId) {
        EdicionChequeInput in = new EdicionChequeInput();
        in.setChequeId(chequeId);
        return in;
    }

    @SuppressWarnings("unchecked")
    private List<ChequeEdicion> historialGuardado() {
        ArgumentCaptor<List<ChequeEdicion>> cap = ArgumentCaptor.forClass(List.class);
        verify(edicionRepository).saveAll(cap.capture());
        return cap.getValue();
    }

    private static AnulacionChequeInput motivo(Boolean hoja) {
        return new AnulacionChequeInput(MotivoAnulacionCheque.OTRO, "SE SALTEO", hoja);
    }

    // ── Anular con la hoja sin usar ──

    @Test
    void anular_con_la_hoja_sin_usar_libera_el_numero_y_la_chequera_vuelve_a_el() {
        Cheque c = cheque(9, 103, EstadoCheque.DIFERIDO);
        gestion.anular(9L, null, motivo(true), null);
        assertEquals(EstadoCheque.ANULADO, c.getEstado());
        assertTrue(c.getNumeroLiberado());
        assertEquals(103L, chequera.getSiguienteNumero());
        assertEquals(Arrays.asList(103L), gestion.proximosLibres(chequera, 1), "la próxima emisión toma el 103");
    }

    @Test
    void anular_sin_decir_nada_de_la_hoja_deja_el_numero_ocupado_como_antes() {
        Cheque c = cheque(9, 103, EstadoCheque.DIFERIDO);
        gestion.anular(9L, null, motivo(null), null);
        gestion.anular(9L, "viejo", null, null);
        assertNull(c.getNumeroLiberado());
        assertEquals(105L, chequera.getSiguienteNumero());
    }

    @Test
    void anular_con_la_hoja_libre_reactiva_la_chequera_agotada() {
        chequera.setRangoHasta(105.0); chequera.setSiguienteNumero(106L); chequera.setEstado(EstadoChequera.AGOTADA);
        cheque(9, 105, EstadoCheque.DIFERIDO);
        gestion.anular(9L, null, motivo(true), null);
        assertEquals(EstadoChequera.ACTIVA, chequera.getEstado());
        assertEquals(105L, chequera.getSiguienteNumero());
    }

    @Test
    void un_cobrado_anulado_por_su_pago_no_libera_el_numero() {
        Cheque c = cheque(9, 103, EstadoCheque.COBRADO);
        gestion.anularPorPago(9L, "pago", motivo(true), null);
        assertEquals(EstadoCheque.ANULADO, c.getEstado());
        assertNull(c.getNumeroLiberado());
        assertEquals(105L, chequera.getSiguienteNumero());
    }

    @Test
    void la_liberacion_baja_el_correlativo_pero_nunca_lo_sube() {
        chequera.setSiguienteNumero(102L);
        cheque(9, 104, EstadoCheque.DIFERIDO);
        gestion.anular(9L, null, motivo(true), null);
        assertEquals(102L, chequera.getSiguienteNumero());
    }

    // ── Editar: estados y montos ──

    @Test
    void un_anulado_no_se_edita() {
        cheque(9, 103, EstadoCheque.ANULADO);
        EdicionChequeInput in = edicion(9); in.setBeneficiario("OTRO");
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.editar(in, null));
        assertTrue(e.getMessage().contains("anulado"));
    }

    @Test
    void el_monto_de_un_diferido_ajusta_lo_reservado_por_la_diferencia() {
        Cheque c = cheque(9, 103, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setTotal(1500.0);
        service.editar(in, null);
        assertEquals(1500.0, c.getTotal());
        verify(bancoLedgerService).ajustarReservado(eq(4L), argThat(d -> d.compareTo(new BigDecimal("500")) == 0));
        ChequeEdicion h = historialGuardado().get(0);
        assertEquals(ChequeEdicion.MONTO, h.getCampo());
    }

    @Test
    void el_monto_de_un_cobrado_o_de_un_cheque_de_pago_no_se_cambia() {
        cheque(9, 103, EstadoCheque.COBRADO);
        EdicionChequeInput in = edicion(9); in.setTotal(1500.0);
        assertThrows(GraphQLException.class, () -> service.editar(in, null));

        cheque(10, 104, EstadoCheque.DIFERIDO);
        PagoSolicitudDetalle d = new PagoSolicitudDetalle(); d.setPagoId(31L);
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(10L)).thenReturn(Optional.of(d));
        EdicionChequeInput in2 = edicion(10); in2.setTotal(1500.0);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.editar(in2, null));
        assertTrue(e.getMessage().contains("pago #31"));
        verify(bancoLedgerService, never()).ajustarReservado(any(), any());
    }

    @Test
    void un_cobrado_si_cambia_beneficiario_y_concepto() {
        Cheque c = cheque(9, 103, EstadoCheque.COBRADO);
        EdicionChequeInput in = edicion(9); in.setBeneficiario(" manar distribuidora "); in.setConcepto("DIST MANAR");
        service.editar(in, null);
        assertEquals("MANAR DISTRIBUIDORA", c.getBeneficiario());
        assertEquals("DIST MANAR", c.getConcepto());
        assertEquals(2, historialGuardado().size());
    }

    @Test
    void sin_cambios_se_rechaza() {
        cheque(9, 103, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setBeneficiario("NUTRI S.A."); in.setNumero(103.0); in.setTotal(1000.0);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.editar(in, null));
        assertTrue(e.getMessage().contains("No hay cambios"));
    }

    @Test
    void la_fecha_de_pago_de_un_diferido_no_puede_quedar_antes_de_la_emision() {
        cheque(9, 103, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setFechaPago("2026-12-01");
        assertThrows(GraphQLException.class, () -> service.editar(in, null));
    }

    @Test
    void un_cheque_al_dia_no_cambia_la_fecha_de_pago_suelta_pero_la_emision_la_arrastra() {
        Cheque c = cheque(9, 103, EstadoCheque.EMITIDO);
        EdicionChequeInput in = edicion(9); in.setFechaPago("2026-12-20");
        assertThrows(GraphQLException.class, () -> service.editar(in, null));
        EdicionChequeInput in2 = edicion(9); in2.setFechaEmision("2026-12-17");
        service.editar(in2, null);
        assertEquals(17, c.getFechaEntrega().getDayOfMonth());
        assertEquals(17, c.getFechaPago().getDayOfMonth());
    }

    // ── Editar: número ──

    @Test
    void numero_libre_el_cheque_lo_toma_y_el_viejo_queda_para_la_proxima_emision() {
        Cheque c = cheque(9, 104, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setNumero(108.0);
        service.editar(in, null);
        assertEquals(108.0, c.getNumero());
        assertEquals(104L, chequera.getSiguienteNumero());
        ChequeEdicion h = historialGuardado().get(0);
        assertEquals(ChequeEdicion.NUMERO, h.getCampo());
        assertEquals("104", h.getValorAnterior());
        assertEquals("108", h.getValorNuevo());
    }

    @Test
    void numero_fuera_de_rango_o_inutilizado_se_rechaza() {
        cheque(9, 104, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setNumero(111.0);
        assertThrows(GraphQLException.class, () -> service.editar(in, null));
        when(inutilizadoRepository.findFirstByChequeraIdAndNumeroAndRevertidoEnIsNull(1L, 107L))
                .thenReturn(Optional.of(new com.franco.dev.domain.financiero.ChequeraNumeroInutilizado()));
        EdicionChequeInput in2 = edicion(9); in2.setNumero(107.0);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.editar(in2, null));
        assertTrue(e.getMessage().contains("inutilizado"));
        EdicionChequeInput in3 = edicion(9); in3.setNumero(107.5);
        assertThrows(GraphQLException.class, () -> service.editar(in3, null));
    }

    @Test
    void numero_ocupado_sin_decir_que_hacer_avisa_de_quien_es() {
        cheque(9, 104, EstadoCheque.DIFERIDO);
        Cheque otro = cheque(10, 103, EstadoCheque.DIFERIDO); otro.setBeneficiario("MANAR DISTRIBUIDORA");
        EdicionChequeInput in = edicion(9); in.setNumero(103.0);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.editar(in, null));
        assertTrue(e.getMessage().contains("MANAR DISTRIBUIDORA"), e.getMessage());
        assertEquals(otro, service.chequeEnNumero(9L, 103L));
        assertNull(service.chequeEnNumero(9L, 104L), "su propio número no es un conflicto");
    }

    @Test
    void anular_el_otro_le_deja_el_numero_al_editado() {
        Cheque c = cheque(9, 104, EstadoCheque.DIFERIDO);
        Cheque otro = cheque(10, 103, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setNumero(103.0);
        in.setConflicto(ConflictoNumeroCheque.ANULAR_OTRO); in.setAnulacionOtro(motivo(false));
        service.editar(in, null);
        assertEquals(EstadoCheque.ANULADO, otro.getEstado());
        assertTrue(otro.getNumeroLiberado(), "el otro suelta el número aunque la hoja no se marque reutilizable");
        assertEquals(103.0, c.getNumero());
        assertEquals(Arrays.asList(104L), gestion.proximosLibres(chequera, 1), "el 104 que dejó el editado es el próximo");
        verify(bancoLedgerService).ajustarReservado(eq(4L), argThat(d -> d.compareTo(new BigDecimal("-1000")) == 0));
    }

    @Test
    void anular_el_otro_sin_motivo_se_rechaza() {
        cheque(9, 104, EstadoCheque.DIFERIDO);
        cheque(10, 103, EstadoCheque.DIFERIDO);
        EdicionChequeInput in = edicion(9); in.setNumero(103.0); in.setConflicto(ConflictoNumeroCheque.ANULAR_OTRO);
        assertThrows(GraphQLException.class, () -> service.editar(in, null));
    }

    @Test
    void si_el_otro_ya_estaba_anulado_solo_se_libera_su_numero() {
        Cheque c = cheque(9, 106, EstadoCheque.DIFERIDO);
        Cheque anulado = cheque(10, 103, EstadoCheque.ANULADO);
        EdicionChequeInput in = edicion(9); in.setNumero(103.0); in.setConflicto(ConflictoNumeroCheque.ANULAR_OTRO);
        service.editar(in, null);
        assertTrue(anulado.getNumeroLiberado());
        assertEquals(103.0, c.getNumero());
    }

    @Test
    void intercambiar_cambia_los_dos_numeros_y_no_toca_el_correlativo() {
        Cheque c = cheque(9, 104, EstadoCheque.DIFERIDO);
        Cheque otro = cheque(10, 103, EstadoCheque.COBRADO);
        EdicionChequeInput in = edicion(9); in.setNumero(103.0); in.setConflicto(ConflictoNumeroCheque.INTERCAMBIAR);
        service.editar(in, null);
        assertEquals(103.0, c.getNumero());
        assertEquals(104.0, otro.getNumero());
        assertEquals(105L, chequera.getSiguienteNumero());
        List<ChequeEdicion> h = historialGuardado();
        assertEquals(2, h.size());
        assertTrue(h.stream().anyMatch(e -> e.getCheque() == otro && "104".equals(e.getValorNuevo())));
    }

    @Test
    void con_un_anulado_no_se_intercambia() {
        cheque(9, 104, EstadoCheque.DIFERIDO);
        cheque(10, 103, EstadoCheque.ANULADO);
        EdicionChequeInput in = edicion(9); in.setNumero(103.0); in.setConflicto(ConflictoNumeroCheque.INTERCAMBIAR);
        assertThrows(GraphQLException.class, () -> service.editar(in, null));
    }

    @Test
    void un_cheque_de_pago_en_el_numero_no_se_anula_desde_la_edicion() {
        cheque(9, 104, EstadoCheque.DIFERIDO);
        cheque(10, 103, EstadoCheque.DIFERIDO);
        PagoSolicitudDetalle d = new PagoSolicitudDetalle(); d.setPagoId(31L);
        when(pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(10L)).thenReturn(Optional.of(d));
        EdicionChequeInput in = edicion(9); in.setNumero(103.0);
        in.setConflicto(ConflictoNumeroCheque.ANULAR_OTRO); in.setAnulacionOtro(motivo(null));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.editar(in, null));
        assertTrue(e.getMessage().contains("pago #31"), e.getMessage());
    }
}
