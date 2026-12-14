package com.franco.dev.convenio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Registro de cada llamada hecha con una clave técnica (#746), ok o rechazada. No corta la llamada si falla. */
@Component
public class ConvenioAuditoria {

    private static final Logger log = LoggerFactory.getLogger(ConvenioAuditoria.class);

    private final JdbcTemplate jdbc;

    public ConvenioAuditoria(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void registrar(Long empresaParId, Long tokenId, String operacion, boolean ok, String error, String ip) {
        try {
            jdbc.update("insert into convenio.auditoria_llamada (empresa_par_id, token_id, operacion, ok, error, ip)"
                            + " values (?,?,?,?,?,?)", empresaParId, tokenId, recortar(operacion, 120), ok,
                    recortar(error, 300), recortar(ip, 60));
        } catch (RuntimeException e) {
            log.warn("No se pudo auditar la llamada de convenio {}: {}", operacion, e.getMessage());
        }
    }

    private static String recortar(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
