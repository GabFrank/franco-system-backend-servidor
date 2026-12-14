package com.franco.dev.service.rrhh;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

/**
 * Borradores de liquidación automáticos (#746 F4 v2): a las 00:01 del día 1 (Asunción) genera el BORRADOR del mes
 * anterior de cada funcionario activo que todavía no tiene liquidación de ese período (no toca las ya creadas, en
 * cualquier estado). Aprobar y pagar siguen siendo manuales. Apagado por defecto: {@code rrhh.liquidacion.auto.enabled}.
 * Cada funcionario va en su transacción (generarLote); los que fallan quedan en el log de RRHH.
 */
@Component
public class LiquidacionAutoScheduler {

    private static final Logger log = LoggerFactory.getLogger(LiquidacionAutoScheduler.class);

    private final boolean habilitado;
    private final LiquidacionSueldoService liquidaciones;
    private final JdbcTemplate jdbc;

    public LiquidacionAutoScheduler(@Value("${rrhh.liquidacion.auto.enabled:false}") boolean habilitado,
                                    LiquidacionSueldoService liquidaciones, JdbcTemplate jdbc) {
        this.habilitado = habilitado;
        this.liquidaciones = liquidaciones;
        this.jdbc = jdbc;
    }

    @Scheduled(cron = "${rrhh.liquidacion.auto.cron:0 1 0 1 * *}", zone = "America/Asuncion")
    public void generar() {
        if (!habilitado) return;
        generar(YearMonth.now(ZoneId.of("America/Asuncion")).minusMonths(1).toString());
    }

    /** Genera los borradores del período para los activos sin liquidación. Devuelve cuántos generó. */
    public int generar(String periodo) {
        List<Long> ids = jdbc.queryForList("select f.id from personas.funcionario f where f.activo"
                + " and not exists (select 1 from rrhh.liquidacion_sueldo l where l.funcionario_id = f.id and l.periodo = ?)"
                + " order by f.id", Long.class, periodo);
        if (ids.isEmpty()) return 0;
        int n = liquidaciones.generarLote(ids, periodo, null);
        log.info("RRHH_LIQUIDACION_AUTO periodo={} funcionarios={} generados={}", periodo, ids.size(), n);
        if (n < ids.size()) log.warn("RRHH_LIQUIDACION_AUTO periodo={}: {} funcionarios sin borrador (ver errores arriba)", periodo, ids.size() - n);
        return n;
    }
}
