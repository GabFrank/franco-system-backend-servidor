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
    private final CompensacionService compensaciones;
    private final ConvenioFuncionarioEmisor funcionarios;

    public ConvenioVencidosScheduler(DeudaMovimientoService movimientos, CompensacionService compensaciones,
                                     ConvenioFuncionarioEmisor funcionarios) {
        this.movimientos = movimientos;
        this.compensaciones = compensaciones;
        this.funcionarios = funcionarios;
    }

    /** Con la red apagada y compensaciones en vuelo, sus deudas quedan congeladas: se avisa al arrancar (#746 F2c). */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void alArrancar() {
        try {
            compensaciones.alertarSiRedApagada();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la revisión de compensaciones pendientes", e);
        }
    }

    @Scheduled(fixedDelayString = "${convenio.vencidos.intervalo-ms:900000}", initialDelayString = "${convenio.vencidos.demora-inicial-ms:120000}")
    public void ejecutar() {
        try {
            movimientos.avisarVencidos();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la revisión de movimientos vencidos", e);
        }
        try {
            compensaciones.avisarVencidos();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la revisión de compensaciones vencidas", e);
        }
        try {
            funcionarios.alertarTrabados();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la revisión de altas y bajas de funcionarios", e);
        }
    }

}
