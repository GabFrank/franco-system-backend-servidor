package com.franco.dev.convenio;

import com.franco.dev.service.personas.event.FuncionarioInactivadoEvent;
import com.franco.dev.service.personas.event.FuncionarioReactivadoEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lado EMPLEADORA de la F3 de la red de convenios (#746): avisa a cada empresa par el alta o la baja de sus
 * funcionarios con adhesión. Escucha las transiciones que publica {@code FuncionarioService.save()} con
 * {@code @EventListener} (no AFTER_COMMIT): corre dentro de la transacción de RRHH, así que el aviso queda en la
 * bandeja junto con el cambio o no queda. Si encolar falla, el cambio de RRHH vuelve atrás (mejor un egreso que se
 * reintenta que una baja perdida).
 *
 * <p>Qué se encola (una sola regla):</p>
 * <ul>
 *   <li>ALTA: red encendida, par activa y adhesión COMPLETA activa.</li>
 *   <li>BAJA: par activa y adhesión activa (COMPLETA o SOLO_BAJA), con la red encendida o apagada (apagada queda
 *       en la bandeja congelada y sale al prenderla).</li>
 *   <li>Par inactiva o sin adhesión: nada.</li>
 * </ul>
 * Payload mínimo: el alta lleva documento y nombre; la baja solo id, versión y fecha (la acreedora la aplica sobre
 * un vínculo que ya tiene).
 */
@Service
public class ConvenioFuncionarioEmisor {

    public static final String FUNC_ALTA = "FUNC_ALTA";
    public static final String FUNC_BAJA = "FUNC_BAJA";

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final ConvenioConfig config;

    public ConvenioFuncionarioEmisor(JdbcTemplate jdbc, BandejaSalidaService bandeja, ConvenioConfig config) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.config = config;
    }

    @EventListener
    public void alInactivar(FuncionarioInactivadoEvent e) {
        emitirBajas(e.getFuncionarioId(), null);
    }

    @EventListener
    public void alReactivar(FuncionarioReactivadoEvent e) {
        emitirAltas(e.getFuncionarioId(), null);
    }

    /** Versión nueva (mayor que todas las anteriores) para un evento de este funcionario. */
    long siguienteVersion(Long funcionarioId) {
        return jdbc.queryForObject("insert into convenio.funcionario_version (funcionario_id, version) values (?, 1)"
                + " on conflict (funcionario_id) do update set version = convenio.funcionario_version.version + 1"
                + " returning version", Long.class, funcionarioId);
    }

    private List<Map<String, Object>> adhesiones(Long funcionarioId, Long soloPar, boolean soloCompletas) {
        return jdbc.queryForList("select a.empresa_par_id, a.tipo from convenio.adhesion a"
                + " join convenio.empresa_par p on p.id = a.empresa_par_id"
                + " where a.funcionario_id = ? and a.activo and p.activo"
                + (soloCompletas ? " and a.tipo = 'COMPLETA'" : "")
                + (soloPar != null ? " and a.empresa_par_id = " + soloPar.longValue() : "")
                + " order by a.empresa_par_id", funcionarioId);
    }

    /** Encola FUNC_ALTA a las pares con adhesión COMPLETA (o solo a {@code soloPar}). Con la red apagada, nada. */
    @Transactional
    public int emitirAltas(Long funcionarioId, Long soloPar) {
        if (!config.habilitada()) return 0;
        List<Map<String, Object>> ads = adhesiones(funcionarioId, soloPar, true);
        if (ads.isEmpty()) return 0;
        Map<String, Object> f = jdbc.queryForMap("select f.id, f.activo, f.fecha_ingreso, p.documento, p.nombre"
                + " from personas.funcionario f join personas.persona p on p.id = f.persona_id where f.id = ?", funcionarioId);
        if (!Boolean.TRUE.equals(f.get("activo"))) return 0;
        int n = 0;
        for (Map<String, Object> a : ads) {
            Map<String, Object> p = payloadAlta(f, siguienteVersion(funcionarioId));
            bandeja.encolar(((Number) a.get("empresa_par_id")).longValue(), FUNC_ALTA, p);
            n++;
        }
        return n;
    }

    /**
     * Encola FUNC_BAJA a las pares con adhesión activa (o solo a {@code soloPar}), también con la red apagada.
     */
    @Transactional
    public int emitirBajas(Long funcionarioId, Long soloPar) {
        List<Map<String, Object>> ads = adhesiones(funcionarioId, soloPar, false);
        int n = 0;
        for (Map<String, Object> a : ads) {
            encolarBaja(funcionarioId, ((Number) a.get("empresa_par_id")).longValue());
            n++;
        }
        return n;
    }

    void encolarBaja(Long funcionarioId, long empresaParId) {
        Timestamp egreso = jdbc.queryForObject("select coalesce(fecha_egreso, now()) from personas.funcionario where id = ?",
                Timestamp.class, funcionarioId);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("idRemoto", String.valueOf(funcionarioId));
        p.put("version", siguienteVersion(funcionarioId));
        p.put("fechaEgreso", egreso.toLocalDateTime().toLocalDate().toString());
        bandeja.encolar(empresaParId, FUNC_BAJA, p);
    }

    static Map<String, Object> payloadAlta(Map<String, Object> f, long version) {
        String documento = f.get("documento") == null ? "" : f.get("documento").toString().trim();
        String tipoDoc = documento.contains("-") ? "RUC" : "CI";
        String canonico;
        try {
            canonico = DocumentoCanonico.de(tipoDoc, documento);
        } catch (IllegalArgumentException e) {
            canonico = null; // la acreedora lo deja a revisar
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("idRemoto", String.valueOf(f.get("id")));
        p.put("tipoDoc", tipoDoc);
        p.put("documento", documento);
        p.put("documentoCanonico", canonico);
        p.put("nombre", f.get("nombre"));
        p.put("version", version);
        Object ingreso = f.get("fecha_ingreso");
        p.put("fechaIngreso", ingreso instanceof Timestamp ? ((Timestamp) ingreso).toLocalDateTime().toLocalDate().toString() : null);
        return p;
    }

    // ---- administración de adhesiones ----

    /**
     * Marca o desmarca la adhesión de un funcionario a una empresa par. Marcar COMPLETA con el funcionario activo
     * manda el alta; desmarcar manda UNA baja (retiro de consentimiento) y después no viaja nada más.
     */
    @Transactional
    public Map<String, Object> guardarAdhesion(Long funcionarioId, Long empresaParId, String tipo, boolean activo,
                                               String constancia, Long usuarioId) {
        String t = tipo == null ? "COMPLETA" : tipo.trim().toUpperCase();
        if (!"COMPLETA".equals(t) && !"SOLO_BAJA".equals(t)) throw new IllegalArgumentException("Tipo de adhesión inválido: " + tipo);
        boolean estabaActiva = Boolean.TRUE.equals(jdbc.query("select activo from convenio.adhesion where funcionario_id = ? and empresa_par_id = ?",
                rs -> rs.next() ? rs.getBoolean(1) : null, funcionarioId, empresaParId));
        if (activo) {
            if (constancia == null || constancia.trim().isEmpty())
                throw new IllegalArgumentException("Falta la constancia de la adhesión (formulario firmado o referencia de la fase 0).");
            jdbc.update("insert into convenio.adhesion (funcionario_id, empresa_par_id, tipo, activo, constancia, registrado_por)"
                    + " values (?,?,?,true,?,?) on conflict (funcionario_id, empresa_par_id) do update set tipo = excluded.tipo,"
                    + " activo = true, constancia = excluded.constancia, registrado_por = excluded.registrado_por,"
                    + " consentimiento_en = now(), baja_en = null", funcionarioId, empresaParId, t, constancia.trim(), usuarioId);
            if ("COMPLETA".equals(t)) emitirAltas(funcionarioId, empresaParId);
        } else if (estabaActiva) {
            // primero la baja (con la adhesión todavía activa) y después se desmarca: no viaja nada más
            emitirBajas(funcionarioId, empresaParId);
            jdbc.update("update convenio.adhesion set activo = false, baja_en = now() where funcionario_id = ? and empresa_par_id = ?",
                    funcionarioId, empresaParId);
        }
        return jdbc.queryForMap("select * from convenio.adhesion where funcionario_id = ? and empresa_par_id = ?", funcionarioId, empresaParId);
    }

    /** Reenvía el estado actual (alta o baja) con versión nueva: para destrabar o después de corregir datos. */
    @Transactional
    public int reenviar(Long funcionarioId) {
        Boolean activo = jdbc.queryForObject("select activo from personas.funcionario where id = ?", Boolean.class, funcionarioId);
        return Boolean.TRUE.equals(activo) ? emitirAltas(funcionarioId, null) : emitirBajas(funcionarioId, null);
    }

    /** Fase 0: adhesiones SOLO_BAJA de los funcionarios ya vinculados en la otra empresa. No manda nada. */
    @Transactional
    public int importarAdhesionesSoloBaja(Long empresaParId, List<Long> funcionarioIds, String constancia, Long usuarioId) {
        if (constancia == null || constancia.trim().isEmpty()) throw new IllegalArgumentException("Falta la constancia (referencia de la fase 0).");
        int n = 0;
        for (Long fid : funcionarioIds) {
            n += jdbc.update("insert into convenio.adhesion (funcionario_id, empresa_par_id, tipo, activo, constancia, registrado_por)"
                    + " values (?,?,'SOLO_BAJA',true,?,?) on conflict (funcionario_id, empresa_par_id) do nothing",
                    fid, empresaParId, constancia.trim() + ":" + fid, usuarioId);
        }
        return n;
    }

    /** Para la empresa par: estado SOLO de los funcionarios con adhesión activa hacia ella. */
    public List<Map<String, Object>> estadoParaPar(Long empresaParId, List<String> idsRemotos) {
        List<Map<String, Object>> r = new java.util.ArrayList<>();
        for (String id : idsRemotos) {
            Map<String, Object> fila = new LinkedHashMap<>();
            fila.put("idRemoto", id);
            Long fid;
            try {
                fid = Long.valueOf(id.trim());
            } catch (RuntimeException e) {
                fila.put("estado", "SIN_ADHESION");
                r.add(fila);
                continue;
            }
            List<Map<String, Object>> f = jdbc.queryForList("select f.activo, f.fecha_egreso from convenio.adhesion a"
                    + " join personas.funcionario f on f.id = a.funcionario_id"
                    + " where a.funcionario_id = ? and a.empresa_par_id = ? and a.activo", fid, empresaParId);
            if (f.isEmpty()) {
                fila.put("estado", "SIN_ADHESION");
            } else {
                boolean act = Boolean.TRUE.equals(f.get(0).get("activo"));
                fila.put("estado", act ? "ACTIVO" : "INACTIVO");
                Object eg = f.get(0).get("fecha_egreso");
                fila.put("fechaEgreso", !act && eg instanceof Timestamp ? ((Timestamp) eg).toLocalDateTime().toLocalDate().toString() : null);
            }
            r.add(fila);
        }
        return r;
    }

    public List<Map<String, Object>> adhesionesDe(Long funcionarioId, Long empresaParId) {
        return jdbc.queryForList("select * from convenio.adhesion where (cast(? as bigint) is null or funcionario_id = ?)"
                + " and (cast(? as bigint) is null or empresa_par_id = ?) order by id", funcionarioId, funcionarioId, empresaParId, empresaParId);
    }

    /**
     * Monitoreo (#746 F3): bajas o altas de funcionarios trabadas en la bandeja más de 4 horas (o en ERROR), y con
     * la red apagada, bajas esperando que se prenda. Deja la alerta en el log, como las de F2b.
     */
    public int alertarTrabados() {
        Integer n;
        if (config.habilitada()) {
            n = jdbc.queryForObject("select count(*) from convenio.bandeja_salida where tipo in ('FUNC_ALTA','FUNC_BAJA')"
                    + " and (estado = 'ERROR' or (estado in ('PENDIENTE','ENVIANDO') and creado_en < now() - interval '4 hours'))", Integer.class);
            if (n > 0) org.slf4j.LoggerFactory.getLogger(getClass()).warn("CONVENIO_FUNC_TRABADO {} avisos de alta/baja de funcionarios sin entregar hace más de 4 h o en ERROR", n);
        } else {
            n = jdbc.queryForObject("select count(*) from convenio.bandeja_salida where tipo = 'FUNC_BAJA' and estado = 'PENDIENTE'", Integer.class);
            if (n > 0) org.slf4j.LoggerFactory.getLogger(getClass()).warn("CONVENIO_FUNC_BAJAS_EN_ESPERA {} bajas de funcionarios esperando que se prenda la red", n);
        }
        Integer rev = jdbc.queryForObject("select count(*) from convenio.vinculo where requiere_revision", Integer.class);
        if (rev > 0) org.slf4j.LoggerFactory.getLogger(getClass()).warn("CONVENIO_VINCULOS_A_REVISAR {} vínculos de funcionarios a revisar", rev);
        return n;
    }
}
