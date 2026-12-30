package com.franco.dev.service.sifen;

import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.enums.EstadoDE;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.domain.operaciones.enums.VentaEstado;
import com.franco.dev.repository.financiero.DocumentoElectronicoRepository.CancelacionPorReintentar;
import com.franco.dev.service.financiero.DocumentoElectronicoService;
import com.franco.dev.service.operaciones.VentaService;
import com.roshka.sifen.core.beans.response.RespuestaConsultaDE;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.UnexpectedRollbackException;

import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Una factura vigente con la venta cancelada se vuelve a cancelar en SIFEN, y solo en ese caso. */
class ReintentoCancelacionSchedulerTest {

    private static final long SUC = 24L;

    private final DocumentoElectronicoService documentos = mock(DocumentoElectronicoService.class);
    private final SifenService sifen = mock(SifenService.class);
    private final VentaService ventas = mock(VentaService.class);
    private ReintentoCancelacionScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new ReintentoCancelacionScheduler(documentos, sifen, ventas);
    }

    @Test
    void elBeanExisteSoloConLasDosPropiedadesPrendidas() {
        ApplicationContextRunner contexto = new ApplicationContextRunner()
                // Como singletons y no withBean: Spring no intenta inyectar los @Autowired de los mocks.
                .withInitializer(c -> {
                    c.getBeanFactory().registerSingleton("documentos", documentos);
                    c.getBeanFactory().registerSingleton("sifen", sifen);
                    c.getBeanFactory().registerSingleton("ventas", ventas);
                })
                .withUserConfiguration(ReintentoCancelacionScheduler.class);
        String reintento = "sifen.cancelacion.reintento.enabled=";

        contexto.run(c -> assertEquals(0, c.getBeansOfType(ReintentoCancelacionScheduler.class).size()));
        contexto.withPropertyValues("sifen.enabled=true", reintento + "false")
                .run(c -> assertEquals(0, c.getBeansOfType(ReintentoCancelacionScheduler.class).size()));
        contexto.withPropertyValues("sifen.enabled=false", reintento + "true")
                .run(c -> assertEquals(0, c.getBeansOfType(ReintentoCancelacionScheduler.class).size()));
        contexto.withPropertyValues("sifen.enabled=true", reintento + "true")
                .run(c -> assertEquals(1, c.getBeansOfType(ReintentoCancelacionScheduler.class).size()));
    }

    @Test
    void soloSeInsisteConFallasDeSifen() {
        assertEquals(Arrays.asList("0100", "3590", "0160"), ReintentoCancelacionScheduler.CODIGOS_REINTENTABLES);
    }

    @Test
    void aprobadaYEncontradaEnSifenSeDaDeBaja() {
        pendientes(fila(1, "APROBADO"));
        sifenResponde("0422");
        Venta venta = venta(1, VentaEstado.CANCELADA);

        scheduler.reintentar();

        InOrder orden = inOrder(sifen, ventas);
        orden.verify(sifen).consultarDE("cdc1");
        orden.verify(ventas).darDeBajaFactura(venta, false);
    }

    @Test
    void yaCanceladaEnSifenSeInactivaSinConsultarla() {
        pendientes(fila(1, "CANCELADO"));
        Venta venta = venta(1, VentaEstado.CANCELADA);

        scheduler.reintentar();

        verify(sifen, never()).consultarDE(anyString());
        verify(ventas).darDeBajaFactura(venta, false);
    }

    @Test
    void siReactivaronLaVentaNoSeToca() {
        pendientes(fila(1, "APROBADO"));
        sifenResponde("0422");
        venta(1, VentaEstado.CONCLUIDA);

        scheduler.reintentar();

        verify(ventas, never()).darDeBajaFactura(any(), anyBoolean());
    }

    @Test
    void siSifenNoEncuentraElCdcNoSeInactivaYSigueConLaOtra() {
        pendientes(fila(1, "APROBADO"), fila(2, "CANCELADO"));
        sifenResponde("0420");
        Venta primera = venta(1, VentaEstado.CANCELADA);
        Venta segunda = venta(2, VentaEstado.CANCELADA);

        scheduler.reintentar();

        verify(ventas, never()).darDeBajaFactura(primera, false);
        verify(ventas).darDeBajaFactura(segunda, false);
    }

    @Test
    void siSifenNoRespondeSeCortaLaCorrida() {
        pendientes(fila(1, "APROBADO"), fila(2, "APROBADO"));
        when(sifen.consultarDE(anyString())).thenThrow(new RuntimeException("timeout"));

        scheduler.reintentar();

        verify(sifen).consultarDE("cdc1");
        verify(sifen, never()).consultarDE("cdc2");
        verify(ventas, never()).darDeBajaFactura(any(), anyBoolean());
    }

    @Test
    void siTrasLaConsultaQuedaRechazadoNoSeInactiva() {
        pendientes(fila(1, "APROBADO"));
        sifenResponde("0422");
        documentoEn(EstadoDE.RECHAZADO);
        venta(1, VentaEstado.CANCELADA);

        scheduler.reintentar();

        verify(ventas, never()).darDeBajaFactura(any(), anyBoolean());
    }

    @Test
    void siNoSePuedeGuardarLaConsultaDeUnaSigueConLaOtra() {
        pendientes(fila(1, "APROBADO"), fila(2, "APROBADO"));
        sifenResponde("0422");
        when(sifen.consultarDE("cdc1")).thenThrow(new UnexpectedRollbackException("rollback-only"));
        Venta segunda = venta(2, VentaEstado.CANCELADA);

        scheduler.reintentar();

        verify(ventas).darDeBajaFactura(segunda, false);
    }

    @Test
    void siFallaUnaSigueConLaSiguiente() {
        pendientes(fila(1, "APROBADO"), fila(2, "APROBADO"));
        sifenResponde("0422");
        Venta primera = venta(1, VentaEstado.CANCELADA);
        Venta segunda = venta(2, VentaEstado.CANCELADA);
        doThrow(new RuntimeException("dos facturas")).when(ventas).darDeBajaFactura(primera, false);

        scheduler.reintentar();

        verify(ventas).darDeBajaFactura(segunda, false);
    }

    private void pendientes(CancelacionPorReintentar... filas) {
        when(documentos.findCancelacionesPorReintentar(ReintentoCancelacionScheduler.CODIGOS_REINTENTABLES))
                .thenReturn(Arrays.asList(filas));
    }

    private void sifenResponde(String codigo) {
        RespuestaConsultaDE respuesta = mock(RespuestaConsultaDE.class);
        when(respuesta.getdCodRes()).thenReturn(codigo);
        when(sifen.consultarDE(anyString())).thenReturn(respuesta);
        documentoEn(EstadoDE.APROBADO);
    }

    private void documentoEn(EstadoDE estado) {
        DocumentoElectronico de = new DocumentoElectronico();
        de.setEstado(estado);
        when(documentos.findByCdc(anyString())).thenReturn(Optional.of(de));
    }

    private Venta venta(long id, VentaEstado estado) {
        Venta venta = new Venta();
        venta.setId(id);
        venta.setSucursalId(SUC);
        venta.setEstado(estado);
        when(ventas.findByIdAndSucursalId(id, SUC)).thenReturn(venta);
        return venta;
    }

    private static CancelacionPorReintentar fila(long ventaId, String estado) {
        CancelacionPorReintentar fila = mock(CancelacionPorReintentar.class);
        when(fila.getVentaId()).thenReturn(ventaId);
        when(fila.getSucursalId()).thenReturn(SUC);
        when(fila.getCdc()).thenReturn("cdc" + ventaId);
        when(fila.getEstado()).thenReturn(estado);
        return fila;
    }
}
