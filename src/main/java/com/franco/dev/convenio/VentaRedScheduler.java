package com.franco.dev.convenio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Red venta por venta (#746 F4 v2): emite las ventas nuevas cada 30 s, reemite los cierres que cambiaron y cierra el
 * mes anterior a las 00:01 del día 1 (Asunción). Cada par en su transacción. Con la red apagada no hace nada (los
 * mensajes que se encolen igual quedan en la bandeja congelada).
 */
@Component
public class VentaRedScheduler {

    private static final Logger log = LoggerFactory.getLogger(VentaRedScheduler.class);

    private final ConvenioConfig config;
    private final VentaRedService ventas;
    private final CierrePeriodoService cierres;

    public VentaRedScheduler(ConvenioConfig config, VentaRedService ventas, CierrePeriodoService cierres) {
        this.config = config;
        this.ventas = ventas;
        this.cierres = cierres;
    }

    @Scheduled(fixedDelayString = "${convenio.ventas.intervalo-ms:30000}", initialDelayString = "${convenio.ventas.demora-inicial-ms:90000}")
    public void emitir() {
        if (!config.habilitada()) return;
        for (Long par : ventas.paresConRed()) {
            try {
                int n = ventas.emitirPar(par);
                if (n > 0) log.info("CONVENIO_VENTA par={} mensajes={}", par, n);
            } catch (RuntimeException e) {
                log.error("Convenio: falló la emisión de ventas de la par {}", par, e);
            }
        }
        for (Map<String, Object> c : cierres.pendientesDeReemitir()) {
            try {
                cierres.cerrar(((Number) c.get("empresa_par_id")).longValue(), String.valueOf(c.get("periodo")));
            } catch (RuntimeException e) {
                log.error("Convenio: falló la reemisión del cierre {}", c, e);
            }
        }
    }

    /** 00:01 del día 1: primero emite lo pendiente (bajo el mismo lock) y después cierra el mes anterior de cada par. */
    @Scheduled(cron = "${convenio.cierre.cron:0 1 0 1 * *}", zone = "America/Asuncion")
    public void cerrarMes() {
        if (!config.habilitada()) return;
        String periodo = CierrePeriodoService.mesAnterior();
        for (Long par : ventas.paresConRed()) {
            try {
                ventas.emitirPar(par);
                cierres.cerrar(par, periodo);
            } catch (RuntimeException e) {
                log.error("CONVENIO_CIERRE par={} periodo={} no cerrado", par, periodo, e);
            }
        }
    }
}
