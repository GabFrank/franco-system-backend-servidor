package com.franco.dev.graphql.personas.resolver;

import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.service.personas.GrupoConvenioService;
import graphql.kickstart.tools.GraphQLResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@AllArgsConstructor
public class GrupoConvenioResolver implements GraphQLResolver<GrupoConvenio> {

    private final GrupoConvenioService service;

    public Integer cantidadClientes(GrupoConvenio g) {
        return (int) service.cantidadClientes(g.getId());
    }
}
