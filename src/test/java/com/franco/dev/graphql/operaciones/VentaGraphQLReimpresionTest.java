package com.franco.dev.graphql.operaciones;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.FacturaLegal;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.domain.operaciones.Cobro;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.domain.operaciones.VentaItem;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.graphql.financiero.FacturaLegalGraphQL;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.utils.PrintingService;
import com.franco.dev.service.operaciones.VentaService;
import com.franco.dev.service.utils.ImageService;
import com.franco.dev.utilitarios.print.output.CapturaPrintService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Reimprimir una venta desde la lista de ventas de la caja: el ticket en memoria ("Imprimir desde esta PC") es
 * byte por byte el que le llega a la impresora, el acceso es el de "Imprimir Cierre" y nada responde "true" sin
 * papel.
 */
class VentaGraphQLReimpresionTest {

    @Mock private VentaService service;
    @Mock private TesoreriaSecurityService seg;
    @Mock private FacturaLegalGraphQL facturaLegalGraphQL;
    @Mock private ImageService imageService;
    @Mock private PrintingService printingService;
    @Mock private VentaItemGraphQL ventaItemGraphQL;
    @InjectMocks private VentaGraphQL resolver;

    private CapturaPrintService impresora;

    @BeforeEach
    void setUp() throws Exception {
        MockitoAnnotations.openMocks(this);
        File dir = Files.createTempDirectory("frc-ticket-venta").toFile();
        dir.deleteOnExit();
        when(imageService.getImagePath()).thenReturn(CapturaPrintService.directorioConLogo(dir));
        impresora = new CapturaPrintService();
        when(printingService.getPrintService(any())).thenReturn(impresora);
    }

    private static Usuario usuario(Long id, String nombre) {
        Persona p = new Persona();
        p.setNombre(nombre);
        Usuario u = new Usuario();
        u.setId(id);
        u.setPersona(p);
        return u;
    }

    private static Venta venta(Long duenioCaja) {
        PdvCaja caja = new PdvCaja();
        caja.setUsuario(usuario(duenioCaja, "DUENIO"));
        Venta v = new Venta();
        v.setId(79270L);
        v.setSucursalId(24L);
        v.setCaja(caja);
        v.setCobro(new Cobro());
        v.setUsuario(usuario(duenioCaja, "CAJERO DE PRUEBA CON UN NOMBRE MUY LARGO"));
        v.setCreadoEn(LocalDateTime.of(2026, 12, 1, 9, 30));
        v.setTotalGs(25000.0);
        v.setTotalRs(20.0);
        v.setTotalDs(3.5);
        return v;
    }

    private static List<VentaItem> items() {
        Producto prod = new Producto();
        prod.setDescripcion("COCA COLA 1L");
        Presentacion pres = new Presentacion();
        pres.setCantidad(1.0);
        VentaItem vi = new VentaItem();
        vi.setProducto(prod);
        vi.setPresentacion(pres);
        vi.setCantidad(2.0);
        vi.setPrecio(12500.0);
        return Collections.singletonList(vi);
    }

    @Test
    void elTicketEnMemoriaEsElMismoQueElImpreso() throws Exception {
        for (Boolean reimpresion : new Boolean[]{true, false}) {
            for (String local : new String[]{null, "CAJA 1"}) {
                impresora = new CapturaPrintService();
                when(printingService.getPrintService(any())).thenReturn(impresora);
                Venta v = venta(6L);
                assertTrue(resolver.printTicket58mm(v, v.getCobro(), items(), new ArrayList<>(), reimpresion, "ticket", local));
                byte[] impreso = impresora.bytes();

                ByteArrayOutputStream memoria = new ByteArrayOutputStream();
                reset(printingService);
                resolver.printTicket58mm(v, v.getCobro(), items(), new ArrayList<>(), reimpresion, local, memoria);

                assertTrue(impreso.length > 0);
                assertArrayEquals(impreso, memoria.toByteArray(), "reimpresion=" + reimpresion + " local=" + local);
                verifyNoInteractions(printingService);
                String texto = new String(memoria.toByteArray(), StandardCharsets.ISO_8859_1);
                assertEquals(reimpresion, texto.contains("REIMPRESION"));
            }
        }
    }

