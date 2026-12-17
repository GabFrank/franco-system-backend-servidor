package com.franco.dev.service.rrhh;

import graphql.GraphQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Liquidaciones automáticas del día 1 (#746 F4 v2; aprobación automática: decisión de Gabriel, 16/12/2026).
 * A las 00:01 del día 1 (Asunción), para el mes que cerró:
 * <ol>
 * <li>genera el BORRADOR de cada funcionario activo que todavía no tiene liquidación de ese período;</li>
 * <li>a los BORRADORES ya armados (a mano, a mitad de mes) les vuelve a armar las cuotas de convenio y la red, para que
 * entren las compras de todo el mes;</li>
 * <li>aprueba todos los BORRADORES del período. Al aprobar vuelve el crédito del funcionario y la red avisa el descuento.</li>
 * </ol>
 * La revisión de RRHH queda como la marca «Revisado», obligatoria para pagar. No toca APROBADAS, PAGADAS ni ANULADAS.
 * Cada funcionario va en su transacción: el que falla (neto negativo, por ejemplo) queda en BORRADOR y va al log.
 * Apagado por defecto: {@code rrhh.liquidacion.auto-aprobar.enabled}. Es una bandera nueva a propósito (17/12/2026): la
 * vieja {@code rrhh.liquidacion.auto.enabled} solo generaba borradores; si quedó encendida en algún central, no tiene
 * que pasar a aprobar sola. La vieja ya no hace nada. Los finiquitos no pasan por acá.
 */
@Component
public class LiquidacionAutoScheduler {

    private static final Logger log = LoggerFactory.getLogger(LiquidacionAutoScheduler.class);
    private static final ZoneId ASUNCION = ZoneId.of("America/Asuncion");

    private final boolean habilitado;
    private final LiquidacionSueldoService liquidaciones;
    private final JdbcTemplate jdbc;
    /** Una sola corrida a la vez (el cron y la mutation manual en el mismo central). */
    private final AtomicBoolean corriendo = new AtomicBoolean(false);

    public LiquidacionAutoScheduler(@Value("${rrhh.liquidacion.auto-aprobar.enabled:false}") boolean habilitado,
                                    LiquidacionSueldoService liquidaciones, JdbcTemplate jdbc) {
        this.habilitado = habilitado;
        this.liquidaciones = liquidaciones;
        this.jdbc = jdbc;
    }

    /** Lo que hizo una corrida. */
    public static class Resultado {
        public final String periodo;
        public int generadas;
        public int rearmadas;
        public int aprobadas;
        public final List<String> sinAprobar = new ArrayList<>();

        Resultado(String periodo) { this.periodo = periodo; }

        @Override
        public String toString() {
            return "periodo=" + periodo + " generadas=" + generadas + " rearmadas=" + rearmadas + " aprobadas=" + aprobadas
                    + " sin_aprobar=" + sinAprobar;
        }
    }

    @Scheduled(cron = "${rrhh.liquidacion.auto.cron:0 1 0 1 * *}", zone = "America/Asuncion")
    public void generar() {
        if (!habilitado) return;
        ejecutar(YearMonth.now(ASUNCION).minusMonths(1).toString());
    }

    /**
     * Corre los tres pasos para un período ya cerrado. La usa el cron y la mutation manual (ADMIN): respeta la bandera,
     * rechaza el mes en curso o uno futuro (aprobar con el mes abierto devolvería crédito de compras que siguen) y no
     * corre dos veces a la vez.
     */
    public Resultado ejecutar(String periodo) {
        if (!habilitado) throw new GraphQLException("La aprobacion automatica esta apagada (rrhh.liquidacion.auto-aprobar.enabled)");
        YearMonth ym;
        try {
            ym = YearMonth.parse(periodo);
        } catch (DateTimeParseException e) {
            throw new GraphQLException("Periodo invalido: " + periodo + " (AAAA-MM)");
        }
        if (!ym.isBefore(YearMonth.now(ASUNCION))) {
            throw new GraphQLException("El periodo " + periodo + " todavia no cerro: se aprueba recien desde el dia 1 del mes siguiente");
        }
        if (!corriendo.compareAndSet(false, true)) throw new GraphQLException("Ya hay una corrida en curso");
        try {
            return correr(periodo);
        } finally {
            corriendo.set(false);
        }
    }

    private Resultado correr(String periodo) {
        Resultado r = new Resultado(periodo);
        // 1) Borradores de los activos que no tienen liquidación del período.
        List<Long> sinLiquidacion = jdbc.queryForList("select f.id from personas.funcionario f where f.activo"
                + " and not exists (select 1 from rrhh.liquidacion_sueldo l where l.funcionario_id = f.id and l.periodo = ?)"
                + " order by f.id", Long.class, periodo);
        if (!sinLiquidacion.isEmpty()) r.generadas = liquidaciones.generarLote(sinLiquidacion, periodo, null);
        // 2) y 3) Todos los BORRADORES del período: los recién generados ya tienen el mes entero; los de antes se rearman.
        List<java.util.Map<String, Object>> borradores = jdbc.queryForList("select id, creado_en >= ? as nuevo"
                + " from rrhh.liquidacion_sueldo where periodo = ? and estado = 'BORRADOR' order by id",
                java.sql.Timestamp.valueOf(ym(periodo).plusMonths(1).atDay(1).atStartOfDay()), periodo);
        for (java.util.Map<String, Object> b : borradores) {
            Long id = ((Number) b.get("id")).longValue();
            try {
                if (!Boolean.TRUE.equals(b.get("nuevo"))) {
                    liquidaciones.rearmarConvenioDe(id);
                    r.rearmadas++;
                }
                liquidaciones.aprobarAutomatica(id);
                r.aprobadas++;
            } catch (RuntimeException e) {
                r.sinAprobar.add(id + ": " + e.getMessage());
                log.warn("RRHH_LIQUIDACION_AUTO periodo={} liquidacion={} queda en BORRADOR: {}", periodo, id, e.getMessage());
            }
        }
        log.info("RRHH_LIQUIDACION_AUTO {}", r);
        return r;
    }

    private static YearMonth ym(String periodo) { return YearMonth.parse(periodo); }
}
