package com.franco.dev.service.rrhh;

import com.franco.dev.convenio.VentaRedDescuentos;
import com.franco.dev.domain.rrhh.LiquidacionFinal;
import com.franco.dev.domain.rrhh.LiquidacionSueldo;
import com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado;
import com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado;
import com.franco.dev.repository.rrhh.LiquidacionFinalRepository;
import com.franco.dev.repository.rrhh.LiquidacionSueldoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Decision de Gabriel (16/12/2026): el credito del funcionario vuelve al APROBAR la liquidacion. La red avisa el
 * descuento a la vendedora al aprobar y lo retira si la liquidacion vuelve a BORRADOR.
 */
class LiquidacionCreditoAlAprobarTest {

    @Mock private LiquidacionSueldoRepository repository;
    @Mock private LiquidacionFinalRepository finalRepository;
    @Mock private CreditoConvenioService creditoConvenioService;
    @Mock private VentaRedDescuentos red;
    @InjectMocks private LiquidacionSueldoService service;
    private LiquidacionFinalService finalService;
    private AutoCloseable mocks;

    @BeforeEach
    void setUp() throws Exception {
        mocks = MockitoAnnotations.openMocks(this);
        when(creditoConvenioService.ventaRed()).thenReturn(red);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(finalRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        finalService = org.mockito.Mockito.mock(LiquidacionFinalService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        org.springframework.test.util.ReflectionTestUtils.setField(finalService, "repository", finalRepository);
        org.springframework.test.util.ReflectionTestUtils.setField(finalService, "creditoConvenioService", creditoConvenioService);
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    @Test
    void aprobar_la_mensual_avisa_el_descuento_a_la_red() {
        LiquidacionSueldo liq = new LiquidacionSueldo();
        liq.setId(10L);
        liq.setEstado(LiquidacionSueldoEstado.BORRADOR);
        liq.setTotalNeto(BigDecimal.TEN);
        when(repository.findById(10L)).thenReturn(Optional.of(liq));

        service.aprobar(10L, null);

        assertEquals(LiquidacionSueldoEstado.APROBADA, liq.getEstado());
        verify(red).avisarAprobacion("MENSUAL", 10L);
        verify(red, never()).retirarAviso(anyString(), any(), anyString());
    }

    @Test
    void volver_a_borrador_la_mensual_retira_el_aviso() {
        LiquidacionSueldo liq = new LiquidacionSueldo();
        liq.setId(11L);
        liq.setEstado(LiquidacionSueldoEstado.APROBADA);
        when(repository.findById(11L)).thenReturn(Optional.of(liq));

        service.volverBorrador(11L);

        assertEquals(LiquidacionSueldoEstado.BORRADOR, liq.getEstado());
        verify(red).retirarAviso("MENSUAL", 11L, "VUELTA_A_BORRADOR");
    }

    @Test
    void aprobar_el_finiquito_avisa_y_volver_a_borrador_retira() {
        LiquidacionFinal lf = new LiquidacionFinal();
        lf.setId(20L);
        lf.setEstado(LiquidacionFinalEstado.BORRADOR);
        lf.setTotalLiquidado(BigDecimal.TEN);
        when(finalRepository.lockById(20L)).thenReturn(Optional.of(lf));
        when(finalRepository.findById(20L)).thenReturn(Optional.of(lf));

        finalService.aprobar(20L, null);
        verify(red).avisarAprobacion("FINAL", 20L);

        finalService.volverBorrador(20L);
        assertEquals(LiquidacionFinalEstado.BORRADOR, lf.getEstado());
        verify(red).retirarAviso("FINAL", 20L, "VUELTA_A_BORRADOR");
    }
}
