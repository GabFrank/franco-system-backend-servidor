package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Configuración del cierre por empresa par (#746 F4): día de corte, si la empleadora liquida en FRC y la fecha de
 * inicio de la red. inicio_red se fija una vez; con algún lote creado solo se puede mover hacia adelante (B2). Cada
 * cambio exige motivo y queda en convenio.auditoria_llamada.
 */
@Service
public class CierreConfigService {

    private final JdbcTemplate jdbc;

    public CierreConfigService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int configurar(Long parId, Integer diaCorte, Boolean liquidaEnSistema, LocalDate inicioRed, String motivo, Long usuarioId) {
        if (motivo == null || motivo.trim().length() < 5) throw new IllegalArgumentException("Falta el motivo del cambio");
        if (diaCorte != null && (diaCorte < 1 || diaCorte > 31)) throw new IllegalArgumentException("El día de corte va de 1 a 31");
        List<Map<String, Object>> l = jdbc.queryForList("select inicio_red from convenio.empresa_par where id = ? for update", parId);
        if (l.isEmpty()) throw new IllegalArgumentException("Empresa par inexistente: " + parId);
        java.sql.Date actual = (java.sql.Date) l.get(0).get("inicio_red");
        if (inicioRed != null && actual != null && inicioRed.isBefore(actual.toLocalDate())) {
            Integer lotes = jdbc.queryForObject("select count(*) from convenio.lote where empresa_par_id = ?", Integer.class, parId);
            if (lotes != null && lotes > 0)
                throw new IllegalArgumentException("Ya hay lotes con esta empresa: la fecha de inicio de la red solo se puede mover hacia adelante");
        }
        int n = jdbc.update("update convenio.empresa_par set dia_corte = coalesce(?, dia_corte), liquida_en_sistema = coalesce(?, liquida_en_sistema),"
                + " inicio_red = coalesce(?, inicio_red) where id = ?", diaCorte, liquidaEnSistema,
                inicioRed == null ? null : java.sql.Date.valueOf(inicioRed), parId);
        String det = ("usuario " + usuarioId + ": dia_corte=" + diaCorte + " liquida=" + liquidaEnSistema + " inicio_red="
                + (actual == null ? "-" : actual.toString()) + "→" + inicioRed + " — " + motivo.trim());
        jdbc.update("insert into convenio.auditoria_llamada (empresa_par_id, operacion, ok, error) values (?, 'convenioEmpresaParCierre', true, ?)",
                parId, det.substring(0, Math.min(300, det.length())));
        return n;
    }
}
