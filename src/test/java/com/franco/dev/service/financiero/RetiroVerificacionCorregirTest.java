package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.Retiro;
import com.franco.dev.domain.financiero.RetiroCaso;
import com.franco.dev.domain.financiero.RetiroDetalle;
import com.franco.dev.domain.financiero.RetiroVerificacion;
import com.franco.dev.domain.financiero.RetiroVerificacionDetalle;
import com.franco.dev.domain.financiero.enums.EstadoCasoRetiro;
import com.franco.dev.domain.financiero.enums.EstadoRetiro;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.financiero.enums.ResultadoVerificacionRetiro;
import com.franco.dev.domain.financiero.enums.VeredictoCasoRetiro;
import com.franco.dev.repository.financiero.MovimientoCajaVirtualRepository;
import com.franco.dev.repository.financiero.RetiroCasoRepository;
import com.franco.dev.repository.financiero.RetiroRepository;
import com.franco.dev.repository.financiero.RetiroSituacion;
import com.franco.dev.repository.financiero.RetiroVerificacionRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Corregir el conteo de un retiro ya ingresado: anula la verificación y verifica de nuevo en la misma caja.
 * Lo nuevo se acredita antes de revertir lo viejo (si no, una caja que ya gastó lo ingresado rechaza por saldo)
 * y el lock de la caja del PDV va antes que cualquier saldo (el mismo orden que verificar).
 */
class RetiroVerificacionCorregirTest {

    private RetiroRepository retiroRepository;
    private RetiroVerificacionRepository verificacionRepository;
    private RetiroCasoRepository casoRepository;
    private MovimientoCajaVirtualRepository movimientoRepository;
    private TesoreriaService tesoreriaService;
    private TesoreriaSecurityService seguridad;
    private CajaSinRetiroService cajaSinRetiro;
    private RetiroVerificacionService service;

    private RetiroVerificacion previa;
    private Retiro retiro;
    private MovimientoCajaVirtual viejo;

