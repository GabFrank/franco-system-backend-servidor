package com.franco.dev.service.personas.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * El funcionario acaba de pasar de inactivo a activo (reingreso). Lo publica {@code FuncionarioService.save()} en
 * la transición, igual que {@link FuncionarioInactivadoEvent}. Hoy lo escucha la red de convenios (#746 F3) para
 * avisar el alta a las empresas par.
 */
public class FuncionarioReactivadoEvent extends ApplicationEvent {

    @Getter
    private final Long funcionarioId;

    public FuncionarioReactivadoEvent(Object source, Long funcionarioId) {
        super(source);
        this.funcionarioId = funcionarioId;
    }
}
