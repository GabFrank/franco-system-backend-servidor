package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.LoteDE;
import com.franco.dev.domain.financiero.NotaRemision;
import com.franco.dev.domain.financiero.NotaRemisionItem;
import com.franco.dev.domain.financiero.TimbradoDetalle;
import com.franco.dev.domain.financiero.enums.EstadoDE;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.DocumentoElectronicoService;
import com.franco.dev.service.financiero.FacturacionSecurityService;
import com.franco.dev.service.financiero.NotaRemisionService;
import com.franco.dev.service.financiero.TimbradoDetalleService;
import com.franco.dev.service.sifen.SifenEnvioSincronoService;
import com.franco.dev.service.sifen.SifenNotaRemisionBuilder;
import com.franco.dev.service.sifen.SifenService;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Reenviar una remisión que SIFEN rechazó al procesar su lote mandaba el mismo XML, que se rechazaba otra
 * vez (#770). Ahora se arma de nuevo, como la nota de crédito desde #768, salvo cuando el rechazo no
 * prueba que la SET no tenga el documento.
 */
class NotaRemisionReenvioRegeneraTest {

    @Mock private FacturacionSecurityService seg;
    @Mock private NotaRemisionService service;
    @Mock private DocumentoElectronicoService documentoElectronicoService;
    @Mock private TimbradoDetalleService timbradoDetalleService;
    @Mock private SucursalService sucursalService;
    @Mock private SifenService sifenService;
    @Mock private SifenEnvioSincronoService envioSincronoService;

    @InjectMocks private NotaRemisionGraphQL resolver;

    private AutoCloseable mocks;
    private final NotaRemision nota = new NotaRemision();

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        nota.setId(3L);
        nota.setSucursalId(1L);
        nota.setTimbradoDetalleId(105L);
        nota.setActivo(true);
        when(service.findByIdAndSucursalId(3L, 1L)).thenReturn(Optional.of(nota));
        when(service.findItems(3L, 1L)).thenReturn(Collections.singletonList(new NotaRemisionItem()));
        when(timbradoDetalleService.findByIdAndSucursalId(105L, 1L)).thenReturn(Optional.of(new TimbradoDetalle()));
        when(sucursalService.findById(1L)).thenReturn(Optional.of(new Sucursal()));
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    private DocumentoElectronico deDeLaNota(EstadoDE estado, String codigo) {
        DocumentoElectronico de = new DocumentoElectronico();
        de.setId(195927L);
        de.setSucursalId(1L);
        de.setNotaRemisionId(3L);
        de.setEstado(estado);
        de.setCodigoRespuestaSifen(codigo);
        when(documentoElectronicoService.findByNotaRemisionId(3L, 1L)).thenReturn(Optional.of(de));
        return de;
    }

    @Test
    void unRechazoDelLoteSeArmaDeNuevoYSeEnvia() throws Exception {
        DocumentoElectronico rechazado = deDeLaNota(EstadoDE.RECHAZADO, "2441");
        DocumentoElectronico nuevo = new DocumentoElectronico();
        when(sifenService.regenerarDocumentoElectronicoNotaRemision(same(rechazado), same(nota), anyList(), any(), any(), any()))
                .thenReturn(nuevo);

        resolver.reenviarNotaRemision(3L, 1L);

        verify(envioSincronoService).generarYEnviarSincrono(nuevo);
        verify(envioSincronoService, never()).generarYEnviarSincrono(rechazado);
    }

    @Test
    void generarYEnviarSobreUnRechazadoTambienLoArmaDeNuevo() throws Exception {
        DocumentoElectronico rechazado = deDeLaNota(EstadoDE.RECHAZADO, "2441");
        DocumentoElectronico nuevo = new DocumentoElectronico();
        when(sifenService.regenerarDocumentoElectronicoNotaRemision(same(rechazado), same(nota), anyList(), any(), any(), any()))
                .thenReturn(nuevo);

        resolver.generarYEnviarNotaRemision(3L, 1L);

        verify(envioSincronoService).generarYEnviarSincrono(nuevo);
        verify(sifenService, never()).crearDocumentoElectronicoNotaRemision(any(), any(), any(), any(), any());
    }

    @Test
    void sinPruebaDeQueLaSetNoLoTieneSeReenviaElMismo() throws Exception {
        for (String codigo : new String[]{"1001", "1002", "0420", "0421", null}) {
            DocumentoElectronico de = deDeLaNota(EstadoDE.RECHAZADO, codigo);

            resolver.reenviarNotaRemision(3L, 1L);
            resolver.generarYEnviarNotaRemision(3L, 1L);

            verify(envioSincronoService, times(2)).generarYEnviarSincrono(de);
        }
        verify(sifenService, never()).regenerarDocumentoElectronicoNotaRemision(any(), any(), anyList(), any(), any(), any());
    }

    @Test
    void pendienteOEnLoteNoSeArmanDeNuevo() throws Exception {
        for (EstadoDE estado : new EstadoDE[]{EstadoDE.PENDIENTE, EstadoDE.EN_LOTE}) {
            DocumentoElectronico de = deDeLaNota(estado, null);

            resolver.reenviarNotaRemision(3L, 1L);

            verify(envioSincronoService).generarYEnviarSincrono(de);
        }
        verify(sifenService, never()).regenerarDocumentoElectronicoNotaRemision(any(), any(), anyList(), any(), any(), any());
    }

    @Test
    void siYaLaEstaReenviandoOtroNoSeEnvia() throws Exception {
        deDeLaNota(EstadoDE.RECHAZADO, "2441");
        when(sifenService.regenerarDocumentoElectronicoNotaRemision(any(), any(), anyList(), any(), any(), any()))
                .thenThrow(new IllegalStateException("La nota de remisión ya se está reenviando: actualizá la lista"));

        GraphQLException e = assertThrows(GraphQLException.class, () -> resolver.reenviarNotaRemision(3L, 1L));

        assertTrue(e.getMessage().contains("ya se está reenviando"), e.getMessage());
        verify(envioSincronoService, never()).generarYEnviarSincrono(any());
    }

    // ---- SifenService.regenerarDocumentoElectronicoNotaRemision ----

    private SifenService sifen(boolean reclamado, SifenNotaRemisionBuilder builder) {
        SifenService s = new ObjenesisStd().newInstance(SifenService.class);
        DocumentoElectronicoService des = mock(DocumentoElectronicoService.class);
        when(des.reclamarRechazado(195927L, 1L)).thenReturn(reclamado);
        ReflectionTestUtils.setField(s, "documentoElectronicoService", des);
        ReflectionTestUtils.setField(s, "notaRemisionBuilder", builder);
        return s;
    }

    private static DocumentoElectronico rechazadoConLote() {
        DocumentoElectronico de = new DocumentoElectronico();
        de.setId(195927L);
        de.setSucursalId(1L);
        de.setEstado(EstadoDE.RECHAZADO);
        de.setCodigoRespuestaSifen("2441");
        de.setMensajeRespuestaSifen("El CDC asociado no corresponde al receptor");
        de.setFechaRecepcionSifen(java.time.LocalDateTime.now());
        de.setUrlQr("https://ekuatia.set.gov.py/consultas/qr?viejo");
        LoteDE lote = new LoteDE();
        lote.setId(70019L);
        de.setLoteDe(lote);
        return de;
    }

    @Test
    void alArmarDeNuevoSeSueltaElLoteViejoYLaRespuesta() {
        DocumentoElectronico bloqueado = rechazadoConLote();
        SifenNotaRemisionBuilder builder = mock(SifenNotaRemisionBuilder.class);
        // corta justo despues de limpiar: lo que se mira es el estado de la fila
        when(builder.construir(any(), anyList(), any(), any(), any(), any(), any())).thenThrow(new RuntimeException("corte"));
        SifenService s = sifen(true, builder);

        RuntimeException e = assertThrows(RuntimeException.class, () -> s.regenerarDocumentoElectronicoNotaRemision(
                bloqueado, nota, Collections.singletonList(new NotaRemisionItem()), new TimbradoDetalle(), new Sucursal(), null));

        assertEquals("corte", e.getMessage());
        assertNull(bloqueado.getLoteDeId());
        assertNull(bloqueado.getLoteDe());
        assertNull(bloqueado.getFechaRecepcionSifen());
        assertNull(bloqueado.getCodigoRespuestaSifen());
        assertNull(bloqueado.getMensajeRespuestaSifen());
        assertNull(bloqueado.getUrlQr());
    }

    /** Dos clics en Reenviar: solo uno consigue pasarlo a PENDIENTE en la base; el otro no arma un segundo CDC. */
    @Test
    void siOtroReenvioYaLoReclamoNoSeToca() {
        DocumentoElectronico bloqueado = rechazadoConLote();
        SifenNotaRemisionBuilder builder = mock(SifenNotaRemisionBuilder.class);
        SifenService s = sifen(false, builder);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> s.regenerarDocumentoElectronicoNotaRemision(
                bloqueado, nota, Collections.singletonList(new NotaRemisionItem()), new TimbradoDetalle(), new Sucursal(), null));

        assertTrue(e.getMessage().contains("ya se está reenviando"), e.getMessage());
        assertEquals(70019L, bloqueado.getLoteDeId());
        verifyNoInteractions(builder);
    }
}