    @BeforeEach
    void setUp() {
        retiroRepository = mock(RetiroRepository.class);
        verificacionRepository = mock(RetiroVerificacionRepository.class);
        casoRepository = mock(RetiroCasoRepository.class);
        movimientoRepository = mock(MovimientoCajaVirtualRepository.class);
        tesoreriaService = mock(TesoreriaService.class);
        seguridad = mock(TesoreriaSecurityService.class);
        cajaSinRetiro = mock(CajaSinRetiroService.class);
        RetiroDetalleService retiroDetalleService = mock(RetiroDetalleService.class);
        CajaVirtualService cajaVirtualService = mock(CajaVirtualService.class);
        MonedaService monedaService = mock(MonedaService.class);
        service = new RetiroVerificacionService(retiroRepository, retiroDetalleService, verificacionRepository,
                casoRepository, movimientoRepository, cajaVirtualService, monedaService, tesoreriaService, seguridad,
                mock(com.franco.dev.service.empresarial.SucursalService.class), cajaSinRetiro);

        previa = new RetiroVerificacion();
        previa.setId(30L);
        previa.setRetiroId(700L);
        previa.setSucursalId(5L);
        previa.setAnulada(false);
        previa.setCreadoEn(LocalDateTime.now());
        when(verificacionRepository.findById(30L)).thenReturn(Optional.of(previa));
        when(verificacionRepository.findAnuladaById(30L)).thenReturn(Optional.of(false));
        when(verificacionRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        when(retiroRepository.findSituacion(700L, 5L)).thenReturn(Optional.of(
                new RetiroSituacion(EstadoRetiro.VERIFICADO_CONCLUIDO_SIN_PROBLEMA, 90L, 1L)));
        retiro = new Retiro();
        retiro.setId(700L);
        retiro.setSucursalId(5L);
        retiro.setCajaSalidaId(44L);
        when(retiroRepository.lockByIdAndSucursalId(700L, 5L)).thenReturn(Optional.of(retiro));
        when(cajaSinRetiro.ingresoActivo(44L, 5L)).thenReturn(Optional.empty());

        CajaVirtual caja = new CajaVirtual();
        caja.setId(1L);
        when(cajaVirtualService.findById(1L)).thenReturn(Optional.of(caja));

        Moneda guarani = new Moneda();
        guarani.setId(1L);
        guarani.setDenominacion("GUARANI");
        guarani.setDecimales(0);
        guarani.setActivo(true);
        when(monedaService.findById(1L)).thenReturn(Optional.of(guarani));
        RetiroDetalle declarado = new RetiroDetalle();
        declarado.setMoneda(guarani);
        declarado.setCantidad(100000.0);
        when(retiroDetalleService.findByRetiroId(700L, 5L)).thenReturn(Collections.singletonList(declarado));

        viejo = new MovimientoCajaVirtual();
        viejo.setId(90L);
        when(movimientoRepository.findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue(
                OrigenMovimientoTipo.RETIRO_CAJA, 700L, 5L)).thenReturn(Collections.singletonList(viejo));
        when(tesoreriaService.registrar(any())).thenAnswer(i -> {
            MovimientoCajaVirtual m = i.getArgument(0);
            m.setId(91L);
            return m;
        });
    }

    private static List<RetiroVerificacionService.ConteoMoneda> contado(String monto) {
        RetiroVerificacionService.ConteoMoneda c = new RetiroVerificacionService.ConteoMoneda();
        c.setMonedaId(1L);
        c.setContado(new BigDecimal(monto));
        return Collections.singletonList(c);
    }

    @Test
    void acredita_lo_nuevo_en_la_caja_del_retiro_antes_de_revertir_lo_viejo() {
        RetiroVerificacion nueva = service.corregir(30L, contado("90000"), true, "recontado", null);

        // El índice único de la vigente exige que la anulación de la previa llegue a la base antes del INSERT de la nueva.
        InOrder indice = inOrder(verificacionRepository);
        indice.verify(verificacionRepository).save(argThat(v -> v == previa));
        indice.verify(verificacionRepository).flush();
        indice.verify(verificacionRepository).save(argThat(v -> v != previa));

        InOrder orden = inOrder(seguridad, retiroRepository, cajaSinRetiro, verificacionRepository, tesoreriaService);
        orden.verify(seguridad).requireEscrituraCaja(1L);
        orden.verify(retiroRepository).lockByIdAndSucursalId(700L, 5L);
        // El lock de la caja del PDV antes que cualquier saldo.
        orden.verify(cajaSinRetiro).ingresoActivo(44L, 5L);
        orden.verify(verificacionRepository).flush();
        orden.verify(tesoreriaService).registrar(any());
        orden.verify(tesoreriaService).revertir(eq(viejo), eq(RetiroVerificacionService.MOTIVO_CORRECCION), any());

        ArgumentCaptor<MovimientoCajaVirtual> mov = ArgumentCaptor.forClass(MovimientoCajaVirtual.class);
        verify(tesoreriaService).registrar(mov.capture());
        assertEquals(1L, mov.getValue().getCajaVirtual().getId());
        assertEquals(90000.0, mov.getValue().getCantidad());

        assertTrue(previa.getAnulada());
        assertNotSame(previa, nueva);
        assertFalse(nueva.getAnulada());
        assertEquals(ResultadoVerificacionRetiro.CON_DIFERENCIA, nueva.getResultado());
        assertEquals("RECONTADO", nueva.getObservacion());
        assertEquals(91L, retiro.getMovimientoCajaVirtualId());
        assertEquals(EstadoRetiro.VERIFICADO_CONCLUIDO_CON_PROBLEMA, retiro.getEstado());
        assertEquals(1L, retiro.getCajaVirtualId());
        verify(casoRepository).cerrarPorAnulacion(eq(30L), eq(EstadoCasoRetiro.RESUELTO),
                eq("CERRADO POR ANULACION DE LA VERIFICACION: CORRECCION DE CONTEO"), any(), any());
        // Con diferencia abre un caso nuevo, sobre la verificación nueva.
        ArgumentCaptor<RetiroCaso> caso = ArgumentCaptor.forClass(RetiroCaso.class);
        verify(casoRepository).save(caso.capture());
        assertSame(nueva, caso.getValue().getVerificacion());
    }

    @Test
    void un_caso_resuelto_con_veredicto_rechaza_la_correccion_sin_tocar_nada() {
        RetiroCaso resuelto = new RetiroCaso();
        resuelto.setId(8L);
        resuelto.setEstado(EstadoCasoRetiro.RESUELTO);
        resuelto.setVeredicto(VeredictoCasoRetiro.FALTANTE_PDV);
        when(casoRepository.findByVerificacionId(30L)).thenReturn(Optional.of(resuelto));

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.corregir(30L, contado("90000"), true, null, null));

        assertTrue(e.getMessage().contains("ya se resolvió con veredicto"), e.getMessage());
        assertNoTocoNada();
    }