    @Test
    void sinImpresoraEnElHostDevuelveFalse() throws Exception {
        when(printingService.getPrintService(any())).thenReturn(null);
        when(printingService.setPrintService(any())).thenReturn(null);
        Venta v = venta(6L);
        assertFalse(resolver.printTicket58mm(v, v.getCobro(), items(), new ArrayList<>(), true, "no-existe", (String) null));
    }

    @Test
    void reimprimirPideElAccesoDelDuenioDeLaCajaOAnalisisDeCaja() throws Exception {
        Venta v = venta(6L);
        when(service.findById(new EmbebedPrimaryKey(79270L, 24L))).thenReturn(Optional.of(v));
        when(ventaItemGraphQL.ventaItemListPorVentaId(79270L, 24L)).thenReturn(items());

        assertTrue(resolver.reimprimirVenta(79270L, "ticket", "CAJA 1", 24L));
        verify(seg).requireUsuarioORol(eq(Collections.singletonList(6L)), eq(TesoreriaSecurityService.ANALISIS_DE_CAJA));
        verify(seg, never()).requireSuperusuario();
        assertTrue(new String(impresora.bytes(), StandardCharsets.ISO_8859_1).contains("REIMPRESION"));
    }

    @Test
    void unAjenoSinRolSeRechazaSinImprimir() {
        when(service.findById(new EmbebedPrimaryKey(79270L, 24L))).thenReturn(Optional.of(venta(6L)));
        doThrow(new GraphQLException("No autorizado")).when(seg).requireUsuarioORol(any(), any());

        assertThrows(GraphQLException.class, () -> resolver.reimprimirVenta(79270L, "ticket", null, 24L));
        verifyNoInteractions(printingService, facturaLegalGraphQL, ventaItemGraphQL);
    }

    @Test
    void sinImpresoraEnElServidorAvisaEnVezDeResponderTrue() {
        when(service.findById(new EmbebedPrimaryKey(79270L, 24L))).thenReturn(Optional.of(venta(6L)));
        when(ventaItemGraphQL.ventaItemListPorVentaId(79270L, 24L)).thenReturn(items());
        when(printingService.getPrintService(any())).thenReturn(null);

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> resolver.reimprimirVenta(79270L, "ticket-de-mi-pc", null, 24L));
        assertTrue(e.getMessage().contains("ticket-de-mi-pc"));
    }

    @Test
    void ventaInexistenteSinSucursalOSinCobroLanzaConMotivo() {
        assertThrows(GraphQLException.class, () -> resolver.reimprimirVenta(79270L, "ticket", null, 24L));
        assertThrows(GraphQLException.class, () -> resolver.reimprimirVenta(79270L, "ticket", null, null));
        Venta sinCobro = venta(6L);
        sinCobro.setCobro(null);
        when(service.findById(new EmbebedPrimaryKey(79270L, 24L))).thenReturn(Optional.of(sinCobro));
        GraphQLException e = assertThrows(GraphQLException.class, () -> resolver.reimprimirVenta(79270L, "ticket", null, 24L));
        assertTrue(e.getMessage().contains("cobro"));
        verifyNoInteractions(printingService);
    }

    @Test
    void conFacturaReimprimeLaFactura() throws Exception {
        Venta v = venta(6L);
        FacturaLegal factura = new FacturaLegal();
        factura.setId(513827L);
        when(service.findById(new EmbebedPrimaryKey(79270L, 24L))).thenReturn(Optional.of(v));
        when(facturaLegalGraphQL.facturaLegalPorVenta(79270L, 24L)).thenReturn(factura);
        when(facturaLegalGraphQL.reimprimirFacturaLegal(513827L, 24L, "ticket")).thenReturn(true);

        assertTrue(resolver.reimprimirVenta(79270L, "ticket", null, 24L));
        verifyNoInteractions(printingService);
    }

    @Test
    void sinCajaSoloPasaConElRol() throws Exception {
        Venta v = venta(6L);
        v.setCaja(null);
        when(service.findById(new EmbebedPrimaryKey(79270L, 24L))).thenReturn(Optional.of(v));
        when(ventaItemGraphQL.ventaItemListPorVentaId(79270L, 24L)).thenReturn(items());

        resolver.reimprimirVenta(79270L, "ticket", null, 24L);
        verify(seg).requireUsuarioORol(eq(Collections.emptyList()), eq(TesoreriaSecurityService.ANALISIS_DE_CAJA));
    }
}
