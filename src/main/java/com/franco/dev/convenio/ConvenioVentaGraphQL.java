package com.franco.dev.convenio;

import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * GraphQL de la red venta por venta (#746 F4 v2). Permisos:
 * <ul>
 * <li>Empleadora (reclamar, retirar, no descontar, vincular, límites, descuento manual): RRHH GESTIONAR o CONVENIO ADMIN.</li>
 * <li>Vendedora (corregir, rechazar reclamo): CONVENIO ADMIN o tesorería.</li>
 * <li>Configuración y cierre a mano: CONVENIO ADMIN.</li>
 * <li>Consultas: RRHH VER/GESTIONAR, tesorería o CONVENIO ADMIN.</li>
 * </ul>
 * Todo exige la red encendida, salvo las consultas.
 */
@Component
public class ConvenioVentaGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    static final String[] ROLES_RRHH = {"RRHH GESTIONAR", ConvenioGraphQL.ROL_ADMIN};
    static final String[] ROLES_LECTURA = {"RRHH VER", "RRHH GESTIONAR", ConvenioGraphQL.ROL_ADMIN};

    private final ConvenioConfig config;
    private final TesoreriaSecurityService seguridad;
    private final VentaRedService ventas;
    private final VentaRedDescuentos descuentos;
    private final CierrePeriodoService cierres;
    private final CierreConfigService configuracion;
    private final JdbcTemplate jdbc;
    private final LimiteRedService limites;

    public ConvenioVentaGraphQL(ConvenioConfig config, TesoreriaSecurityService seguridad, VentaRedService ventas,
                                VentaRedDescuentos descuentos, CierrePeriodoService cierres, CierreConfigService configuracion,
                                JdbcTemplate jdbc, LimiteRedService limites) {
        this.limites = limites;
        this.config = config;
        this.seguridad = seguridad;
        this.ventas = ventas;
        this.descuentos = descuentos;
        this.cierres = cierres;
        this.configuracion = configuracion;
        this.jdbc = jdbc;
    }

    private void exigir(String... roles) {
        if (!seguridad.hasAnyRole(roles)) throw new GraphQLException("No autorizado: hace falta uno de estos roles: " + String.join(", ", roles));
        config.exigirHabilitada();
    }

    private void exigirTesoreriaOAdmin() {
        if (!seguridad.hasAnyRole(TesoreriaSecurityService.TODOS) && !seguridad.hasAnyRole(ConvenioGraphQL.ROL_ADMIN))
            throw new GraphQLException("No autorizado: hace falta tesorería o CONVENIO ADMIN.");
        config.exigirHabilitada();
    }

    private void exigirLectura() {
        if (!seguridad.hasAnyRole(ROLES_LECTURA) && !seguridad.hasAnyRole(TesoreriaSecurityService.TODOS))
            throw new GraphQLException("No autorizado para ver la red de convenios.");
    }

    private Long usuarioId() {
        com.franco.dev.domain.personas.Usuario u = seguridad.currentUsuario();
        return u == null ? null : u.getId();
    }

    private static <T> T capturar(java.util.function.Supplier<T> f) {
        try {
            return f.get();
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new GraphQLException(e.getMessage());
        }
    }

    private static Map<String, Object> salida(Map<String, Object> v) {
        if (v == null) return null;
        Map<String, Object> m = new HashMap<>(v);
        if (m.get("uuid_txt") != null) m.put("uuid", m.get("uuid_txt"));
        else m.put("uuid", String.valueOf(m.get("uuid")));
        for (String k : new String[]{"monto", "monto_original", "descontado", "total", "monto_venta", "monto_descontado", "remanente", "reintegro", "neto"})
            if (m.get(k) instanceof BigDecimal) m.put(k, VentaRedHash.monto((BigDecimal) m.get(k)));
        if (m.get("fecha") != null) m.put("fecha", String.valueOf(m.get("fecha")));
        if (m.get("deuda_uuid") != null) m.put("deuda_uuid", String.valueOf(m.get("deuda_uuid")));
        return m;
    }

    // ---------------------------------------------------------------- consultas

    public List<Map<String, Object>> convenioVentasRed(String rol, Long empresaParId, String estado, String periodo, Long funcionarioId,
                                                       Integer limite, Integer offset) {
        exigirLectura();
        if (!"VENDEDORA".equals(rol) && !"EMPLEADORA".equals(rol)) throw new GraphQLException("rol: VENDEDORA o EMPLEADORA");
        List<Map<String, Object>> l = ventas.listar(rol, empresaParId, estado, periodo, funcionarioId, limite == null ? 100 : limite,
                offset == null ? 0 : offset);
        l.replaceAll(ConvenioVentaGraphQL::salida);
        return l;
    }

    public List<Map<String, Object>> convenioCierresPeriodo(Long empresaParId, String periodo) {
        exigirLectura();
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.cierre_periodo where (cast(? as bigint) is null or empresa_par_id = cast(? as bigint))"
                + " and (cast(? as varchar) is null or periodo = cast(? as varchar)) order by periodo desc, rol", empresaParId, empresaParId, periodo, periodo);
        l.replaceAll(ConvenioVentaGraphQL::salida);
        return l;
    }

    public List<Map<String, Object>> convenioAnexoLiquidacion(String liquidacionTipo, Long liquidacionId) {
        exigirLectura();
        List<Map<String, Object>> l = descuentos.anexo(liquidacionTipo, liquidacionId);
        l.replaceAll(ConvenioVentaGraphQL::salida);
        return l;
    }

    // ---------------------------------------------------------------- empleadora

    public Map<String, Object> convenioVentaReclamar(String uuid, String motivo, String nota) {
        exigir(ROLES_RRHH);
        return salida(capturar(() -> ventas.reclamar(uuid, motivo, nota, usuarioId())));
    }

    public Map<String, Object> convenioVentaRetirarReclamo(String uuid) {
        exigir(ROLES_RRHH);
        return salida(capturar(() -> ventas.retirarReclamo(uuid, usuarioId())));
    }

    public Map<String, Object> convenioVentaNoDescontar(String uuid, String motivo) {
        exigir(ROLES_RRHH);
        return salida(capturar(() -> ventas.noDescontar(uuid, motivo, usuarioId())));
    }

    public Map<String, Object> convenioVentaVincular(String uuid, Long funcionarioId) {
        exigir(ROLES_RRHH);
        return salida(capturar(() -> ventas.vincular(uuid, funcionarioId, usuarioId())));
    }

    /** Crédito de los funcionarios adheridos en cada empresa de la red, para verlo y cambiarlo (#830). */
    public LimiteRedService.Limites convenioLimites() {
        exigir(ROLES_LECTURA);
        return limites.listar();
    }

    public Boolean convenioLimiteAsignar(Long empresaParId, Long funcionarioId, String limite, String descontable) {
        exigir(ROLES_RRHH);
        return capturar(() -> {
            ventas.asignarLimite(empresaParId, funcionarioId, new BigDecimal(limite),
                    descontable == null || descontable.trim().isEmpty() ? null : new BigDecimal(descontable), usuarioId());
            return true;
        });
    }

    public Integer convenioDescuentoManual(Long empresaParId, String periodo, List<String> excepciones) {
        exigir(ROLES_RRHH);
        return capturar(() -> descuentos.descuentoManual(empresaParId, periodo, excepciones));
    }

    /** Reporte del período (descuento manual y reintegros) para la planilla de la empleadora sin liquidación en el sistema. */
    public List<Map<String, Object>> convenioReportePeriodo(Long empresaParId, String periodo) {
        exigirLectura();
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Map<String, Object> r : descuentos.reportePeriodo(empresaParId, periodo)) out.add(salida(r));
        return out;
    }

    public String convenioReportePeriodoExcel(Long empresaParId, String periodo) {
        exigirLectura();
        return descuentos.reportePeriodoExcelBase64(empresaParId, periodo);
    }

    // ---------------------------------------------------------------- vendedora

    public Map<String, Object> convenioVentaCorregir(String uuid, String monto, String motivo) {
        exigirTesoreriaOAdmin();
        return salida(capturar(() -> ventas.corregir(uuid, new BigDecimal(monto), motivo, usuarioId())));
    }

    public Map<String, Object> convenioVentaRechazarReclamo(String uuid, String evidencia) {
        exigirTesoreriaOAdmin();
        return salida(capturar(() -> ventas.rechazarReclamo(uuid, evidencia, usuarioId())));
    }

    // ---------------------------------------------------------------- administración

    public String convenioCerrarPeriodo(Long empresaParId, String periodo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        if (periodo == null || !periodo.matches("\\d{4}-\\d{2}")) throw new GraphQLException("Período inválido, se espera 'YYYY-MM'");
        return capturar(() -> {
            ventas.emitirPar(empresaParId);
            BigDecimal t = cierres.cerrar(empresaParId, periodo);
            return t == null ? null : VentaRedHash.monto(t);
        });
    }

    /** Cancela a mano el saldo negativo de un cierre (deuda a favor de la empleadora) antes de que lo absorba el cierre siguiente. */
    public String convenioCierreCancelarSaldo(Long empresaParId, String periodo) {
        exigir(ConvenioGraphQL.ROL_ADMIN);
        return capturar(() -> cierres.cancelarSaldo(empresaParId, periodo, usuarioId()));
    }

    public Integer convenioEmpresaParRed(Long empresaParId, Boolean liquidaEnSistema, String inicioRed, String motivo) {
        if (!seguridad.hasAnyRole(ConvenioGraphQL.ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
        return capturar(() -> configuracion.configurar(empresaParId, liquidaEnSistema,
                inicioRed == null || inicioRed.trim().isEmpty() ? null : LocalDate.parse(inicioRed.trim()), motivo, usuarioId()));
    }
}
