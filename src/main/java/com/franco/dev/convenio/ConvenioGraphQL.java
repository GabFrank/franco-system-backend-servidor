package com.franco.dev.convenio;

import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Red de convenios (#746), F1.
 * <ul>
 *   <li>Administración (ADMIN o rol CONVENIO ADMIN; NO llevan {@link ConvenioPar}, así que una clave técnica no
 *       las puede usar): empresas par, claves, bandeja.</li>
 *   <li>Para la empresa par (solo con clave técnica): {@code convenioPing} y {@code convenioRecibir}.</li>
 * </ul>
 */
@Component
public class ConvenioGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    public static final String VERSION_CONTRATO = "1";
    static final String ROL_ADMIN = "CONVENIO ADMIN";

    private final ConvenioConfig config;
    private final EmpresaParService empresas;
    private final ConvenioTokenService tokens;
    private final BandejaSalidaService bandeja;
    private final ConvenioRecepcionService recepcion;
    private final TesoreriaSecurityService seguridad;
    private final DeudaEmpresaService deudas;
    private final DeudaMovimientoService movimientos;
    private final CompensacionService compensaciones;
    private final String nombrePropio;
    private final String rucPropio;

    public ConvenioGraphQL(ConvenioConfig config, EmpresaParService empresas, ConvenioTokenService tokens,
                           BandejaSalidaService bandeja, ConvenioRecepcionService recepcion,
                           TesoreriaSecurityService seguridad, DeudaEmpresaService deudas,
                           DeudaMovimientoService movimientos, CompensacionService compensaciones,
                           @Value("${convenio.propio.nombre:}") String nombrePropio,
                           @Value("${convenio.propio.ruc:}") String rucPropio) {
        this.config = config;
        this.empresas = empresas;
        this.tokens = tokens;
        this.bandeja = bandeja;
        this.recepcion = recepcion;
        this.seguridad = seguridad;
        this.deudas = deudas;
        this.movimientos = movimientos;
        this.compensaciones = compensaciones;
        this.nombrePropio = nombrePropio;
        this.rucPropio = rucPropio;
    }

    /** Primero el permiso y después la red: sin permiso no se informa ni si la red está apagada. */
    private void exigirAdmin() {
        if (!seguridad.hasAnyRole(ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
        config.exigirHabilitada();
    }

    private static GraphQLException error(RuntimeException e) {
        return new GraphQLException(e.getMessage());
    }

    // ---- administración ----

    public List<Map<String, Object>> convenioEmpresasPar() {
        exigirAdmin();
        return empresas.listar();
    }

    public Long convenioGuardarEmpresaPar(Long id, String nombre, String ruc, String urlApi, String rol,
                                          Long clienteId, Long proveedorId, Boolean activo) {
        exigirAdmin();
        try {
            return empresas.guardar(id, nombre, ruc, urlApi, rol, clienteId, proveedorId, activo);
        } catch (IllegalArgumentException e) {
            throw error(e);
        }
    }

    public String convenioEmitirToken(Long empresaParId) {
        exigirAdmin();
        if (empresas.buscar(empresaParId) == null) throw new GraphQLException("Empresa par no encontrada");
        org.springframework.security.core.Authentication a =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return tokens.emitir(empresaParId, a != null ? a.getName() : null);
    }

    public Boolean convenioRevocarToken(Long tokenId) {
        exigirAdmin();
        return tokens.revocar(tokenId);
    }

    public List<Map<String, Object>> convenioTokens(Long empresaParId) {
        exigirAdmin();
        return tokens.listar(empresaParId);
    }

    public List<Map<String, Object>> convenioBandeja(String estado, Integer limite) {
        exigirAdmin();
        return bandeja.listar(estado, limite == null ? 100 : Math.min(500, limite));
    }

    public Boolean convenioReintentar(Long id) {
        exigirAdmin();
        return bandeja.reintentar(id);
    }

    // ---- deudas entre empresas (F2a) ----

    public String convenioProponerDeuda(Long empresaParId, String rolPropio, String tipo, String monedaIso, String monto,
                                        String fechaDocumento, String fechaVencimiento, Integer cuotas, String interes,
                                        String concepto, Boolean forzar) {
        exigirAdmin();
        try {
            return deudas.proponer(empresaParId, rolPropio, tipo, monedaIso, new java.math.BigDecimal(monto.trim()),
                    fecha(fechaDocumento), fecha(fechaVencimiento), cuotas,
                    interes == null || interes.trim().isEmpty() ? null : new java.math.BigDecimal(interes.trim()),
                    concepto, Boolean.TRUE.equals(forzar), null);
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioConfirmarDeuda(String uuid) {
        exigirAdmin();
        try {
            return deudas.confirmar(uuid, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioRechazarDeuda(String uuid, String motivo) {
        exigirAdmin();
        try {
            return deudas.rechazar(uuid, motivo, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioPedirAnulacionDeuda(String uuid, String motivo) {
        exigirAdmin();
        try {
            return deudas.pedirAnulacion(uuid, motivo, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioResolverDescuadre(String uuid, String motivo) {
        exigirAdmin();
        try {
            return deudas.resolverDescuadre(uuid, motivo, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioAplicarDeuda(String uuid) {
        exigirAdmin();
        try {
            return deudas.aplicar(uuid, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public List<Map<String, Object>> convenioDeudas(Long empresaParId, String estado) {
        exigirAdmin();
        return deudas.listar(empresaParId, estado);
    }

    public List<Map<String, Object>> convenioSaldoEmpresa(Long empresaParId) {
        exigirAdmin();
        return deudas.saldo(empresaParId);
    }

    private static java.time.LocalDate fecha(String s) {
        return s == null || s.trim().isEmpty() ? null : java.time.LocalDate.parse(s.trim());
    }

    // ---- para la empresa par (lista blanca) ----

    @ConvenioPar
    public Map<String, Object> convenioPing() {
        ConvenioParAuthentication par = ConvenioParAuthentication.actual();
        Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("nombre", nombrePropio);
        r.put("ruc", rucPropio);
        r.put("versionContrato", VERSION_CONTRATO);
        r.put("empresaParId", par != null ? par.getEmpresaParId() : null);
        return r;
    }

    @ConvenioPar
    public String convenioRecibir(String uuid, String tipo, String payload) {
        ConvenioParAuthentication par = ConvenioParAuthentication.actual();
        try {
            return recepcion.recibir(par.getEmpresaParId(), UUID.fromString(uuid), tipo, payload);
        } catch (RuntimeException e) {
            throw error(e);
        }
    }

    // ---- plata de las deudas entre empresas (#746 F2b): permiso de tesorería y después la red ----

    /** Entrada de GraphQL para «dónde sale o entra la plata» (montos como texto: sin decimales flotantes). */
    @lombok.Data
    public static class PlataInput {
        private com.franco.dev.domain.financiero.enums.FuentePago fuente;
        private Long cajaVirtualId;
        private Long cuentaBancariaId;
        private String monedaIso;
        private String monto;
        private String cotizacion;
    }

    private static DeudaMovimientoService.Plata plata(PlataInput in) {
        if (in == null) return null;
        DeudaMovimientoService.Plata p = new DeudaMovimientoService.Plata();
        p.fuente = in.getFuente();
        p.cajaVirtualId = in.getCajaVirtualId();
        p.cuentaBancariaId = in.getCuentaBancariaId();
        p.monedaIso = in.getMonedaIso();
        p.monto = in.getMonto() == null ? null : new java.math.BigDecimal(in.getMonto());
        p.cotizacion = in.getCotizacion() == null ? null : new java.math.BigDecimal(in.getCotizacion());
        return p;
    }

    private Long usuarioId() {
        com.franco.dev.domain.personas.Usuario u = seguridad.currentUsuario();
        return u == null ? null : u.getId();
    }

    public Map<String, Object> convenioRegistrarDesembolso(String deudaUuid, String uuid, PlataInput plata) {
        seguridad.requirePagarCpp();
        config.exigirHabilitada();
        try {
            return movimientos.registrarDesembolso(deudaUuid, uuid, plata(plata), usuarioId());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioPagarDeuda(String deudaUuid, String uuid,
                                                  List<com.franco.dev.graphql.financiero.PagoProveedorGraphQL.LineaPagoInputWrapper> lineas) {
        seguridad.requirePagarCpp();
        config.exigirHabilitada();
        try {
            return movimientos.pagar(deudaUuid, uuid,
                    com.franco.dev.graphql.financiero.PagoProveedorGraphQL.mapLineas(lineas), seguridad.currentUsuario());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioRegistrarDevolucion(String movimientoUuid, String uuid, PlataInput plata, String motivo) {
        seguridad.requirePagarCpp();
        config.exigirHabilitada();
        try {
            return movimientos.registrarDevolucion(movimientoUuid, uuid, plata(plata), motivo, usuarioId());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioPedirAnulacionMovimiento(String uuid, String motivo) {
        seguridad.requirePagarCpp();
        config.exigirHabilitada();
        try {
            return movimientos.pedirAnulacion(uuid, motivo, usuarioId());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioConciliarMovimiento(String uuid, PlataInput plata, String motivoDiferencia) {
        seguridad.requireCobrarCpc();
        config.exigirHabilitada();
        try {
            return movimientos.conciliar(uuid, plata(plata), motivoDiferencia, usuarioId());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public Map<String, Object> convenioRechazarMovimiento(String uuid, String motivo) {
        seguridad.requireCobrarCpc();
        config.exigirHabilitada();
        try {
            return movimientos.rechazar(uuid, motivo, usuarioId());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public List<Map<String, Object>> convenioMovimientosDeuda(String deudaUuid) {
        if (!seguridad.hasAnyRole(TesoreriaSecurityService.TODOS) && !seguridad.hasAnyRole(ROL_ADMIN))
            throw new GraphQLException("No autorizado: hace falta un rol de tesorería.");
        config.exigirHabilitada();
        return movimientos.listar(deudaUuid);
    }

    /** Con la red apagada: no pasa por exigirAdmin (que exige la red encendida). */
    public Map<String, Object> convenioDesvincularDeuda(String uuid, String motivo) {
        if (!seguridad.hasAnyRole(ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
        try {
            Long deudaId = ((Number) deudas.buscar(uuid).get("id")).longValue();
            return deudas.desvincular(uuid, motivo, config.habilitada(), movimientos.tieneMovimientosAbiertos(deudaId), usuarioId());
        } catch (IllegalArgumentException | IllegalStateException | org.springframework.dao.EmptyResultDataAccessException e) {
            throw new GraphQLException(e.getMessage());
        }
    }

    // ---- compensaciones (#746 F2c) ----

    @lombok.Data
    public static class CompensacionItemInput {
        private String deuda;
        private String monto;
    }

    private static List<CompensacionService.Item> items(List<CompensacionItemInput> in) {
        List<CompensacionService.Item> r = new java.util.ArrayList<>();
        if (in != null) for (CompensacionItemInput x : in)
            r.add(new CompensacionService.Item(x.getDeuda(), x.getMonto() == null ? null : new java.math.BigDecimal(x.getMonto())));
        return r;
    }

    private interface Op {
        Map<String, Object> run();
    }

    private Map<String, Object> admin(Op op) {
        exigirAdmin();
        try {
            return op.run();
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public List<Map<String, Object>> convenioSugerirCompensacion(Long empresaParId, String monedaIso) {
        exigirAdmin();
        List<Map<String, Object>> r = new java.util.ArrayList<>();
        for (CompensacionService.Item it : compensaciones.sugerir(empresaParId, monedaIso)) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("deuda", it.deuda);
            m.put("monto", it.monto.toPlainString());
            r.add(m);
        }
        return r;
    }

    public Map<String, Object> convenioProponerCompensacion(Long empresaParId, List<CompensacionItemInput> items) {
        return admin(() -> compensaciones.proponer(empresaParId, items(items), usuarioId()));
    }

    public Map<String, Object> convenioConfirmarCompensacion(String uuid) {
        return admin(() -> compensaciones.confirmar(uuid, usuarioId()));
    }

    public Map<String, Object> convenioRechazarCompensacion(String uuid, String motivo) {
        return admin(() -> compensaciones.rechazar(uuid, motivo, usuarioId()));
    }

    public Map<String, Object> convenioRetirarCompensacion(String uuid, String motivo) {
        return admin(() -> compensaciones.retirar(uuid, motivo, usuarioId()));
    }

    public Map<String, Object> convenioPedirAnulacionCompensacion(String uuid, String motivo) {
        return admin(() -> compensaciones.pedirAnulacion(uuid, motivo, usuarioId()));
    }

    /** Reintento local: también con la red apagada (completa lo que las dos ya acordaron). */
    public Map<String, Object> convenioAplicarCompensacion(String uuid) {
        if (!seguridad.hasAnyRole(ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
        try {
            return compensaciones.aplicar(uuid, usuarioId());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw error(e);
        }
    }

    public List<Map<String, Object>> convenioCompensaciones(Long empresaParId, String estado) {
        exigirAdmin();
        return compensaciones.listar(empresaParId, estado);
    }

    public Map<String, Object> convenioCompensacion(String uuid) {
        exigirAdmin();
        return compensaciones.buscar(uuid);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> convenioCompensacionItems(String uuid) {
        exigirAdmin();
        Map<String, Object> c = compensaciones.buscar(uuid);
        return c == null ? java.util.Collections.emptyList() : (List<Map<String, Object>>) c.get("items");
    }

    /** Con la red apagada también: para saber qué deudas quedaron congeladas. */
    public List<Map<String, Object>> convenioCompensacionesPendientes() {
        if (!seguridad.hasAnyRole(ROL_ADMIN)) throw new GraphQLException("No autorizado: hace falta el rol ADMIN o CONVENIO ADMIN.");
        return compensaciones.pendientes();
    }
}
