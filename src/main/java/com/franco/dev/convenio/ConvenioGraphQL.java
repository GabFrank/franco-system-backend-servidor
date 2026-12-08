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
    private final String nombrePropio;
    private final String rucPropio;

    public ConvenioGraphQL(ConvenioConfig config, EmpresaParService empresas, ConvenioTokenService tokens,
                           BandejaSalidaService bandeja, ConvenioRecepcionService recepcion,
                           TesoreriaSecurityService seguridad, DeudaEmpresaService deudas,
                           @Value("${convenio.propio.nombre:}") String nombrePropio,
                           @Value("${convenio.propio.ruc:}") String rucPropio) {
        this.config = config;
        this.empresas = empresas;
        this.tokens = tokens;
        this.bandeja = bandeja;
        this.recepcion = recepcion;
        this.seguridad = seguridad;
        this.deudas = deudas;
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
}
