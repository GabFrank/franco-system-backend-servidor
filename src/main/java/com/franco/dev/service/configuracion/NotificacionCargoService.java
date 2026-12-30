package com.franco.dev.service.configuracion;

import com.franco.dev.domain.configuracion.NotificacionCargo;
import com.franco.dev.domain.empresarial.Cargo;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.repository.configuracion.NotificacionCargoRepository;
import com.franco.dev.repository.empresarial.CargoRepository;
import com.franco.dev.repository.personas.RoleRepository;
import com.franco.dev.repository.personas.UsuarioRepository;
import graphql.GraphQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Avisos push por cargo: RRHH dice, desde la lista de Cargos, que avisos
 * recibe cada cargo, opcionalmente exigiendo ademas un rol.
 *
 * <p>
 * Regla: los tipos del catalogo salen <b>solo</b> a quien tenga un cargo con
 * el aviso asignado (y el rol, si la linea lo pide). Tener el rol sin el cargo
 * no alcanza, y sin ningun cargo asignado no le llega a nadie. Un tipo con al
 * menos una linea se envia aunque este suspendido.
 *
 * <p>
 * Solo se configuran los avisos del catalogo. Las notificaciones personales
 * (gasto propio, compra a credito, inicio de sesion, nuevo dispositivo, resultado
 * del vale, envio manual) tienen un destinatario fijo y no pasan por aca.
 */
@Service
public class NotificacionCargoService {

    /**
     * Gasto cargado en una caja, para los cargos que lo tengan asignado. No es
     * GASTO: ese es el aviso personal al responsable del gasto.
     */
    public static final String GASTO_REALIZADO = "GASTO_REALIZADO";

