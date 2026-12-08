package com.franco.dev.convenio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Movimientos de plata entre empresas que esperan a la otra empresa más de lo acordado (#746 F2b): reenvía el aviso
 * y deja la alerta CONVENIO_MOV_VENCIDO en el log, una vez por movimiento. Con la red apagada no hace nada.
 */
@Component
public class ConvenioVencidosScheduler {

    private static final Logger log = LoggerFactory.getLogger(ConvenioVencidosScheduler.class);

    private final DeudaMovimientoService movimientos;

    public ConvenioVencidosScheduler(DeudaMovimientoService movimientos) {
        this.movimientos = movimientos;
    }

    @Scheduled(fixedDelayString = "${convenio.vencidos.intervalo-ms:900000}", initialDelayString = "${convenio.vencidos.demora-inicial-ms:120000}")
    public void ejecutar() {
        try {
            movimientos.avisarVencidos();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la revisión de movimientos vencidos", e);
        }
    }
}
