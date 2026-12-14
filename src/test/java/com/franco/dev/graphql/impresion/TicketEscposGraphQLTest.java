package com.franco.dev.graphql.impresion;

import com.franco.dev.domain.financiero.FacturaLegal;
import com.franco.dev.domain.financiero.FacturaLegalItem;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.graphql.financiero.FacturaLegalGraphQL;
import com.franco.dev.graphql.financiero.input.PdvCajaBalanceDto;
import com.franco.dev.repository.financiero.PdvCajaRepository;
import com.franco.dev.service.financiero.FacturaLegalItemService;
import com.franco.dev.service.financiero.FacturaLegalService;
import com.franco.dev.service.financiero.PdvCajaService;
import com.franco.dev.service.impresion.ImpresionService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.stubbing.Answer;

import java.io.OutputStream;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ticketEscpos del central genera, para imprimir desde el cliente, el mismo comprobante que
 * "Reimprimir" (factura) e "Imprimir Cierre" (balance), escrito en memoria y en base64. Nunca pide
 * impresora: printerName va siempre null.
 */
class TicketEscposGraphQLTest {

    @Mock private FacturaLegalService facturaLegalService;
    @Mock private FacturaLegalItemService facturaLegalItemService;
    @Mock private FacturaLegalGraphQL facturaLegalGraphQL;
    @Mock private PdvCajaService pdvCajaService;
    @Mock private PdvCajaRepository pdvCajaRepository;
    @Mock private ImpresionService impresionService;
    @Mock private com.franco.dev.service.financiero.TesoreriaSecurityService seg;
    @Mock private com.franco.dev.graphql.operaciones.VentaGraphQL ventaGraphQL;
    @Mock private com.franco.dev.graphql.operaciones.VentaItemGraphQL ventaItemGraphQL;
    @Mock private com.franco.dev.graphql.financiero.VentaCreditoGraphQL ventaCreditoGraphQL;
    @InjectMocks private TicketEscposGraphQL resolver;

    private static final byte[] TICKET = {0x1b, 0x40, 'O', 'K', 0x0a};
    private static final String TICKET_B64 = Base64.getEncoder().encodeToString(TICKET);

