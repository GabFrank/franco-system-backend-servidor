package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.VentaCreditoCuota;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.CambioService;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.financiero.VentaCreditoCuotaService;
import com.franco.dev.service.financiero.VentaCreditoService;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.utils.ImageService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pagaré de la venta a crédito: "Imprimir desde esta PC" (ticketVentaCredito) lo escribe en memoria con el
 * mismo acceso que imprimirVentaCredito, y por servidor sin la impresora sigue diciendo "Error al imprimir".
 */
class VentaCreditoImprimirTest {

    private final VentaCreditoService service = mock(VentaCreditoService.class);
    private final VentaCreditoCuotaService cuotaService = mock(VentaCreditoCuotaService.class);
    private final SucursalService sucursalService = mock(SucursalService.class);
    private final CambioService cambioService = mock(CambioService.class);
    private final VentaItemService ventaItemService = mock(VentaItemService.class);
    private final ImageService imageService = mock(ImageService.class);

    @TempDir
    Path imagenes;

    private VentaCreditoGraphQL resolver(String... roles) {
        VentaCreditoGraphQL r = new ObjenesisStd().newInstance(VentaCreditoGraphQL.class);
        ReflectionTestUtils.setField(r, "seg", new TesoreriaSecurityFalso(1L, roles));
        ReflectionTestUtils.setField(r, "service", service);
        ReflectionTestUtils.setField(r, "ventaCreditoCuotaService", cuotaService);
        ReflectionTestUtils.setField(r, "sucursalService", sucursalService);
        ReflectionTestUtils.setField(r, "cambioService", cambioService);
        ReflectionTestUtils.setField(r, "ventaItemService", ventaItemService);
        ReflectionTestUtils.setField(r, "imageService", imageService);
        return r;
    }

    private static Persona persona(String nombre) {
        Persona p = new Persona();
        p.setNombre(nombre);
        p.setDocumento("1234567");
        return p;
    }

    private VentaCredito ventaCredito() throws Exception {
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png",
                new File(imagenes.toFile(), "logo.png"));
        when(imageService.getImagePath()).thenReturn(imagenes.toString() + File.separator);
        when(sucursalService.findById(any())).thenReturn(Optional.empty());
        when(cambioService.findLastValorEnGsByMonedaIdOrDefault(anyLong(), anyDouble())).thenReturn(1.0);
        when(ventaItemService.findByVentaId(any(), any())).thenReturn(Collections.emptyList());

        Usuario cajero = new Usuario();
        cajero.setPersona(persona("CAJERO"));
        Cliente cliente = new Cliente();
        cliente.setPersona(persona("CLIENTE DE PRUEBA"));
        Venta venta = new Venta();
        venta.setId(79270L);
        venta.setSucursalId(24L);
        venta.setUsuario(cajero);
        venta.setCliente(cliente);
        venta.setCreadoEn(LocalDateTime.of(2026, 12, 14, 10, 0));
        venta.setTotalGs(50000.0);
        venta.setTotalRs(0.0);
        venta.setTotalDs(0.0);
        VentaCredito vc = new VentaCredito();
        vc.setId(5L);
        vc.setSucursalId(24L);
        vc.setVenta(venta);
        VentaCreditoCuota cuota = new VentaCreditoCuota();
        cuota.setValor(50000.0);
        cuota.setVencimiento(LocalDateTime.of(2027, 1, 14, 0, 0));
        when(service.findById(new EmbebedPrimaryKey(5L, 24L))).thenReturn(Optional.of(vc));
        when(cuotaService.findByVentaCreditoId(5L, 24L)).thenReturn(Collections.singletonList(cuota));
        return vc;
    }

    @Test
    void desdeEstaPcEscribeElPagareSinBuscarImpresoraYSinCerrarElDestino() throws Exception {
        ventaCredito();
        ByteArrayOutputStream out = new ByteArrayOutputStream() {
            @Override
            public void close() {
                fail("el destino es de quien lo abrió");
            }
        };
        resolver("ADMIN").ticketVentaCredito(5L, 24L, out);

        String texto = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        assertTrue(texto.contains("PAGARE A LA ORDEN"), texto);
        assertTrue(texto.contains("CLIENTE DE PRUEBA"), texto);
        assertTrue(texto.contains("Venta: 79270"), texto);
    }

    @Test
    void numeraLosPagaresDesdeUno() throws Exception {
        ventaCredito();
        VentaCreditoCuota segunda = new VentaCreditoCuota();
        segunda.setValor(25000.0);
        segunda.setVencimiento(LocalDateTime.of(2027, 2, 14, 0, 0));
        VentaCreditoCuota primera = new VentaCreditoCuota();
        primera.setValor(25000.0);
        primera.setVencimiento(LocalDateTime.of(2027, 1, 14, 0, 0));
        when(cuotaService.findByVentaCreditoId(5L, 24L)).thenReturn(Arrays.asList(primera, segunda));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        resolver("ADMIN").ticketVentaCredito(5L, 24L, out);

        String texto = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        assertTrue(texto.contains("PAGARE A LA ORDEN 1/2"), texto);
        assertTrue(texto.contains("PAGARE A LA ORDEN 2/2"), texto);
    }

    @Test
    void desdeEstaPcSinAdminSeRechazaSinBuscarNiEscribir() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> resolver("COBRAR CONVENIO").ticketVentaCredito(5L, 24L, out));
        assertTrue(e.getMessage().contains("No autorizado"), e.getMessage());
        verifyNoInteractions(service, cuotaService);
        assertEquals(0, out.size());
    }

    @Test
    void desdeEstaPcVentaInexistenteDiceNoEncontrada() {
        when(service.findById(any())).thenReturn(Optional.empty());
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> resolver("ADMIN").ticketVentaCredito(5L, 24L, new ByteArrayOutputStream()));
        assertEquals("Venta credito no encontrada", e.getMessage());
    }

    @Test
    void porServidorSinLaImpresoraSigueDiciendoErrorAlImprimir() throws Exception {
        ventaCredito();
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> resolver("ADMIN").imprimirVentaCredito(5L, 24L, "COLA-QUE-NO-EXISTE-VC"));
        assertEquals("Error al imprimir", e.getMessage());
    }
}
