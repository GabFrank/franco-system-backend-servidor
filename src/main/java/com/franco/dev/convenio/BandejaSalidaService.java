package com.franco.dev.convenio;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Bandeja de salida hacia las empresas par (#746).
 * <ul>
 *   <li>{@link #encolar} exige una transacción abierta (MANDATORY): el envío queda o no junto con el cambio.</li>
 *   <li>{@link #reclamar} toma filas con FOR UPDATE SKIP LOCKED y las marca ENVIANDO con un plazo corto
 *       ({@link #PLAZO_RECLAMO}) en una transacción breve; el HTTP va afuera. Si el proceso cae, al vencer el
 *       plazo otra pasada la retoma.</li>
 *   <li>Entrega «al menos una vez»: un reenvío lleva el mismo uuid y el receptor no lo aplica dos veces.</li>
 * </ul>
 */
@Service
public class BandejaSalidaService {

    public static final int MAX_INTENTOS = 20;
    public static final Duration PLAZO_RECLAMO = Duration.ofMinutes(2);
    static final long BACKOFF_MAX_SEG = 3600;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public BandejaSalidaService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID encolar(Long empresaParId, String tipo, Object payload) {
        UUID uuid = UUID.randomUUID();
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Payload inválido", e);
        }
        jdbc.update("insert into convenio.bandeja_salida (uuid, empresa_par_id, tipo, payload) values (?,?,?,cast(? as jsonb))",
                uuid, empresaParId, tipo, json);
        return uuid;
    }

    /** Segundos hasta el próximo intento después de {@code intentos} fallidos: 60, 120, 240… hasta 1 hora. */
    public static long esperaSegundos(int intentos) {
        int n = Math.max(1, intentos);
        if (n > 12) return BACKOFF_MAX_SEG;
        return Math.min(BACKOFF_MAX_SEG, 60L << (n - 1));
    }

    @Transactional
    public List<Map<String, Object>> reclamar(int limite) {
        return jdbc.queryForList("update convenio.bandeja_salida b set estado = 'ENVIANDO',"
                + " reclamado_hasta = now() + make_interval(secs => ?)"
                + " where b.id in (select id from convenio.bandeja_salida"
                + "   where (estado = 'PENDIENTE' and proximo_intento <= now())"
                + "      or (estado = 'ENVIANDO' and reclamado_hasta < now())"
                + "   order by id limit ? for update skip locked)"
                + " returning b.id, b.uuid, b.empresa_par_id, b.tipo, b.payload::text as payload, b.intentos",
                (double) PLAZO_RECLAMO.getSeconds(), limite);
    }

    @Transactional
    public void marcarEnviado(long id) {
        jdbc.update("update convenio.bandeja_salida set estado = 'ENVIADO', enviado_en = now(), reclamado_hasta = null,"
                + " intentos = intentos + 1, ultimo_error = null where id = ? and estado = 'ENVIANDO'", id);
    }

    /** Devuelve true si llegó al máximo de intentos y quedó en ERROR. */
    @Transactional
    public boolean marcarFallo(long id, int intentosPrevios, String error) {
        int intentos = intentosPrevios + 1;
        boolean agotado = intentos >= MAX_INTENTOS;
        jdbc.update("update convenio.bandeja_salida set estado = ?, intentos = ?, reclamado_hasta = null,"
                        + " proximo_intento = now() + make_interval(secs => ?), ultimo_error = ? where id = ? and estado = 'ENVIANDO'",
                agotado ? "ERROR" : "PENDIENTE", intentos, (double) esperaSegundos(intentos),
                error == null ? null : error.substring(0, Math.min(500, error.length())), id);
        return agotado;
    }

    /** La empresa par respondió que el envío no se arregla reintentando: pasa directo a ERROR (#746 F2a). */
    @Transactional
    public void marcarErrorPermanente(long id, int intentosPrevios, String error) {
        jdbc.update("update convenio.bandeja_salida set estado = 'ERROR', intentos = ?, reclamado_hasta = null,"
                        + " ultimo_error = ? where id = ? and estado = 'ENVIANDO'", intentosPrevios + 1,
                error == null ? null : error.substring(0, Math.min(500, error.length())), id);
    }

    @Transactional
    public boolean reintentar(long id) {
        return jdbc.update("update convenio.bandeja_salida set estado = 'PENDIENTE', intentos = 0, proximo_intento = now()"
                + " where id = ? and estado in ('ERROR', 'DESCARTADO')", id) == 1;
    }

    public List<Map<String, Object>> listar(String estado, int limite) {
        return jdbc.queryForList("select id, uuid::text as uuid, empresa_par_id, tipo, estado, intentos, proximo_intento,"
                + " ultimo_error, creado_en, enviado_en from convenio.bandeja_salida"
                + " where (cast(? as varchar) is null or estado = cast(? as varchar)) order by id desc limit ?", estado, estado, limite);
    }
}
