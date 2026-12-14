package com.franco.dev.service.rrhh;

import com.franco.dev.domain.operaciones.Cobro;
import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.VentaCreditoCuota;
import com.franco.dev.repository.rrhh.LiquidacionFinalItemRepository;
import com.franco.dev.repository.rrhh.LiquidacionItemRepository;
import com.franco.dev.service.financiero.VentaCreditoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/**
 * #746 F4 v2, decisión 4b: el crédito del funcionario se repone al generar el borrador de la liquidación, por lo que
 * entra en el descuento (también parcial), sin esperar al pago.
 */
@ExtendWith(MockitoExtension.class)
class CreditoConvenioSaldoTest {

    @Mock private VentaCreditoService ventaCreditoService;
    @Mock private LiquidacionItemRepository mensualItemRepository;
    @Mock private LiquidacionFinalItemRepository finalItemRepository;
    @InjectMocks private CreditoConvenioService service;

    private static VentaCreditoCuota cuota(long id, double valor) {
        VentaCreditoCuota c = new VentaCreditoCuota();
        c.setId(id);
        c.setSucursalId(1L);
        c.setValor(valor);
        c.setActivo(true);
        return c;
    }

    private void cobrado(long cuotaId, String mensual, String finiquito) {
        when(mensualItemRepository.sumConvenioCobrado(eq(cuotaId), eq(1L), isNull())).thenReturn(new BigDecimal(mensual));
        when(finalItemRepository.sumConvenioCobrado(eq(cuotaId), eq(1L), isNull())).thenReturn(new BigDecimal(finiquito));
    }

    @Test
    void borradorParcialLiberaLoQueEntraEnElDescuento() {
        VentaCredito vc = new VentaCredito();
        vc.setId(10L);
        VentaCreditoCuota c1 = cuota(1, 100000), c2 = cuota(2, 50000);
        when(ventaCreditoService.cuotasDeVenta(any())).thenReturn(Arrays.asList(c1, c2));
        cobrado(1, "100000", "0");  // entera en el borrador
        cobrado(2, "20000", "0");   // parcial: entra 20.000 de 50.000
        assertEquals(0, new BigDecimal("120000").compareTo(service.tomadoPorDescuentos(vc)));
    }

    @Test
    void sinLiquidacionNoLiberaNadaYLaCuotaDelPosNoCambia() {
        VentaCredito vc = new VentaCredito();
        vc.setId(11L);
        VentaCreditoCuota pos = cuota(3, 40000);
        pos.setCobro(new Cobro());
        VentaCreditoCuota inactiva = cuota(4, 30000);
        inactiva.setActivo(false);
        VentaCreditoCuota abierta = cuota(5, 60000);
        when(ventaCreditoService.cuotasDeVenta(any())).thenReturn(Arrays.asList(pos, inactiva, abierta));
        cobrado(5, "0", "0");
        assertEquals(0, BigDecimal.ZERO.compareTo(service.tomadoPorDescuentos(vc)));
    }

    @Test
    void nuncaLiberaMasQueLaCuota() {
        VentaCredito vc = new VentaCredito();
        vc.setId(12L);
        when(ventaCreditoService.cuotasDeVenta(any())).thenReturn(Arrays.asList(cuota(6, 50000)));
        cobrado(6, "40000", "30000");
        assertEquals(0, new BigDecimal("50000").compareTo(service.tomadoPorDescuentos(vc)));
    }
}
