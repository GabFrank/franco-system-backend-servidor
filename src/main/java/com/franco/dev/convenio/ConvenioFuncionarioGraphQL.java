package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GraphQL de la F3 de la red de convenios (#746): adhesiones (empleadora), vínculos (acreedora) y la consulta de
 * estado para la empresa par. Administración: rol ADMIN o CONVENIO ADMIN y la red encendida (como el resto).
 */
@Component
public class ConvenioFuncionarioGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final ConvenioConfig config;
    private final TesoreriaSecurityService seguridad;
    private final ConvenioFuncionarioEmisor emisor;
    private final ConvenioFuncionarioReceptor receptor;
    private final EmpresaParService empresas;
    private final ConvenioParCliente parCliente;
    private final JdbcTemplate jdbc;

    public ConvenioFuncionarioGraphQL(ConvenioConfig config, TesoreriaSecurityService seguridad, ConvenioFuncionarioEmisor emisor,
                                      ConvenioFuncionarioReceptor receptor, EmpresaParService empresas,
                                      ConvenioParCliente parCliente, JdbcTemplate jdbc) {
        this.config = config;
        this.seguridad = seguridad;
        this.emisor = emisor;
        this.receptor = receptor;
        this.empresas = empresas;
        this.parCliente = parCliente;
        this.jdbc = jdbc;
    }

    private void exigirAdmin() {
        if (!seguridad.hasAnyRole(ConvenioGraphQL.ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
        config.exigirHabilitada();
    }

    /** Restaurar clientes vale también con la red apagada (es la vuelta atrás). */
    private void exigirAdminSinRed() {
        if (!seguridad.hasAnyRole(ConvenioGraphQL.ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
    }

    private Long usuarioId() {
        com.franco.dev.domain.personas.Usuario u = seguridad.currentUsuario();
        return u == null ? null : u.getId();
    }

    private static GraphQLException error(RuntimeException e) {
        return new GraphQLException(e.getMessage());
    }

    // ---- empleadora ----

    public List<Map<String, Object>> convenioAdhesiones(Long funcionarioId, Long empresaParId) {
        exigirAdmin();
        return emisor.adhesionesDe(funcionarioId, empresaParId);
    }

    public Map<String, Object> convenioAdhesionGuardar(Long funcionarioId, Long empresaParId, String tipo, Boolean activo, String constancia) {
        exigirAdmin();
        try {
            return emisor.guardarAdhesion(funcionarioId, empresaParId, tipo, Boolean.TRUE.equals(activo), constancia, usuarioId());
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    public Integer convenioAdhesionesImportar(Long empresaParId, List<Long> funcionarioIds, String constancia) {
        exigirAdmin();
        try {
            return emisor.importarAdhesionesSoloBaja(empresaParId, funcionarioIds, constancia, usuarioId());
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    public Integer convenioReenviarFuncionario(Long funcionarioId) {
        exigirAdmin();
        return emisor.reenviar(funcionarioId);
    }

    /** Para la empresa par (lista blanca): estado solo de los funcionarios con adhesión hacia ella. */
    @ConvenioPar
    public List<Map<String, Object>> convenioEstadoFuncionarios(List<String> idsRemotos) {
        ConvenioParAuthentication par = ConvenioParAuthentication.actual();
        if (idsRemotos.size() > 2000) throw new GraphQLException("Demasiados ids (máximo 2000)");
        return emisor.estadoParaPar(par.getEmpresaParId(), idsRemotos);
    }

    // ---- acreedora ----

    /** Para la empleadora (lista blanca): crédito actual acá de sus propios funcionarios (#830). */
    @ConvenioPar
    public List<Map<String, Object>> convenioCreditoFuncionarios(List<String> idsRemotos) {
        ConvenioParAuthentication par = ConvenioParAuthentication.actual();
        if (idsRemotos.size() > 2000) throw new GraphQLException("Demasiados ids (máximo 2000)");
        return receptor.creditosParaPar(par.getEmpresaParId(), idsRemotos);
    }

    public Boolean convenioEmpresaParGrupo(Long empresaParId, Long grupoConvenioId, String limiteCreditoAlta) {
        exigirAdmin();
        jdbc.update("update convenio.empresa_par set grupo_convenio_id = ?, limite_credito_alta = ? where id = ?",
                grupoConvenioId, limiteCreditoAlta == null || limiteCreditoAlta.trim().isEmpty() ? null : new BigDecimal(limiteCreditoAlta.trim()),
                empresaParId);
        return true;
    }

    public List<Map<String, Object>> convenioVinculos(Long empresaParId, String estado, Boolean soloRevision) {
        exigirAdmin();
        return receptor.vinculos(empresaParId, estado, soloRevision);
    }

    public List<Map<String, Object>> convenioVinculosImportar(Long empresaParId, List<Map<String, Object>> filas, Boolean soloValidar) {
        exigirAdmin();
        try {
            return receptor.importar(empresaParId, filas, Boolean.TRUE.equals(soloValidar));
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    /** Le pregunta a la empleadora el estado de los vínculos vigentes y da de baja a los que egresaron. */
    public Integer convenioConciliarVinculos(Long empresaParId) {
        exigirAdmin();
        try {
            return conciliar(empresaParId);
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    public int conciliar(Long empresaParId) {
        List<String> ids = receptor.idsVigentes(empresaParId);
        if (ids.isEmpty()) return 0;
        Map<String, Object> par = empresas.buscar(empresaParId);
        List<Map<String, Object>> estados = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += 500) {
            Map<String, Object> vars = new LinkedHashMap<>();
            vars.put("ids", ids.subList(i, Math.min(ids.size(), i + 500)));
            JsonNode data = parCliente.ejecutar(empresaParId, String.valueOf(par.get("url_api")),
                    "query($ids:[String]!){ convenioEstadoFuncionarios(idsRemotos:$ids){ idRemoto estado fechaEgreso } }", vars);
            for (JsonNode n : data.path("convenioEstadoFuncionarios")) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("idRemoto", n.path("idRemoto").asText());
                e.put("estado", n.path("estado").asText());
                e.put("fechaEgreso", n.path("fechaEgreso").isNull() ? null : n.path("fechaEgreso").asText(null));
                estados.add(e);
            }
        }
        return receptor.conciliar(empresaParId, estados);
    }

    public Map<String, Object> convenioVinculoResolver(Long vinculoId, Long clienteId, Boolean ignorar) {
        exigirAdmin();
        try {
            com.franco.dev.domain.personas.Usuario u = seguridad.currentUsuario();
            return receptor.resolver(vinculoId, clienteId, Boolean.TRUE.equals(ignorar), u == null ? null : String.valueOf(u.getId()));
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    public Integer convenioVinculoRestaurar(Long vinculoId) {
        exigirAdminSinRed();
        return receptor.restaurar(null, vinculoId);
    }

    public Integer convenioVinculosRestaurarTodos(Long empresaParId) {
        exigirAdminSinRed();
        return receptor.restaurar(empresaParId, null);
    }
}
