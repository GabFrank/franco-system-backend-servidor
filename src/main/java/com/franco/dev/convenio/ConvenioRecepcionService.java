package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Recepción idempotente de lo que manda una empresa par (#746): el uuid del envío se registra en la misma
 * transacción que su efecto; un reenvío con el mismo uuid responde DUPLICADO y no hace nada. En F1 el único tipo
 * es PING (prueba punta a punta de la bandeja); F2–F4 agregan los de negocio.
 */
@Service
public class ConvenioRecepcionService {

    public static final String OK = "OK";
    public static final String DUPLICADO = "DUPLICADO";

    private final JdbcTemplate jdbc;

    public ConvenioRecepcionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public String recibir(Long empresaParId, UUID uuid, String tipo) {
        if (!"PING".equals(tipo)) throw new IllegalArgumentException("Tipo de envío no soportado: " + tipo);
        int n = jdbc.update("insert into convenio.recibido (uuid, empresa_par_id, tipo) values (?,?,?) on conflict (uuid) do nothing",
                uuid, empresaParId, tipo);
        return n == 1 ? OK : DUPLICADO;
    }
}
