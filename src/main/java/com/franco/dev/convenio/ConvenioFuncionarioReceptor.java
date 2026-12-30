package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lado ACREEDORA de la F3 de la red de convenios (#746): aplica las altas y bajas de funcionarios que avisa una
 * empresa par. Entra por {@link ConvenioRecepcionService} (clave técnica + idempotencia por uuid).
 *
 * <p><b>Crédito.</b> El cliente tiene un solo crédito. La red guarda aparte, por cliente, el crédito PROPIO (lo que no
 * viene de ningún convenio de la red, en {@code convenio.cliente_previo}) y, por vínculo ACTIVO, su límite de
 * convenio. Regla única en {@link #recalcularCredito}: si alguna empleadora le asignó un límite, manda la empleadora (hacia
 * arriba o hacia abajo, #830); si ninguna lo hizo, {@code max(credito_propio, límites iniciales de sus vínculos ACTIVO)}.</p>
 *
 * <p><b>Concurrencia.</b> Locks en orden fijo: par → documento → fila del cliente. Serializa los eventos de una par,
 * dos altas del mismo documento desde pares distintas, y cualquier cambio sobre el mismo cliente.</p>
 */
@Service
public class ConvenioFuncionarioReceptor {

    private static final Logger log = LoggerFactory.getLogger(ConvenioFuncionarioReceptor.class);
    public static final Set<String> TIPOS_MENSAJE = Set.of(ConvenioFuncionarioEmisor.FUNC_ALTA, ConvenioFuncionarioEmisor.FUNC_BAJA);
    static final String MANUAL = "MANUAL:";

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ConvenioFuncionarioReceptor(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** Documentos que no identifican a nadie: vacíos, cortos, todos iguales o de prueba. */
    public static boolean esRelleno(String canonico) {
        if (canonico == null) return true;
        String d = canonico.replace("-", "");
        if (d.length() < 5) return true;
        if (d.chars().distinct().count() == 1) return true;
        return d.startsWith("123123") || d.equals("12345") || d.equals("123456") || d.equals("1234567") || d.equals("12345678");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recibir(Long empresaParId, String tipo, JsonNode p) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('convenio-par'), ?::int)", Object.class, empresaParId.intValue());
        String idRemoto = texto(p, "idRemoto");
        long version = p.path("version").asLong(0);
        if (idRemoto == null || version <= 0) throw new ConvenioErrorPermanente("Funcionario sin id o versión");
        if (ConvenioFuncionarioEmisor.FUNC_ALTA.equals(tipo)) alta(empresaParId, idRemoto, version, p);
        else baja(empresaParId, idRemoto, version, texto(p, "fechaEgreso"));
    }

    // ---- alta ----

    private void alta(Long par, String idRemoto, long version, JsonNode p) {
        String tipoDoc = texto(p, "tipoDoc") == null ? "CI" : texto(p, "tipoDoc");
        String canonico;
        try {
            canonico = DocumentoCanonico.de(tipoDoc, texto(p, "documento"));
        } catch (RuntimeException e) {
            canonico = null;
        }
        String nombre = texto(p, "nombre");
        if (canonico != null) lockDocumento(canonico);

        Map<String, Object> v = vinculoPorRemoto(par, idRemoto);
        // la versión es por funcionario de la empleadora: solo se compara contra el vínculo del mismo id
        if (v != null && version <= num(v.get("version"))) return; // viejo o duplicado lógico
        if (v == null && canonico != null) v = vinculoVigentePorDocumento(par, tipoDoc, canonico); // reingreso con id nuevo
        if (v != null && esManual(v)) {
            // resuelto a mano: solo se actualiza la versión (las altas no pisan la decisión manual)
            jdbc.update("update convenio.vinculo set version = ?, nombre_remoto = coalesce(?, nombre_remoto), actualizado_en = now() where id = ?",
                    version, nombre, v.get("id"));
            return;
        }
        Map<String, Object> par0 = jdbc.queryForMap("select grupo_convenio_id, limite_credito_alta from convenio.empresa_par where id = ?", par);
        Long grupo = par0.get("grupo_convenio_id") == null ? null : num(par0.get("grupo_convenio_id"));

        String motivo = null;
        Long clienteId = null;
        if (canonico == null || esRelleno(canonico)) motivo = "Documento vacío, inválido o de relleno";
        else if (grupo == null) motivo = "La empresa par no tiene grupo de convenio configurado";
        else if (v != null && v.get("cliente_id") != null && canonico.equals(v.get("documento_canonico"))) {
            clienteId = num(v.get("cliente_id")); // reingreso o datos al día sobre el mismo cliente
        } else if (v != null && v.get("cliente_id") != null && !canonico.equals(v.get("documento_canonico"))) {
            motivo = "La empleadora cambió el documento de un vínculo con cliente";
        } else {
            List<Map<String, Object>> clientes = clientesPorDocumento(tipoDoc, canonico);
            List<Long> personas = personasPorDocumento(tipoDoc, canonico);
            if (personas.size() > 1 || clientes.size() > 1) motivo = "Hay más de una persona o cliente con ese documento";
            else if (esFuncionarioPropio(personas)) motivo = "También es funcionario propio de esta empresa";
            else if (clientes.size() == 1) clienteId = num(clientes.get(0).get("id"));
            else clienteId = crearCliente(personas.isEmpty() ? null : personas.get(0), canonico, nombre);
        }
        BigDecimal limite = limiteAlta(par0, grupo);

        Long vid;
        if (v == null) {
            vid = jdbc.queryForObject("insert into convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico, id_remoto, cliente_id,"
                            + " estado, version, nombre_remoto, limite_convenio, creado_por_f3, requiere_revision, motivo_revision)"
                            + " values (?,?,?,?,?,?,?,?,?,true,?,?) returning id", Long.class,
                    par, tipoDoc, canonico == null ? "?" : canonico, idRemoto, clienteId,
                    motivo != null ? "A_REVISAR" : "ACTIVO", version, nombre, limite, motivo != null, motivo);
        } else {
            vid = num(v.get("id"));
            Long anterior = v.get("cliente_id") == null ? null : num(v.get("cliente_id"));
            jdbc.update("update convenio.vinculo set id_remoto = ?, tipo_doc = ?, documento_canonico = ?, cliente_id = coalesce(?, cliente_id),"
                            + " estado = ?, version = ?, nombre_remoto = ?, limite_convenio = ?, requiere_revision = ?, motivo_revision = ?,"
                            // con otro id de funcionario, el límite asignado era del legajo anterior (#830)
                            + " limite_asignado = case when id_remoto = ? then limite_asignado end,"
                            + " limite_vigente_desde = case when id_remoto = ? then limite_vigente_desde end,"
                            + " limite_version = case when id_remoto = ? then limite_version end,"
                            + " fecha_baja = null, actualizado_en = now() where id = ?",
                    idRemoto, tipoDoc, canonico == null ? v.get("documento_canonico") : canonico, clienteId,
                    motivo != null ? "A_REVISAR" : "ACTIVO", version, nombre, limite, motivo != null, motivo,
                    idRemoto, idRemoto, idRemoto, vid);
            if (clienteId == null) clienteId = anterior;
        }
        if (motivo != null) {
            log.warn("CONVENIO_VINCULO_A_REVISAR par={} idRemoto={} motivo={}", par, idRemoto, motivo);
            return;
        }
        lockCliente(clienteId);
        agregarAGrupo(clienteId, grupo);
        jdbc.update("update personas.cliente set tipo = 'CONVENIADO', activo = true where id = ?", clienteId);
        recalcularCredito(clienteId);
    }

    // ---- baja ----

    private void baja(Long par, String idRemoto, long version, String fechaEgreso) {
        Map<String, Object> v = vinculoPorRemoto(par, idRemoto);
        LocalDate fecha = fechaEgreso == null ? LocalDate.now() : LocalDate.parse(fechaEgreso);
        if (v == null) {
            // sin vínculo: se registra la baja para que un alta vieja que llegue después se descarte por versión
            jdbc.update("insert into convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico, id_remoto, estado, version, fecha_baja)"
                    + " values (?,'OTRO','?',?,'BAJA',?,?)", par, idRemoto, version, java.sql.Timestamp.valueOf(fecha.atStartOfDay()));
            return;
        }
        if (version <= num(v.get("version"))) return;
        Object doc = v.get("documento_canonico");
        if (doc != null && !"?".equals(doc)) lockDocumento(doc.toString());
        jdbc.update("update convenio.vinculo set estado = 'BAJA', version = ?, fecha_baja = ?, actualizado_en = now() where id = ?",
                version, java.sql.Timestamp.valueOf(fecha.atStartOfDay()), v.get("id"));
        if (v.get("cliente_id") == null) return;
        Long clienteId = num(v.get("cliente_id"));
        lockCliente(clienteId);
        aplicarBajaEnCliente(clienteId, par);
    }

    /** Saca al cliente del grupo de esa par y recalcula crédito y tipo. Las ventas a crédito abiertas no se tocan. */
    void aplicarBajaEnCliente(Long clienteId, Long par) {
        Long grupo = jdbc.queryForObject("select grupo_convenio_id from convenio.empresa_par where id = ?", Long.class, par);
        if (grupo != null && !otroVinculoActivoEnGrupo(clienteId, grupo)) quitarDeGrupo(clienteId, grupo);
        recalcularCredito(clienteId);
        Integer activos = jdbc.queryForObject("select count(*) from convenio.vinculo where cliente_id = ? and estado = 'ACTIVO'",
                Integer.class, clienteId);
        if (activos == 0) {
            String tipo = tipoSinConvenio(clienteId);
            jdbc.update("update personas.cliente set tipo = cast(? as personas.tipo_cliente) where id = ?", tipo, clienteId);
        }
    }

    // ---- crédito y estado previo ----

    /**
     * El límite de cada vínculo ACTIVO es el que asignó la empleadora o, si no asignó ninguno, el inicial del alta. Con al
     * menos uno asignado manda la empleadora: el crédito propio no cuenta, así también lo puede bajar (#830). El cliente
     * tiene un solo crédito: con varias empleadoras rige el límite mayor. Al dar de baja el vínculo vuelve el propio.
     */
    void recalcularCredito(Long clienteId) {
        BigDecimal propio = jdbc.queryForObject("select coalesce((select credito_propio from convenio.cliente_previo where cliente_id = ?), 0)",
                BigDecimal.class, clienteId);
        Map<String, Object> conv = jdbc.queryForMap("select coalesce(max(coalesce(limite_asignado, limite_convenio)), 0) as limite,"
                + " count(limite_asignado) as asignados from convenio.vinculo where cliente_id = ? and estado = 'ACTIVO'", clienteId);
        BigDecimal limite = (BigDecimal) conv.get("limite");
        boolean mandaEmpleadora = num(conv.get("asignados")) > 0;
        jdbc.update("update personas.cliente set credito = ? where id = ?", mandaEmpleadora ? limite : propio.max(limite), clienteId);
    }

    /**
     * LIMITE_ASIGNADO (#830): guarda el límite que puso la empleadora y recalcula. Un vínculo dado de baja o sin resolver
     * solo lo guarda, no recibe crédito. {@code version} ordena los envíos: un reintento viejo no pisa un límite más nuevo
     * (0 = la par todavía no la manda, se aplica siempre).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recibirLimite(Long par, String idRemoto, BigDecimal limite, String vigenteDesde, long version) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('convenio-par'), ?::int)", Object.class, par.intValue());
        Map<String, Object> v = vinculoPorRemoto(par, idRemoto);
        if (v == null) throw new IllegalStateException("Vínculo " + idRemoto + " todavía no recibido: se reintenta");
        if (version > 0 && v.get("limite_version") != null && version <= num(v.get("limite_version"))) return;
        jdbc.update("update convenio.vinculo set limite_asignado = ?, limite_vigente_desde = cast(? as date),"
                        + " limite_version = coalesce(cast(? as bigint), limite_version), actualizado_en = now() where id = ?",
                limite, vigenteDesde, version > 0 ? version : null, v.get("id"));
        if (v.get("cliente_id") == null || !"ACTIVO".equals(v.get("estado"))) return;
        Long clienteId = num(v.get("cliente_id"));
        lockCliente(clienteId);
        recalcularCredito(clienteId);
    }

    /** Para la empleadora: el crédito que tiene hoy acá cada funcionario suyo. Solo mira los vínculos de esa par. */
    public List<Map<String, Object>> creditosParaPar(Long par, List<String> idsRemotos) {
        List<Map<String, Object>> r = new ArrayList<>();
        if (idsRemotos == null || idsRemotos.isEmpty()) return r;
        Object[] args = new Object[idsRemotos.size() + 1];
        args[0] = par;
        for (int i = 0; i < idsRemotos.size(); i++) args[i + 1] = idsRemotos.get(i);
        String marcas = String.join(",", java.util.Collections.nCopies(idsRemotos.size(), "?"));
        for (Map<String, Object> v : jdbc.queryForList("select v.id_remoto, v.estado, coalesce(cast(c.credito as numeric),"
                + " (select g.limite_credito from personas.cliente_grupo_convenio cg join personas.grupo_convenio g on g.id = cg.grupo_convenio_id"
                + "   where cg.cliente_id = c.id and cg.principal limit 1), 0) as credito"
                + " from convenio.vinculo v left join personas.cliente c on c.id = v.cliente_id"
                + " where v.empresa_par_id = ? and v.id_remoto in (" + marcas + ")", args)) {
            Map<String, Object> fila = new LinkedHashMap<>();
            fila.put("idRemoto", v.get("id_remoto"));
            fila.put("estado", v.get("estado"));
            fila.put("credito", "ACTIVO".equals(v.get("estado")) ? ((BigDecimal) v.get("credito"))
                    .setScale(0, java.math.RoundingMode.DOWN).toPlainString() : null);
            r.add(fila);
        }
        return r;
    }

    /**
     * Guarda el estado del cliente antes de que la red lo toque (una sola vez por cliente). El crédito es propio si
     * el cliente no es CONVENIADO ni está en un grupo de la red, o si está en un grupo de convenio ajeno a la red.
     */
    void tomarPrevio(Long clienteId, boolean creadoPorF3, BigDecimal creditoPropioForzado) {
        Integer ya = jdbc.queryForObject("select count(*) from convenio.cliente_previo where cliente_id = ?", Integer.class, clienteId);
        if (ya > 0) return;
        Map<String, Object> c = jdbc.queryForMap("select tipo::text as tipo, coalesce(credito, 0) as credito, activo from personas.cliente where id = ?", clienteId);
        List<Map<String, Object>> grupos = jdbc.queryForList("select cg.grupo_convenio_id, cg.principal,"
                + " exists (select 1 from convenio.empresa_par p where p.grupo_convenio_id = cg.grupo_convenio_id) as de_red"
                + " from personas.cliente_grupo_convenio cg where cg.cliente_id = ? order by cg.id", clienteId);
        boolean enGrupoDeRed = grupos.stream().anyMatch(g -> Boolean.TRUE.equals(g.get("de_red")));
        boolean enGrupoAjeno = grupos.stream().anyMatch(g -> !Boolean.TRUE.equals(g.get("de_red")));
        BigDecimal credito = new BigDecimal(c.get("credito").toString());
        BigDecimal propio;
        if (creditoPropioForzado != null) propio = creditoPropioForzado;
        else if (creadoPorF3) propio = BigDecimal.ZERO;
        else if (enGrupoAjeno) propio = credito;
        else if ("CONVENIADO".equals(c.get("tipo")) || enGrupoDeRed) propio = BigDecimal.ZERO;
        else propio = credito;
        Map<String, Object> snap = new LinkedHashMap<>(c);
        snap.put("grupos", grupos);
        jdbc.update("insert into convenio.cliente_previo (cliente_id, credito_propio, snapshot, creado_por_f3) values (?,?,cast(? as jsonb),?)",
                clienteId, propio, json(creadoPorF3 ? null : snap), creadoPorF3);
    }

    private String tipoSinConvenio(Long clienteId) {
        List<Map<String, Object>> prev = jdbc.queryForList("select creado_por_f3, snapshot->>'tipo' as tipo from convenio.cliente_previo where cliente_id = ?", clienteId);
        boolean grupoAjeno = jdbc.queryForObject("select count(*) from personas.cliente_grupo_convenio cg where cg.cliente_id = ?"
                + " and not exists (select 1 from convenio.empresa_par p where p.grupo_convenio_id = cg.grupo_convenio_id)", Integer.class, clienteId) > 0;
        if (grupoAjeno) return "CONVENIADO";
        if (prev.isEmpty() || Boolean.TRUE.equals(prev.get(0).get("creado_por_f3")) || prev.get(0).get("tipo") == null) return "NORMAL";
        String t = prev.get(0).get("tipo").toString();
        return "CONVENIADO".equals(t) ? "NORMAL" : t;
    }

    // ---- carga inicial (fase 0) ----

    /**
     * Importa vínculos confirmados por las dos administraciones (fase 0). No viaja nada entre empresas.
     * Con {@code soloValidar} no escribe: devuelve qué haría con cada fila (dry-run).
     */
    @Transactional
    public List<Map<String, Object>> importar(Long par, List<Map<String, Object>> filas, boolean soloValidar) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('convenio-par'), ?::int)", Object.class, par.intValue());
        Long grupo = jdbc.queryForObject("select grupo_convenio_id from convenio.empresa_par where id = ?", Long.class, par);
        List<Map<String, Object>> r = new ArrayList<>();
        for (Map<String, Object> f : filas) {
            Map<String, Object> res = new LinkedHashMap<>(f);
            Long clienteId = f.get("clienteId") == null ? null : num(f.get("clienteId"));
            String idRemoto = f.get("idRemoto") == null ? null : f.get("idRemoto").toString();
            String tipoDoc = f.get("tipoDoc") == null ? "CI" : f.get("tipoDoc").toString();
            String estado = f.get("estado") == null ? "ACTIVO" : f.get("estado").toString().toUpperCase();
            String error = null;
            String canonico = null;
            try {
                canonico = DocumentoCanonico.de(tipoDoc, String.valueOf(f.get("documento")));
            } catch (RuntimeException e) {
                error = "documento inválido";
            }
            if (error == null && (clienteId == null || idRemoto == null)) error = "falta cliente o id remoto";
            if (error == null && !"ACTIVO".equals(estado) && !"BAJA".equals(estado)) error = "estado inválido";
            if (error == null && grupo == null) error = "la empresa par no tiene grupo de convenio";
            if (error == null) {
                List<Map<String, Object>> c = jdbc.queryForList("select p.documento from personas.cliente c join personas.persona p on p.id = c.persona_id where c.id = ?", clienteId);
                if (c.isEmpty()) error = "el cliente no existe";
                else {
                    String docCliente;
                    try {
                        docCliente = DocumentoCanonico.de(tipoDoc, String.valueOf(c.get(0).get("documento")));
                    } catch (RuntimeException e) {
                        docCliente = null;
                    }
                    if (!canonico.equals(docCliente)) error = "el documento no coincide con el del cliente";
                }
            }
            if (error == null && vinculoPorRemoto(par, idRemoto) != null) error = "ya existe un vínculo con ese id remoto";
            res.put("resultado", error != null ? "ERROR: " + error : ("BAJA".equals(estado) ? "BAJA" : "ACTIVO"));
            r.add(res);
            if (error != null || soloValidar) continue;
            lockCliente(clienteId);
            BigDecimal propio = f.get("creditoPropio") == null ? BigDecimal.ZERO : new BigDecimal(f.get("creditoPropio").toString());
            tomarPrevio(clienteId, false, propio);
            BigDecimal credito = jdbc.queryForObject("select coalesce(credito, 0) from personas.cliente where id = ?", BigDecimal.class, clienteId);
            java.sql.Timestamp fb = f.get("fechaBaja") == null ? null : java.sql.Timestamp.valueOf(LocalDate.parse(f.get("fechaBaja").toString()).atStartOfDay());
            jdbc.update("insert into convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico, id_remoto, cliente_id, estado, version,"
                            + " limite_convenio, fecha_baja, motivo_revision) values (?,?,?,?,?,?,0,?,?,'FASE0')",
                    par, tipoDoc, canonico, idRemoto, clienteId, estado, credito, "BAJA".equals(estado) ? (fb != null ? fb : new java.sql.Timestamp(System.currentTimeMillis())) : null);
            if ("ACTIVO".equals(estado)) {
                agregarAGrupo(clienteId, grupo);
                recalcularCredito(clienteId);
            } else {
                aplicarBajaEnCliente(clienteId, par);
            }
        }
        return r;
    }

    /** Ids remotos de los vínculos vigentes con esa par, para preguntarle su estado (conciliación). */
    public List<String> idsVigentes(Long par) {
        return jdbc.queryForList("select id_remoto from convenio.vinculo where empresa_par_id = ? and estado in ('ACTIVO','SUSPENDIDO') order by id",
                String.class, par);
    }

    /**
     * Conciliación con la respuesta de {@code convenioEstadoFuncionarios} de la empleadora: los INACTIVO se dan de
     * baja (versión local +1, sin pisar un evento posterior que traiga una versión mayor).
     */
    @Transactional
    public int conciliar(Long par, List<Map<String, Object>> estados) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('convenio-par'), ?::int)", Object.class, par.intValue());
        int n = 0;
        for (Map<String, Object> e : estados) {
            if (!"INACTIVO".equals(e.get("estado"))) continue;
            Map<String, Object> v = vinculoPorRemoto(par, String.valueOf(e.get("idRemoto")));
            if (v == null || !"ACTIVO".equals(v.get("estado"))) continue;
            baja(par, v.get("id_remoto").toString(), num(v.get("version")) + 1, e.get("fechaEgreso") == null ? null : e.get("fechaEgreso").toString());
            n++;
        }
        return n;
    }

    // ---- revisión y vuelta atrás ----

    /** Resolución manual de un vínculo: lo asocia a un cliente (ACTIVO), o lo ignora (BAJA). */
    @Transactional
    public Map<String, Object> resolver(Long vinculoId, Long clienteId, boolean ignorar, String usuario) {
        Map<String, Object> v = jdbc.queryForMap("select * from convenio.vinculo where id = ? for update", vinculoId);
        Long par = num(v.get("empresa_par_id"));
        String motivo = MANUAL + (usuario == null ? "" : usuario);
        if (ignorar) {
            jdbc.update("update convenio.vinculo set estado = 'BAJA', requiere_revision = false, motivo_revision = ?, actualizado_en = now() where id = ?", motivo, vinculoId);
        } else {
            if (clienteId == null) throw new IllegalArgumentException("Falta el cliente");
            lockCliente(clienteId);
            tomarPrevio(clienteId, false, null);
            Long grupo = jdbc.queryForObject("select grupo_convenio_id from convenio.empresa_par where id = ?", Long.class, par);
            if (grupo == null) throw new IllegalArgumentException("La empresa par no tiene grupo de convenio");
            jdbc.update("update convenio.vinculo set cliente_id = ?, estado = 'ACTIVO', requiere_revision = false, motivo_revision = ?,"
                    + " limite_convenio = coalesce(limite_convenio, ?), actualizado_en = now() where id = ?",
                    clienteId, motivo, limiteAlta(jdbc.queryForMap("select limite_credito_alta from convenio.empresa_par where id = ?", par), grupo), vinculoId);
            agregarAGrupo(clienteId, grupo);
            jdbc.update("update personas.cliente set tipo = 'CONVENIADO', activo = true where id = ?", clienteId);
            recalcularCredito(clienteId);
        }
        return jdbc.queryForMap("select * from convenio.vinculo where id = ?", vinculoId);
    }

    /**
     * Devuelve a su estado previo a todos los clientes tocados por vínculos de esa par (o de todas, con null).
     * Un cliente con vínculos de varias pares se restaura cuando se restaura la última (su snapshot es uno solo).
     */
    @Transactional
    public int restaurar(Long par, Long vinculoId) {
        List<Map<String, Object>> vs = jdbc.queryForList("select id, cliente_id from convenio.vinculo where"
                + " (cast(? as bigint) is null or empresa_par_id = ?) and (cast(? as bigint) is null or id = ?) and motivo_revision is distinct from 'RESTAURADO'",
                par, par, vinculoId, vinculoId);
        int n = 0;
        for (Map<String, Object> v : vs) {
            jdbc.update("update convenio.vinculo set estado = 'BAJA', motivo_revision = 'RESTAURADO', requiere_revision = false,"
                    + " actualizado_en = now() where id = ?", v.get("id"));
            if (v.get("cliente_id") == null) continue;
            Long cid = num(v.get("cliente_id"));
            Integer otros = jdbc.queryForObject("select count(*) from convenio.vinculo where cliente_id = ? and motivo_revision is distinct from 'RESTAURADO'",
                    Integer.class, cid);
            if (otros > 0) continue;
            lockCliente(cid);
            restaurarCliente(cid);
            n++;
        }
        return n;
    }

    private void restaurarCliente(Long cid) {
        List<Map<String, Object>> prev = jdbc.queryForList("select creado_por_f3, snapshot::text as snapshot from convenio.cliente_previo"
                + " where cliente_id = ? and restaurado_en is null", cid);
        if (prev.isEmpty()) return;
        // grupos de la red fuera; los previos vuelven
        jdbc.update("delete from personas.cliente_grupo_convenio cg where cg.cliente_id = ?"
                + " and exists (select 1 from convenio.empresa_par p where p.grupo_convenio_id = cg.grupo_convenio_id)", cid);
        if (Boolean.TRUE.equals(prev.get(0).get("creado_por_f3")) || prev.get(0).get("snapshot") == null) {
            jdbc.update("update personas.cliente set credito = 0, activo = false, tipo = 'NORMAL' where id = ?", cid);
        } else {
            try {
                JsonNode s = objectMapper.readTree(prev.get(0).get("snapshot").toString());
                jdbc.update("update personas.cliente set credito = ?, activo = ?, tipo = cast(? as personas.tipo_cliente) where id = ?",
                        new BigDecimal(s.path("credito").asText("0")), s.path("activo").asBoolean(true), s.path("tipo").asText("NORMAL"), cid);
                for (JsonNode g : s.path("grupos")) {
                    long gid = g.path("grupo_convenio_id").asLong();
                    jdbc.update("insert into personas.cliente_grupo_convenio (cliente_id, grupo_convenio_id, principal)"
                            + " select ?, ?, ? where not exists (select 1 from personas.cliente_grupo_convenio where cliente_id = ? and grupo_convenio_id = ?)",
                            cid, gid, g.path("principal").asBoolean(false), cid, gid);
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException("Snapshot ilegible del cliente " + cid, e);
            }
        }
        jdbc.update("update convenio.cliente_previo set restaurado_en = now() where cliente_id = ?", cid);
    }

    public List<Map<String, Object>> vinculos(Long par, String estado, Boolean soloRevision) {
        return jdbc.queryForList("select v.*, c.credito as credito_cliente from convenio.vinculo v left join personas.cliente c on c.id = v.cliente_id"
                + " where (cast(? as bigint) is null or v.empresa_par_id = ?) and (cast(? as text) is null or v.estado = ?)"
                + " and (cast(? as boolean) is null or v.requiere_revision = ?)"
                + " order by v.id", par, par, estado, estado, soloRevision, soloRevision);
    }

    // ---- auxiliares ----

    private Long crearCliente(Long personaId, String canonico, String nombre) {
        Long pid = personaId;
        if (pid == null) {
            pid = jdbc.queryForObject("insert into personas.persona (nombre, documento, creado_en) values (?,?,now()) returning id",
                    Long.class, nombre == null ? canonico : nombre.toUpperCase(), canonico);
        }
        Long cid = jdbc.queryForObject("insert into personas.cliente (persona_id, credito, tipo, activo) values (?,0,'CONVENIADO',true) returning id",
                Long.class, pid);
        tomarPrevio(cid, true, BigDecimal.ZERO);
        return cid;
    }

    private void agregarAGrupo(Long clienteId, Long grupo) {
        if (!jdbc.queryForList("select 1 from convenio.cliente_previo where cliente_id = ?", clienteId).isEmpty()) {
            // ya tomado
        } else {
            tomarPrevio(clienteId, false, null);
        }
        boolean tienePrincipal = jdbc.queryForObject("select count(*) from personas.cliente_grupo_convenio where cliente_id = ? and principal",
                Integer.class, clienteId) > 0;
        jdbc.update("insert into personas.cliente_grupo_convenio (cliente_id, grupo_convenio_id, principal)"
                + " select ?, ?, ? where not exists (select 1 from personas.cliente_grupo_convenio where cliente_id = ? and grupo_convenio_id = ?)",
                clienteId, grupo, !tienePrincipal, clienteId, grupo);
    }

    private void quitarDeGrupo(Long clienteId, Long grupo) {
        jdbc.update("delete from personas.cliente_grupo_convenio where cliente_id = ? and grupo_convenio_id = ?", clienteId, grupo);
    }

    private boolean otroVinculoActivoEnGrupo(Long clienteId, Long grupo) {
        return jdbc.queryForObject("select count(*) from convenio.vinculo v join convenio.empresa_par p on p.id = v.empresa_par_id"
                + " where v.cliente_id = ? and v.estado = 'ACTIVO' and p.grupo_convenio_id = ?", Integer.class, clienteId, grupo) > 0;
    }

    private BigDecimal limiteAlta(Map<String, Object> par0, Long grupo) {
        if (par0.get("limite_credito_alta") != null) return new BigDecimal(par0.get("limite_credito_alta").toString());
        if (grupo == null) return BigDecimal.ZERO;
        BigDecimal g = jdbc.queryForObject("select limite_credito from personas.grupo_convenio where id = ?", BigDecimal.class, grupo);
        return g == null ? BigDecimal.ZERO : g;
    }

    private List<Map<String, Object>> clientesPorDocumento(String tipoDoc, String canonico) {
        List<Map<String, Object>> r = new ArrayList<>();
        for (Map<String, Object> c : jdbc.queryForList("select c.id, p.documento from personas.cliente c join personas.persona p on p.id = c.persona_id"
                + " where regexp_replace(p.documento, '[^0-9A-Za-z]', '', 'g') = regexp_replace(?, '[^0-9A-Za-z]', '', 'g')", canonico)) {
            try {
                if (canonico.equals(DocumentoCanonico.de(tipoDoc, String.valueOf(c.get("documento"))))) r.add(c);
            } catch (RuntimeException ignored) {
                // otro formato: no es la misma persona
            }
        }
        return r;
    }

    private List<Long> personasPorDocumento(String tipoDoc, String canonico) {
        List<Long> r = new ArrayList<>();
        for (Map<String, Object> p : jdbc.queryForList("select id, documento from personas.persona"
                + " where regexp_replace(documento, '[^0-9A-Za-z]', '', 'g') = regexp_replace(?, '[^0-9A-Za-z]', '', 'g')", canonico)) {
            try {
                if (canonico.equals(DocumentoCanonico.de(tipoDoc, String.valueOf(p.get("documento"))))) r.add(num(p.get("id")));
            } catch (RuntimeException ignored) {
                // otro formato
            }
        }
        return r;
    }

    private boolean esFuncionarioPropio(List<Long> personas) {
        if (personas.isEmpty()) return false;
        return jdbc.queryForObject("select count(*) from personas.funcionario where persona_id = ? and activo", Integer.class, personas.get(0)) > 0;
    }

    private Map<String, Object> vinculoPorRemoto(Long par, String idRemoto) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.vinculo where empresa_par_id = ? and id_remoto = ? for update", par, idRemoto);
        return l.isEmpty() ? null : l.get(0);
    }

    private Map<String, Object> vinculoVigentePorDocumento(Long par, String tipoDoc, String canonico) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.vinculo where empresa_par_id = ? and tipo_doc = ?"
                + " and documento_canonico = ? and estado <> 'BAJA' order by id limit 1 for update", par, tipoDoc, canonico);
        return l.isEmpty() ? null : l.get(0);
    }

    private void lockDocumento(String canonico) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('convenio-doc'), hashtext(?))", Object.class, canonico);
    }

    private void lockCliente(Long clienteId) {
        jdbc.queryForObject("select id from personas.cliente where id = ? for update", Long.class, clienteId);
    }

    private static boolean esManual(Map<String, Object> v) {
        Object m = v.get("motivo_revision");
        return m != null && m.toString().startsWith(MANUAL);
    }

    private String json(Object o) {
        if (o == null) return null;
        try {
            return objectMapper.writeValueAsString(o);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String texto(JsonNode p, String campo) {
        JsonNode n = p.get(campo);
        return n == null || n.isNull() || n.asText().trim().isEmpty() ? null : n.asText().trim();
    }

    private static long num(Object o) {
        // Por GraphQL los ID llegan como texto (convenioVinculosImportar: clienteId es ID!); desde la base, como número.
        if (o instanceof Number) return ((Number) o).longValue();
        return Long.parseLong(o.toString().trim());
    }
}