    @Test
    void un_caso_abierto_no_impide_la_correccion() {
        RetiroCaso abierto = new RetiroCaso();
        abierto.setEstado(EstadoCasoRetiro.EN_INVESTIGACION);
        when(casoRepository.findByVerificacionId(30L)).thenReturn(Optional.of(abierto));

        service.corregir(30L, contado("100000"), true, null, null);

        verify(tesoreriaService).revertir(eq(viejo), any(), any());
        verify(casoRepository).cerrarPorAnulacion(eq(30L), any(), any(), any(), any());
    }

    @Test
    void si_otra_correccion_la_anulo_mientras_esperaba_el_lock_se_rechaza() {
        when(verificacionRepository.findAnuladaById(30L)).thenReturn(Optional.of(true));

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.corregir(30L, contado("90000"), true, null, null));

        assertTrue(e.getMessage().contains("ya está anulada"), e.getMessage());
        assertNoTocoNada();
    }

    @Test
    void sin_caja_asignada_se_rechaza_antes_de_tomar_el_lock() {
        when(retiroRepository.findSituacion(700L, 5L)).thenReturn(Optional.of(
                new RetiroSituacion(EstadoRetiro.CONCLUIDO, null, null)));

        assertThrows(GraphQLException.class, () -> service.corregir(30L, contado("90000"), true, null, null));

        verify(retiroRepository, never()).lockByIdAndSucursalId(any(), any());
        assertNoTocoNada();
    }

    @Test
    void un_conteo_invalido_se_rechaza_antes_de_mover_plata() {
        // En la transacción real el rechazo deshace también la anulación de la previa.
        assertThrows(GraphQLException.class, () -> service.corregir(30L, contado("90000.5"), true, null, null));

        verify(tesoreriaService, never()).registrar(any());
        verify(tesoreriaService, never()).revertir(any(), any(), any());
        verify(casoRepository, never()).cerrarPorAnulacion(any(), any(), any(), any(), any());
    }

    @Test
    void volver_a_guardar_los_mismos_montos_se_rechaza_sin_mover_plata() {
        Moneda guarani = new Moneda();
        guarani.setId(1L);
        RetiroVerificacionDetalle d = new RetiroVerificacionDetalle();
        d.setMoneda(guarani);
        d.setContado(new BigDecimal("90000.0000"));
        previa.getDetalles().add(d);

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.corregir(30L, contado("90000"), true, "otra observacion", null));

        assertTrue(e.getMessage().contains("coincide con el anterior"));
        assertNoTocoNada();
    }

    private void assertNoTocoNada() {
        verify(tesoreriaService, never()).registrar(any());
        verify(tesoreriaService, never()).revertir(any(), any(), any());
        verify(verificacionRepository, never()).save(any());
        verify(casoRepository, never()).cerrarPorAnulacion(any(), any(), any(), any(), any());
        assertFalse(previa.getAnulada());
    }
}
