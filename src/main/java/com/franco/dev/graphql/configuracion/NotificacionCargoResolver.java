package com.franco.dev.graphql.configuracion;

import com.franco.dev.domain.configuracion.NotificacionCargo;
import com.franco.dev.service.configuracion.NotificacionCargoService;
import graphql.kickstart.tools.GraphQLResolver;
import org.springframework.stereotype.Component;

/** El nombre legible del aviso, sacado del catalogo. */
@Component
public class NotificacionCargoResolver implements GraphQLResolver<NotificacionCargo> {

    public String nombre(NotificacionCargo n) {
        String nombre = NotificacionCargoService.TIPOS_ASIGNABLES.get(n.getTipoNotificacion());
        return nombre != null ? nombre : n.getTipoNotificacion();
    }
}
