package com.franco.dev.graphql.financiero;

import com.franco.dev.service.financiero.CobroConvenioGrupoService;
import com.franco.dev.service.personas.ConvenioSecurityFalso;
import com.franco.dev.service.personas.ConvenioSecurityService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** #735: la vista previa y el cobro por grupo piden COBRAR CONVENIO (o ADMIN). */
class CobroConvenioGrupoSeguridadTest {

    private final CobroConvenioGrupoService service = mock(CobroConvenioGrupoService.class);

    private CobroConvenioGrupoGraphQL resolver(String... roles) {
        return new CobroConvenioGrupoGraphQL(service, new ConvenioSecurityFalso(roles));
    }

    @Test
    void sinCobrarConvenioSeRechaza() {
        CobroConvenioGrupoGraphQL r = resolver("VER USUARIOS");
        assertThrows(GraphQLException.class, () -> r.cobroConvenioPreview(3L, true));
        assertThrows(GraphQLException.class, () -> r.cobrarConvenioPorGrupo(3L, Collections.singletonList(5L), true));
        verifyNoInteractions(service);
    }

    @Test
    void conCobrarConvenioLlamaAlService() {
        CobroConvenioGrupoGraphQL r = resolver(ConvenioSecurityService.COBRAR);
        r.cobroConvenioPreview(3L, null);
        verify(service).preview(3L, true);
        r.cobrarConvenioPorGrupo(3L, Collections.singletonList(5L), false);
        verify(service).cobrar(3L, Collections.singletonList(5L), false);
    }
}
