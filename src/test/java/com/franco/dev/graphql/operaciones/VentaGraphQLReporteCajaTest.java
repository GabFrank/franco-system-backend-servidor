package com.franco.dev.graphql.operaciones;

import com.franco.dev.domain.financiero.Conteo;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.repository.operaciones.VentaRepository;
import com.franco.dev.service.financiero.ConteoService;
import com.franco.dev.service.financiero.PdvCajaService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.impresion.DatosCajaReporte;
import com.franco.dev.service.impresion.ImpresionService;
import com.franco.dev.service.operaciones.VentaService;
import com.franco.dev.service.empresarial.SucursalService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.data.domain.PageImpl;

import java.time.LocalDateTime;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Reporte PDF de ventas de una caja: el bloque «Caja» lleva los números de la pestaña y nunca mezcla sucursales. */
class VentaGraphQLReporteCajaTest {

    @Mock private VentaService service;
    @Mock private VentaRepository repository;
    @Mock private PdvCajaService pdvCajaService;
    @Mock private ConteoService conteoService;
    @Mock private ImpresionService impresionService;
    @Mock private TesoreriaSecurityService seg; // sin stub: deja pasar
    @Mock private SucursalService sucursalService; // nombre de la sucursal del filtro
    @Mock private com.franco.dev.service.financiero.MonedaDeSalidaService monedaDeSalidaService; // sin moneda: Gs
    @InjectMocks private VentaGraphQL resolver;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(service.getRepository()).thenReturn(repository);
        when(sucursalService.findById(any())).thenReturn(java.util.Optional.empty());
        when(service.onGenericSearch(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any())).thenReturn(new PageImpl<>(Collections.emptyList()));
        when(impresionService.imprimirReporteGenericVentas(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any())).thenReturn("PDF");
    }

    private String reporte(Long idCaja, Long sucId) {
        return resolver.reporteGenericVentas(null, idCaja, sucId, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    private DatosCajaReporte datosEnviados() {
        ArgumentCaptor<DatosCajaReporte> captor = ArgumentCaptor.forClass(DatosCajaReporte.class);
        verify(impresionService).imprimirReporteGenericVentas(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), captor.capture(), any());
        return captor.getValue();
    }

    @Test
    void cajaSinSucursalSeRechazaSinConsultar() {
        assertThrows(GraphQLException.class, () -> reporte(1461L, null));
        verify(service, never()).onGenericSearch(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any());
    }

    /** El PDF de una caja lleva sus conteos y su balance: el mismo acceso que su lista de ventas. */
    @Test
    void cajaAjenaSinRolSeRechazaSinArmarElReporte() {
        PdvCaja caja = new PdvCaja();
        caja.setId(1461L);
        caja.setSucursalId(23L);
        when(pdvCajaService.findById(1461L, 23L)).thenReturn(caja);
        doThrow(new GraphQLException("No autorizado")).when(seg).requireUsuarioORol(any(), any());
        assertThrows(GraphQLException.class, () -> reporte(1461L, 23L));
        verify(service, never()).onGenericSearch(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any());
        verifyNoInteractions(impresionService, conteoService);
    }

    @Test
    void sinCajaNoHayBloqueNiSeLeeCaja() {
        assertEquals("PDF", reporte(null, 23L));
        assertNull(datosEnviados());
        verifyNoInteractions(pdvCajaService, conteoService, seg);
    }

    @Test
    void cajaQueElCentralNoTieneSaleSinBloque() {
        when(pdvCajaService.findById(1461L, 23L)).thenReturn(null);
        assertEquals("PDF", reporte(1461L, 23L));
        assertNull(datosEnviados());
    }

    @Test
    void conCajaPasaConteosPorMonedaYElTotalDelBalance() {
        Conteo apertura = new Conteo();
        apertura.setId(10L);
        apertura.setSucursalId(23L);
        PdvCaja caja = new PdvCaja();
        caja.setId(1461L);
        caja.setSucursalId(23L);
        caja.setFechaApertura(LocalDateTime.of(2026, 4, 4, 8, 20));
        caja.setConteoApertura(apertura);
        when(pdvCajaService.findById(1461L, 23L)).thenReturn(caja);
        when(conteoService.getTotalPorMoneda(10L, 1L, 23L)).thenReturn(2021000.0);
        when(conteoService.getTotalPorMoneda(10L, 2L, 23L)).thenReturn(null); // sin billetes de esa moneda
        when(conteoService.getTotalPorMoneda(10L, 3L, 23L)).thenReturn(0.0);
        Object[] fila = new Object[16];
        fila[15] = 5226500.0; // totalGeneral del balance de la pestaña
        when(repository.sumarioVentasPorCajaAndSurusal(1461L, 23L)).thenReturn(Collections.singletonList(fila));

        reporte(1461L, 23L);

        DatosCajaReporte d = datosEnviados();
        assertEquals("1461", d.getCajaId());
        assertEquals("Abierta", d.getFechaCierre());
        assertTrue(d.getMontoApertura().startsWith("Gs. 2") && d.getMontoApertura().contains("Rs. 0"),
                d.getMontoApertura());
        assertTrue(d.getTotalVentas().replaceAll("\\D", "").equals("5226500"), d.getTotalVentas());
        assertEquals("—", d.getCajero(), "caja sin usuario no rompe");
    }
}
