package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.LoteDE;
import com.franco.dev.graphql.financiero.resolver.LoteDEResolver;
import com.franco.dev.service.financiero.DocumentoElectronicoService;
import com.franco.dev.service.financiero.FacturacionSecurityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

/**
 * La PK de lote_de es (id, sucursal_id) y el mismo id se repite entre sucursales: los documentos de un
 * lote se piden siempre por lote y sucursal. Antes, LoteDE.documentosElectronicos pedia solo por id.
 */
class DocumentosPorLoteTest {

    @Mock private DocumentoElectronicoService documentoElectronicoService;
    @Mock private FacturacionSecurityService facturacionSeg;

    @InjectMocks private DocumentoElectronicoGraphQL graphQL;
    @InjectMocks private LoteDEResolver loteResolver;

    private AutoCloseable mocks;
    private final List<DocumentoElectronico> documentos = Collections.singletonList(new DocumentoElectronico());

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        when(documentoElectronicoService.findByLoteDeIdAndSucursalId(38461L, 24L)).thenReturn(documentos);
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    @Test
    void laQueryPidePorLoteYSucursal() {
        assertSame(documentos, graphQL.documentoElectronicosPorLote(38461L, 24L));
        verify(facturacionSeg).requireVerSifen();
    }

    @Test
    void elCampoDelLotePidePorSuSucursal() {
        LoteDE lote = new LoteDE();
        lote.setId(38461L);
        lote.setSucursalId(24L);
        assertSame(documentos, loteResolver.documentosElectronicos(lote));
        verify(facturacionSeg).requireVerSifen();
        verify(documentoElectronicoService).findByLoteDeIdAndSucursalId(38461L, 24L);
    }

    @Test
    void elCampoDelLoteExigeVerSifen() {
        doThrow(new graphql.GraphQLException("No autorizado")).when(facturacionSeg).requireVerSifen();
        LoteDE lote = new LoteDE();
        lote.setId(38461L);
        lote.setSucursalId(24L);
        org.junit.jupiter.api.Assertions.assertThrows(graphql.GraphQLException.class,
                () -> loteResolver.documentosElectronicos(lote));
        verifyNoInteractions(documentoElectronicoService);
    }
}
