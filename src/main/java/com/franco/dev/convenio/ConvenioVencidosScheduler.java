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
    private final CierreConvenioService cierres;
    private final ConvenioLoteConciliador conciliador;

    public ConvenioVencidosScheduler(DeudaMovimientoService movimientos, CompensacionService compensaciones,
                                     ConvenioFuncionarioEmisor funcionarios, CierreConvenioService cierres,
                                     ConvenioLoteConciliador conciliador) {
        this.cierres = cierres;
        this.conciliador = conciliador;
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
        try {
            cierres.alertar();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la revisión de lotes de cierre", e);
        }
    }

    /**
     * Cierre automático (#746 F4), 06:00 de Asunción: propone el lote MENSUAL de cada par cuyo corte ya pasó y los
     * lotes EGRESO de las bajas. Cada uno en su transacción; si la réplica está atrasada queda para la próxima pasada
     * (o un administrador lo fuerza con motivo). Antes, la conciliación diaria de lotes con cada par
     * (CONVENIO_LOTE_DESCUADRE). Con la red apagada no hace nada.
     */
    @Scheduled(cron = "${convenio.lotes.cron:0 0 6 * * *}", zone = "America/Asuncion")
    public void cierres() {
        try {
            conciliador.conciliarTodas();
        } catch (RuntimeException e) {
            log.error("Convenio: falló la conciliación de lotes", e);
        }
        for (Object[] c : cierres.cierresPendientes()) {
            try {
                cierres.proponer((Long) c[0], (String) c[1], false, null, null);
            } catch (RuntimeException e) {
                log.warn("CONVENIO_LOTE cierre {} de la par {} no propuesto: {}", c[1], c[0], e.getMessage());
            }
        }
        for (Object[] e : cierres.egresosPendientes()) {
            try {
                cierres.proponerEgreso((Long) e[0], (String) e[1], null);
            } catch (RuntimeException ex) {
                log.warn("CONVENIO_LOTE egreso {} de la par {} no propuesto: {}", e[1], e[0], ex.getMessage());
            }
        }
    }
}
