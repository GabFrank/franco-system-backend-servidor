package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.dto.CobroConvenioCliente;
import com.franco.dev.service.financiero.CobroConvenioGrupoService;
import com.franco.dev.service.personas.ConvenioSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** Cobro por grupo de convenio (#735). Vista previa y cobro piden COBRAR CONVENIO (o ADMIN). */
@Component
@AllArgsConstructor
public class CobroConvenioGrupoGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final CobroConvenioGrupoService service;
    private final ConvenioSecurityService seg;

    public List<CobroConvenioCliente> cobroConvenioPreview(Long grupoConvenioId, Boolean soloPrincipal) {
        seg.requireAnyRole(ConvenioSecurityService.COBRAR);
        return service.preview(grupoConvenioId, !Boolean.FALSE.equals(soloPrincipal));
    }

    public List<CobroConvenioCliente> cobrarConvenioPorGrupo(Long grupoConvenioId, List<Long> clienteIds, Boolean soloPrincipal) {
        seg.requireAnyRole(ConvenioSecurityService.COBRAR);
        return service.cobrar(grupoConvenioId, clienteIds, !Boolean.FALSE.equals(soloPrincipal));
    }
}
