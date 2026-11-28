package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.OperacionFinanciera;
import com.franco.dev.repository.financiero.OperacionFinancieraRepository;
import com.franco.dev.service.financiero.OperacionFinancieraService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** El detalle y el listado de operaciones financieras respetan el acceso por caja, como el resto de la caja mayor. */
class OperacionFinancieraLecturaPorCajaTest {

    private static final Long CAJA_A = 10L;
    private static final Long CAJA_B = 20L;

    private OperacionFinancieraService service;
    private TesoreriaSecurityService seg;
    private OperacionFinancieraGraphQL graphQL;

    @BeforeEach
    void setUp() {
        service = mock(OperacionFinancieraService.class);
        seg = mock(TesoreriaSecurityService.class);
        graphQL = new OperacionFinancieraGraphQL(service, null, null, null, null, null, seg, null, null);
    }

    private static CajaVirtual caja(Long id) {
        CajaVirtual c = new CajaVirtual();
        c.setId(id);
        return c;
    }

    private OperacionFinanciera operacion(Long id, Long origen, Long destino) {
        OperacionFinanciera op = new OperacionFinanciera();
        op.setId(id);
        if (origen != null) op.setCajaMayorOrigen(caja(origen));
        if (destino != null) op.setCajaMayorDestino(caja(destino));
        when(service.porId(id)).thenReturn(op);
        return op;
    }

    @Test
    void sinRolDeTesoreriaRechazaAntesDeLeer() {
        doThrow(new GraphQLException("No autorizado")).when(seg).requireVer();
        assertThrows(GraphQLException.class, () -> graphQL.operacionFinanciera(1L));
        verify(service, never()).porId(anyLong());
    }

    @Test
    void conAccesoALaCajaDeOrigenDevuelve() {
        OperacionFinanciera op = operacion(1L, CAJA_A, null);
        when(seg.puedeLeerCaja(CAJA_A)).thenReturn(true);
        assertSame(op, graphQL.operacionFinanciera(1L));
    }

    @Test
    void unaTransferenciaLaVeQuienLeeSoloLaCajaQueRecibe() {
        OperacionFinanciera op = operacion(2L, CAJA_A, CAJA_B);
        when(seg.puedeLeerCaja(CAJA_A)).thenReturn(false);
        when(seg.puedeLeerCaja(CAJA_B)).thenReturn(true);
        assertSame(op, graphQL.operacionFinanciera(2L));
    }

    @Test
    void sinAccesoANingunaDeSusCajasRechaza() {
        operacion(3L, CAJA_A, CAJA_B);
        GraphQLException e = assertThrows(GraphQLException.class, () -> graphQL.operacionFinanciera(3L));
        assertTrue(e.getMessage().contains("No tenes acceso a esta caja"), e.getMessage());
    }

    @Test
    void unaSoloBancariaSigueConElRol() {
        OperacionFinanciera op = operacion(4L, null, null);
        assertSame(op, graphQL.operacionFinanciera(4L));
        verify(seg, never()).puedeLeerCaja(any());
    }

    @Test
    void unProcesoDeSistemaPasa() {
        OperacionFinanciera op = operacion(5L, CAJA_A, null);
        when(seg.esProcesoDeSistema()).thenReturn(true);
        assertSame(op, graphQL.operacionFinanciera(5L));
    }

    @Test
    void siNoExisteDevuelveNull() {
        assertNull(graphQL.operacionFinanciera(99L));
    }

    @Test
    void elListadoFiltraPorLasCajasVisibles() {
        when(seg.cajasVisiblesIds()).thenReturn(Collections.singletonList(CAJA_A));
        graphQL.operacionesFinancieras(0, 10);
        verify(service).findAll(Collections.singletonList(CAJA_A), PageRequest.of(0, 10));
    }

    @Test
    void elServicioUsaFindVisiblesConLasCajasYSinCajasDejaSoloLasBancarias() {
        OperacionFinancieraRepository repo = mock(OperacionFinancieraRepository.class);
        OperacionFinancieraService real = mock(OperacionFinancieraService.class, Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(real, "repository", repo);
        PageRequest pagina = PageRequest.of(0, 10);
        when(repo.findVisibles(any(), any())).thenReturn(Page.empty());
        when(repo.findAllByOrderByCreadoEnDescIdDesc(any())).thenReturn(Page.empty());

        real.findAll(null, pagina);
        verify(repo).findAllByOrderByCreadoEnDescIdDesc(pagina);

        real.findAll(Arrays.asList(CAJA_A, CAJA_B), pagina);
        verify(repo).findVisibles(Arrays.asList(CAJA_A, CAJA_B), pagina);

        real.findAll(Collections.emptyList(), pagina);
        verify(repo).findVisibles(Collections.singletonList(-1L), pagina);
    }
}
