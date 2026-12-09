package com.franco.dev.convenio;

import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GraphQL de la F4 de la red de convenios (#746): lotes de cierre mensual. Acreedora: ADMIN o CONVENIO ADMIN.
 * Revisión de la empleadora: además RRHH GESTIONAR. Todo con la red encendida.
 */
@Component
public class ConvenioLoteGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    static final String[] ROLES_RRHH = {"ADMIN", "CONVENIO ADMIN", "RRHH GESTIONAR"};

    private final ConvenioConfig config;
    private final TesoreriaSecurityService seguridad;
    private final CierreConvenioService cierres;
    private final CierreConfigService configuracion;

    public ConvenioLoteGraphQL(ConvenioConfig config, TesoreriaSecurityService seguridad, CierreConvenioService cierres,
                               CierreConfigService configuracion) {
        this.config = config;
        this.seguridad = seguridad;
        this.cierres = cierres;
        this.configuracion = configuracion;
    }

    private void exigir(String... roles) {
        if (!seguridad.hasAnyRole(roles)) throw new GraphQLException("No autorizado: hace falta el rol " + String.join(" o ", roles) + ".");
        config.exigirHabilitada();
    }

    private Long usuarioId() {
        com.franco.dev.domain.personas.Usuario u = seguridad.currentUsuario();
        return u == null ? null : u.getId();
    }

    /** Fechas y montos como texto (el esquema los declara String). */
    static Map<String, Object> grafo(Map<String, Object> m) {
        if (m == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : m.entrySet()) {
            Object v = e.getValue();
            if (v instanceof BigDecimal) v = ((BigDecimal) v).toPlainString();
            else if (v instanceof java.util.Date || v instanceof java.time.temporal.Temporal) v = v.toString();
            else if (v instanceof List) continue; // los ítems van por convenioLoteItems (un Map no admite listas anidadas)
            out.put(e.getKey(), v);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> convenioLoteItems(String uuid) {
        exigir(ROLES_RRHH);
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Object x : (List<Object>) cierres.buscar(uuid).get("items")) out.add(grafo((Map<String, Object>) x));
        } catch (RuntimeException e) {
            throw new GraphQLException(e.getMessage());
        }
        return out;
    }

    private Map<String, Object> ejecutar(java.util.function.Supplier<Map<String, Object>> f) {
        try {
            return grafo(f.get());
        } catch (RuntimeException e) {
            throw new GraphQLException(e.getMessage());
        }
    }

    public List<Map<String, Object>> convenioLotes(Long empresaParId, String estado) {
        exigir(ROLES_RRHH);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : cierres.listar(empresaParId, estado)) out.add(grafo(m));
        return out;
    }

    public Map<String, Object> convenioLote(String uuid) {
        exigir(ROLES_RRHH);
        return ejecutar(() -> cierres.buscar(uuid));
    }

    public Map<String, Object> convenioLoteProponer(Long empresaParId, String periodo, Boolean forzarReplica, String motivo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        return ejecutar(() -> {
            String uuid = cierres.proponer(empresaParId, periodo, Boolean.TRUE.equals(forzarReplica), motivo, usuarioId());
            return uuid == null ? null : cierres.buscar(uuid);
        });
    }

    public Map<String, Object> convenioLoteProponerEgreso(Long empresaParId, String idRemoto) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        return ejecutar(() -> {
            String uuid = cierres.proponerEgreso(empresaParId, idRemoto, usuarioId());
            return uuid == null ? null : cierres.buscar(uuid);
        });
    }

    public Map<String, Object> convenioLoteItemRetirar(String uuid, String itemUuid, String motivo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        return ejecutar(() -> cierres.retirarItem(uuid, itemUuid, motivo, usuarioId()));
    }

    public Map<String, Object> convenioLoteReproponer(String uuid, String motivo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        return ejecutar(() -> cierres.reproponer(uuid, motivo, usuarioId()));
    }

    public Map<String, Object> convenioLoteItemObservar(String uuid, String itemUuid, String motivo) {
        exigir(ROLES_RRHH);
        return ejecutar(() -> cierres.observarItem(uuid, itemUuid, motivo, usuarioId()));
    }

    public Map<String, Object> convenioLoteConfirmar(String uuid) {
        exigir(ROLES_RRHH);
        return ejecutar(() -> cierres.confirmar(uuid, usuarioId()));
    }

    public Map<String, Object> convenioLotePedirAnulacion(String uuid, String motivo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        return ejecutar(() -> cierres.pedirAnulacion(uuid, motivo, usuarioId()));
    }

    /** Para la empresa par (conciliación diaria): estado, versión, total y hash de los lotes pedidos que tiene con ella. */
    @ConvenioPar
    public List<Map<String, Object>> convenioLoteEstado(List<String> uuids) {
        ConvenioParAuthentication par = ConvenioParAuthentication.actual();
        if (uuids.size() > 500) throw new GraphQLException("Demasiados lotes (máximo 500)");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : cierres.estadoParaPar(par.getEmpresaParId(), uuids)) out.add(grafo(m));
        return out;
    }

    public Integer convenioEmpresaParCierre(Long empresaParId, Integer diaCorte, Boolean liquidaEnSistema, String inicioRed, String motivo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        try {
            return configuracion.configurar(empresaParId, diaCorte, liquidaEnSistema,
                    inicioRed == null ? null : java.time.LocalDate.parse(inicioRed), motivo, usuarioId());
        } catch (RuntimeException e) {
            throw new GraphQLException(e.getMessage());
        }
    }
}