    /** Tipo → nombre legible, en el orden en que se muestran. */
    public static final Map<String, String> TIPOS_ASIGNABLES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("RETIRO", "Retiro de caja");
        m.put(GASTO_REALIZADO, "Gasto realizado");
        m.put("VENTA_TRANSFERENCIA", "Venta por transferencia");
        m.put("FACTURA_ALTO_VALOR", "Factura de alto valor");
        m.put("DIFERENCIA_MALETIN", "Diferencia de maletín");
        m.put("COTIZACION_ACTUALIZADA", "Cotización actualizada");
        m.put("VENTA_STOCK_CRITICO", "Venta con stock crítico");
        m.put("AJUSTE_STOCK", "Ajuste de stock");
        m.put("AJUSTE_COSTO", "Ajuste de costo");
        m.put("PRODUCTO_CREADO", "Producto creado");
        m.put("PRECIO_ACTUALIZADO", "Precio actualizado");
        m.put("TRANSFERENCIA_INICIADA", "Transferencia iniciada");
        m.put("CAMBIO_SUCURSAL_PRE_TRANSFERENCIA", "Cambio de sucursal antes de transferir");
        m.put("INVENTARIO_INICIADO", "Inventario iniciado");
        m.put("RRHH_ALERTA", "Alerta diaria de RRHH");
        m.put("RRHH_SOLICITUD", "Solicitudes de RRHH (vales, vacaciones)");
        TIPOS_ASIGNABLES = Collections.unmodifiableMap(m);
    }

    /**
     * Usuarios activos cuyo funcionario activo tiene el cargo de alguna linea
     * del tipo y, si la linea exige rol, tienen ese rol.
     */
    static final String SQL_TIPOS_POR_USUARIO =
            "SELECT DISTINCT nc.tipo_notificacion"
                    + " FROM configuraciones.notificacion_cargo nc"
                    + " JOIN personas.funcionario f ON f.cargo_id = nc.cargo_id AND f.activo IS NOT FALSE"
                    + " JOIN personas.usuario u ON u.persona_id = f.persona_id AND u.activo IS NOT FALSE"
                    + " WHERE u.id = ?"
                    + "   AND (nc.role_id IS NULL OR EXISTS ("
                    + "        SELECT 1 FROM personas.usuario_role ur"
                    + "        WHERE ur.user_id = u.id AND ur.role_id = nc.role_id))";

    static final String SQL_USUARIOS_POR_TIPO =
            "SELECT DISTINCT u.id"
                    + " FROM configuraciones.notificacion_cargo nc"
                    + " JOIN personas.funcionario f ON f.cargo_id = nc.cargo_id AND f.activo IS NOT FALSE"
                    + " JOIN personas.usuario u ON u.persona_id = f.persona_id AND u.activo IS NOT FALSE"
                    + " WHERE nc.tipo_notificacion = ?"
                    + "   AND (nc.role_id IS NULL OR EXISTS ("
                    + "        SELECT 1 FROM personas.usuario_role ur"
                    + "        WHERE ur.user_id = u.id AND ur.role_id = nc.role_id))";

    private final NotificacionCargoRepository repository;
    private final CargoRepository cargoRepository;
    private final RoleRepository roleRepository;
    private final UsuarioRepository usuarioRepository;
    private final JdbcTemplate jdbcTemplate;

    public NotificacionCargoService(NotificacionCargoRepository repository, CargoRepository cargoRepository,
                                    RoleRepository roleRepository, UsuarioRepository usuarioRepository,
                                    JdbcTemplate jdbcTemplate) {
        this.repository = repository;
        this.cargoRepository = cargoRepository;
        this.roleRepository = roleRepository;
        this.usuarioRepository = usuarioRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** El tipo esta en el catalogo: sus destinatarios salen de los cargos y nunca de los roles. */
    public static boolean salePorCargo(String tipo) {
        return tipo != null && TIPOS_ASIGNABLES.containsKey(tipo);
    }

    public boolean tieneConfiguracion(String tipo) {
        return tipo != null && repository.existsByTipoNotificacion(tipo);
    }

    public List<Long> usuariosPorTipo(String tipo) {
        return jdbcTemplate.queryForList(SQL_USUARIOS_POR_TIPO, Long.class, tipo);
    }

    /**
     * Tipos que el usuario recibe por su cargo (misma regla que
     * {@link #usuariosPorTipo}); es lo que puede ver y apagar en sus preferencias.
     */
    public List<String> tiposPorUsuario(Long usuarioId) {
        return jdbcTemplate.queryForList(SQL_TIPOS_POR_USUARIO, String.class, usuarioId);
    }

    public List<NotificacionCargo> listarPorCargo(Long cargoId) {
        return repository.findByCargoIdOrderByTipoNotificacionAsc(cargoId);
    }

    @Transactional
    public NotificacionCargo agregar(Long cargoId, String tipo, Long roleId, Long usuarioCreadorId) {
        if (tipo == null || !TIPOS_ASIGNABLES.containsKey(tipo)) {
            throw new GraphQLException("La notificación " + tipo + " no se puede asignar a un cargo");
        }
        Cargo cargo = cargoRepository.findById(cargoId)
                .orElseThrow(() -> new GraphQLException("No existe el cargo " + cargoId));
        Role role = null;
        if (roleId != null) {
            role = roleRepository.findById(roleId)
                    .orElseThrow(() -> new GraphQLException("No existe el rol " + roleId));
        }
        if (repository.existeLinea(cargoId, tipo, roleId)) {
            throw new GraphQLException("La notificación " + TIPOS_ASIGNABLES.get(tipo)
                    + " ya está asignada a este cargo" + (role != null ? " con el rol " + role.getNombre() : " sin rol"));
        }
        NotificacionCargo n = new NotificacionCargo();
        n.setCargo(cargo);
        n.setTipoNotificacion(tipo);
        n.setRole(role);
        if (usuarioCreadorId != null) {
            n.setUsuario(usuarioRepository.findById(usuarioCreadorId).orElse(null));
        }
        return repository.save(n);
    }

    @Transactional
    public boolean quitar(Long id) {
        if (id == null || !repository.existsById(id)) {
            return false;
        }
        repository.deleteById(id);
        return true;
    }
}
