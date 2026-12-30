package com.franco.dev.fmc.service;

import com.franco.dev.service.configuracion.NotificacionCargoService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class NotificationRoleService {

    @Autowired
    private NotificacionCargoService notificacionCargoService;

    /**
     * Destinatarios de un aviso del catalogo: solo quienes tengan un cargo que
     * lo tenga asignado (y el rol, si la linea lo pide). Sin cargo asignado no
     * hay destinatarios: ya no existe el reparto por rol.
     */
    public List<Long> getUserIdsParaTipo(String tipoNotificacion) {
        return notificacionCargoService.usuariosPorTipo(tipoNotificacion);
    }
}
