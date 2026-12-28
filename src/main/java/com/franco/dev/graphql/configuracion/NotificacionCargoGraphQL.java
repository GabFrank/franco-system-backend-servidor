package com.franco.dev.graphql.configuracion;

import com.franco.dev.domain.configuracion.NotificacionCargo;
import com.franco.dev.graphql.configuracion.model.TipoNotificacionAsignable;
import com.franco.dev.service.configuracion.NotificacionCargoService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Avisos push por cargo, configurados desde la lista de Cargos del
 * escritorio. Leer y escribir es de RRHH GESTIONAR, como el ABM de cargos.
 */
@Component
public class NotificacionCargoGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    static final String ROL = "RRHH GESTIONAR";

    @Autowired
    private TesoreriaSecurityService seg;

    @Autowired
    private NotificacionCargoService service;

    public List<TipoNotificacionAsignable> tiposNotificacionAsignables() {
        seg.requireAnyRole(ROL);
        return NotificacionCargoService.TIPOS_ASIGNABLES.entrySet().stream()
                .map(e -> new TipoNotificacionAsignable(e.getKey(), e.getValue()))
                .collect(Collectors.toList());
    }

    public List<NotificacionCargo> notificacionesPorCargo(Long cargoId) {
        seg.requireAnyRole(ROL);
        return service.listarPorCargo(cargoId);
    }

    public NotificacionCargo agregarNotificacionCargo(Long cargoId, String tipoNotificacion, Long roleId) {
        seg.requireAnyRole(ROL);
        Long creador = seg.requireUsuarioDeSesion().getId();
        return service.agregar(cargoId, tipoNotificacion, roleId, creador);
    }

    public Boolean quitarNotificacionCargo(Long id) {
        seg.requireAnyRole(ROL);
        return service.quitar(id);
    }
}