    private static Answer<Object> escribeEnArgumento(int n) {
        return inv -> {
            ((OutputStream) inv.getArgument(n)).write(TICKET);
            return true;
        };
    }

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(pdvCajaService.getRepository()).thenReturn(pdvCajaRepository);
    }

    @Test
    void facturaEsLaMismaQueReimprimir() throws Exception {
        FacturaLegal factura = new FacturaLegal();
        factura.setId(513827L);
        List<FacturaLegalItem> items = Collections.singletonList(new FacturaLegalItem());
        when(facturaLegalService.findByIdAndSucursalId(513827L, 1L)).thenReturn(factura);
        when(facturaLegalItemService.findByFacturaLegalId(513827L, 1L)).thenReturn(items);
        doAnswer(escribeEnArgumento(4)).when(facturaLegalGraphQL).printTicket58mmFactura(any(), any(), any(), any(),
                any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.FACTURA, 513827L, 1L, null));
        verify(facturaLegalGraphQL).printTicket58mmFactura(isNull(), same(factura), same(items), isNull(),
                any(OutputStream.class));
    }

    @Test
    void balanceEsElMismoQueImprimirCierre() throws Exception {
        PdvCaja caja = new PdvCaja();
        PdvCajaBalanceDto balance = new PdvCajaBalanceDto();
        when(pdvCajaRepository.findByIdAndSucursalId(7166L, 1L)).thenReturn(caja);
        when(pdvCajaService.generarBalance(caja)).thenReturn(balance);
        doAnswer(escribeEnArgumento(3)).when(impresionService).printBalance(any(), any(), any(),
                any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.BALANCE, 7166L, 1L, "CAJA 1"));
        verify(impresionService).printBalance(same(balance), isNull(), eq("CAJA 1"), any(OutputStream.class));
    }

    @Test
    void siNoExisteFallaConMensaje() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> resolver.ticketEscpos(TicketEscposTipo.FACTURA, 99L, 1L, null));
        assertTrue(e.getMessage().contains("99"));
    }

    @Test
    void siElRendererNoEscribeNadaDevuelveNull() throws Exception {
        PdvCaja caja = new PdvCaja();
        when(pdvCajaRepository.findByIdAndSucursalId(7166L, 1L)).thenReturn(caja);
        when(pdvCajaService.generarBalance(caja)).thenReturn(new PdvCajaBalanceDto());
        assertNull(resolver.ticketEscpos(TicketEscposTipo.BALANCE, 7166L, 1L, null));
    }

    @Test
    void facturaYBalanceDeOtroSinAccesoSeRechazanSinArmarlos() throws Exception {
        FacturaLegal factura = new FacturaLegal();
        when(facturaLegalService.findByIdAndSucursalId(1L, 24L)).thenReturn(factura);
        when(pdvCajaRepository.findByIdAndSucursalId(2L, 24L)).thenReturn(new PdvCaja());
        doThrow(new GraphQLException("No autorizado")).when(seg).requireUsuarioORol(any(), any());

        assertThrows(GraphQLException.class, () -> resolver.ticketEscpos(TicketEscposTipo.FACTURA, 1L, 24L, null));
        assertThrows(GraphQLException.class, () -> resolver.ticketEscpos(TicketEscposTipo.BALANCE, 2L, 24L, null));
        verifyNoInteractions(facturaLegalItemService, facturaLegalGraphQL, impresionService);
        verify(pdvCajaService, never()).generarBalance(any());
    }

    @Test
    void facturaPideElAccesoPorElEmisorYElDuenioDeLaCajaDeSuVenta() throws Exception {
        com.franco.dev.domain.personas.Usuario emisor = new com.franco.dev.domain.personas.Usuario();
        emisor.setId(3L);
        com.franco.dev.domain.personas.Usuario duenio = new com.franco.dev.domain.personas.Usuario();
        duenio.setId(6L);
        PdvCaja caja = new PdvCaja();
        caja.setUsuario(duenio);
        com.franco.dev.domain.operaciones.Venta venta = new com.franco.dev.domain.operaciones.Venta();
        venta.setCaja(caja);
        FacturaLegal factura = new FacturaLegal();
        factura.setUsuario(emisor);
        factura.setVenta(venta);
        when(facturaLegalService.findByIdAndSucursalId(1L, 24L)).thenReturn(factura);
        doAnswer(escribeEnArgumento(4)).when(facturaLegalGraphQL).printTicket58mmFactura(any(), any(), any(), any(),
                any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.FACTURA, 1L, 24L, null));
        verify(seg).requireUsuarioORol(eq(java.util.Arrays.asList(3L, 6L)),
                eq(com.franco.dev.service.financiero.TesoreriaSecurityService.ANALISIS_DE_CAJA));
    }

    @Test
    void balancePideElAccesoPorElDuenioDeLaCaja() throws Exception {
        com.franco.dev.domain.personas.Usuario duenio = new com.franco.dev.domain.personas.Usuario();
        duenio.setId(8L);
        PdvCaja caja = new PdvCaja();
        caja.setUsuario(duenio);
        when(pdvCajaRepository.findByIdAndSucursalId(2L, 24L)).thenReturn(caja);
        when(pdvCajaService.generarBalance(caja)).thenReturn(new PdvCajaBalanceDto());
        doAnswer(escribeEnArgumento(3)).when(impresionService).printBalance(any(), any(), any(), any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.BALANCE, 2L, 24L, null));
        verify(seg).requireUsuarioORol(eq(Collections.singletonList(8L)),
                eq(com.franco.dev.service.financiero.TesoreriaSecurityService.ANALISIS_DE_CAJA));
    }

    private static com.franco.dev.domain.operaciones.Venta venta() {
        com.franco.dev.domain.operaciones.Venta venta = new com.franco.dev.domain.operaciones.Venta();
        venta.setId(79270L);
        venta.setSucursalId(24L);
        venta.setCobro(new com.franco.dev.domain.operaciones.Cobro());
        return venta;
    }

    @Test
    void ventaSinFacturaEsElMismoTicketQueReimprimirVenta() throws Exception {
        com.franco.dev.domain.operaciones.Venta venta = venta();
        List<com.franco.dev.domain.operaciones.VentaItem> items =
                Collections.singletonList(new com.franco.dev.domain.operaciones.VentaItem());
        when(ventaGraphQL.ventaParaReimprimir(79270L, 24L)).thenReturn(venta);
        when(ventaItemGraphQL.ventaItemListPorVentaId(79270L, 24L)).thenReturn(items);
        doAnswer(escribeEnArgumento(6)).when(ventaGraphQL).printTicket58mm(any(), any(), any(), any(), any(), any(),
                any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.VENTA, 79270L, 24L, "CAJA 1"));
        verify(ventaGraphQL).printTicket58mm(same(venta), same(venta.getCobro()), same(items), eq(Collections.emptyList()),
                eq(true), eq("CAJA 1"), any(OutputStream.class));
        verifyNoInteractions(facturaLegalItemService);
    }

    @Test
    void ventaConFacturaImprimeLaFactura() throws Exception {
        com.franco.dev.domain.operaciones.Venta venta = venta();
        FacturaLegal factura = new FacturaLegal();
        factura.setId(513827L);
        factura.setVenta(venta);
        List<FacturaLegalItem> items = Collections.singletonList(new FacturaLegalItem());
        when(ventaGraphQL.ventaParaReimprimir(79270L, 24L)).thenReturn(venta);
        when(facturaLegalGraphQL.facturaLegalPorVenta(79270L, 24L)).thenReturn(factura);
        when(facturaLegalItemService.findByFacturaLegalId(513827L, 24L)).thenReturn(items);
        doAnswer(escribeEnArgumento(4)).when(facturaLegalGraphQL).printTicket58mmFactura(any(), any(), any(), any(),
                any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.VENTA, 79270L, 24L, null));
        verify(facturaLegalGraphQL).printTicket58mmFactura(same(venta), same(factura), same(items), isNull(),
                any(OutputStream.class));
        verify(ventaGraphQL, never()).printTicket58mm(any(), any(), any(), any(), any(), any(), any(OutputStream.class));
    }

    @Test
    void ventaSinAccesoOInexistenteNoArmaNada() throws Exception {
        when(ventaGraphQL.ventaParaReimprimir(any(), any())).thenThrow(new GraphQLException("No autorizado"));
        assertThrows(GraphQLException.class, () -> resolver.ticketEscpos(TicketEscposTipo.VENTA, 79270L, 24L, null));
        verifyNoInteractions(facturaLegalGraphQL, facturaLegalItemService, ventaItemGraphQL);
    }

    @Test
    void ventaCreditoEsElMismoPagareQueImprimir() throws Exception {
        doAnswer(escribeEnArgumento(2)).when(ventaCreditoGraphQL).ticketVentaCredito(anyLong(), anyLong(),
                any(OutputStream.class));

        assertEquals(TICKET_B64, resolver.ticketEscpos(TicketEscposTipo.VENTA_CREDITO, 5L, 24L, null));
        verify(ventaCreditoGraphQL).ticketVentaCredito(eq(5L), eq(24L), any(OutputStream.class));
    }

    @Test
    void ventaCreditoRechazadaNoDevuelveNada() throws Exception {
        doThrow(new GraphQLException("No autorizado")).when(ventaCreditoGraphQL).ticketVentaCredito(anyLong(),
                anyLong(), any(OutputStream.class));
        assertThrows(GraphQLException.class,
                () -> resolver.ticketEscpos(TicketEscposTipo.VENTA_CREDITO, 5L, 24L, null));
    }
}
