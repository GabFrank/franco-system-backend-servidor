package com.franco.dev.graphql.operaciones.compras;

import com.franco.dev.service.operaciones.compras.ComprasMobileService;
import graphql.kickstart.tools.GraphQLResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/** Las sugerencias de un renglón pendiente: van aparte porque cuestan varias búsquedas y no todos las piden. */
@Component
public class RenglonPendienteFacturaResolver implements GraphQLResolver<RenglonPendienteFactura> {

    private static final Logger log = LoggerFactory.getLogger(RenglonPendienteFacturaResolver.class);

    @Autowired private ComprasMobileService service;

    public List<SugerenciaProductoMobile> sugerencias(RenglonPendienteFactura r) {
        if (Boolean.TRUE.equals(r.getDescartado())) return Collections.emptyList();
        try {
            return service.sugerenciasDePendiente(r.getId());
        } catch (RuntimeException e) {
            // Ayudan, pero no pueden impedir ver ni cargar el renglón: queda el buscador
            log.warn("No se pudieron armar sugerencias para el renglón pendiente {}: {}", r.getId(), e.getMessage());
            return Collections.emptyList();
        }
    }
}
