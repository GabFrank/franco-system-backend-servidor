package com.franco.dev.fmc.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/** RRHH respondio un pedido del funcionario (#794). No lleva el contenido: el aviso se ve con el telefono bloqueado. */
@Getter
public class SolicitudResultadoEvent extends ApplicationEvent {
    private final Long solicitudId;
    private final Long personaId;

    public SolicitudResultadoEvent(Object source, Long solicitudId, Long personaId) {
        super(source);
        this.solicitudId = solicitudId;
        this.personaId = personaId;
    }
}
