package com.franco.dev.graphql.personas.resolver;

import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.service.financiero.VentaCreditoService;
import com.franco.dev.service.personas.ReglasConvenioService;
import com.franco.dev.service.rrhh.CreditoConvenioService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El saldo del cliente (el crédito que valida el POS) es el límite menos lo que sigue debiendo de sus ventas a
 * crédito abiertas: solo lo cobrado de verdad devuelve crédito (CreditoConvenioService.cobradoDeVentasAbiertas, que
 * cuenta liquidaciones PAGADAS y cobros por banco, nunca borradores). Caso real de producción, 2026-12-16: el
 * borrador de diciembre devolvía el crédito y los funcionarios podían comprar el doble de su límite.
 */
@ExtendWith(MockitoExtension.class)
class ClienteResolverSaldoTest {

    @Mock private VentaCreditoService ventaCreditoService;
    @Mock private ReglasConvenioService reglasConvenio;
    @Mock private CreditoConvenioService creditoConvenioService;
    @InjectMocks private ClienteResolver resolver;

    private static VentaCredito venta(double valor) {
        VentaCredito vc = new VentaCredito();
        vc.setId(1L);
        vc.setValorTotal(valor);
        return vc;
    }

    @Test
    void sinNadaCobradoLasVentasAbiertasOcupanTodo() {
        // Axen: 313.248 abiertos, todo en un borrador de diciembre que no cobra nada.
        Cliente c = new Cliente();
        c.setId(4962L);
        when(reglasConvenio.limiteEfectivo(c)).thenReturn(300000d);
        when(ventaCreditoService.findByClienteId(4962L, EstadoVentaCredito.ABIERTO))
                .thenReturn(Arrays.asList(venta(295248), venta(18000)));
        when(creditoConvenioService.cobradoDeVentasAbiertas(4962L)).thenReturn(BigDecimal.ZERO);

        assertEquals(-13248d, resolver.saldo(c), 0.001);
    }

    @Test
    void loCobradoDeVerdadDevuelveCredito() {
        // Una liquidación pagada cubrió 200.000 de lo abierto (la venta sigue abierta por el resto).
        Cliente c = new Cliente();
        c.setId(7L);
        when(reglasConvenio.limiteEfectivo(c)).thenReturn(300000d);
        when(ventaCreditoService.findByClienteId(7L, EstadoVentaCredito.ABIERTO))
                .thenReturn(Arrays.asList(venta(295248), venta(18000)));
        when(creditoConvenioService.cobradoDeVentasAbiertas(7L)).thenReturn(new BigDecimal("200000"));

        assertEquals(186752d, resolver.saldo(c), 0.001);
    }

    @Test
    void sinVentasAbiertasElSaldoEsElLimite() {
        Cliente c = new Cliente();
        c.setId(1L);
        when(reglasConvenio.limiteEfectivo(c)).thenReturn(300000d);
        when(ventaCreditoService.findByClienteId(1L, EstadoVentaCredito.ABIERTO)).thenReturn(Arrays.asList());

        assertEquals(300000d, resolver.saldo(c), 0.001);
        verify(creditoConvenioService, never()).cobradoDeVentasAbiertas(anyLong());
    }
}
