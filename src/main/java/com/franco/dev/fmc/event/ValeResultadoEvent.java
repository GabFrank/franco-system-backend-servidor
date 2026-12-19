package com.franco.dev.fmc.event;

import com.franco.dev.domain.rrhh.Vale;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/** El vale se pago o se rechazo (#794). Lleva los datos ya leidos: el aviso sale despues del commit. */
@Getter
public class ValeResultadoEvent extends ApplicationEvent {
    private final Long valeId;
    private final Long personaId;
    private final java.math.BigDecimal monto;
    /** Lo que pidio desde la app. Nulo = no lo pidio por ahi. */
    private final java.math.BigDecimal montoSolicitado;
    private final String moneda;
    private final Integer decimales;
    /** Nulo = se pago. */
    private final String motivoRechazo;

    public ValeResultadoEvent(Object source, Vale vale) {
        super(source);
        this.valeId = vale.getId();
        this.personaId = vale.getFuncionario() != null && vale.getFuncionario().getPersona() != null
                ? vale.getFuncionario().getPersona().getId() : null;
        this.monto = vale.getMonto();
        this.montoSolicitado = vale.getMontoSolicitado();
        this.moneda = vale.getMoneda() != null ? vale.getMoneda().getSimbolo() : null;
        this.decimales = vale.getMoneda() != null ? vale.getMoneda().getDecimales() : null;
        this.motivoRechazo = vale.getMotivoRechazo();
    }
}
