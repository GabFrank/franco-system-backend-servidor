package com.franco.dev.service.productos;

import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.utils.CacheDeRequest;
import graphql.GraphQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Seguridad a mano de las escrituras de precios especiales, como en todo este repo: no hay
 * {@code @PreAuthorize} aplicado ni anotacion de rol (issue #177). Roles con espacio,
 * los mismos que usa el desktop (ROLES.CREAR_PRECIOS / ROLES.EDITAR_PRECIOS).
 */
@Service
public class PrecioSecurityService {

    public static final String ADMIN = "ADMIN";
    public static final String CREAR = "CREAR PRECIOS";
    public static final String EDITAR = "EDITAR PRECIOS";
    public static final String EDITAR_PRODUCTOS = "EDITAR PRODUCTOS";
    public static final String VER_PRECIO_COSTO = "VER PRECIO COSTO";
    public static final String VER_STOCK_COMPRAS = "VER STOCK COMPRAS";
    /** Quién ve costos de productos (#730). ADMIN entra siempre. */
    public static final String[] ROLES_COSTO = {EDITAR_PRODUCTOS, VER_PRECIO_COSTO};
    public static final String RECIBIR_PEDIDOS = "RECIBIR PEDIDOS";
    /** Costos en las pantallas de compras (#731): los de costo más quien recibe pedidos. ADMIN entra siempre. */
    public static final String[] ROLES_COSTO_COMPRAS = {EDITAR_PRODUCTOS, VER_PRECIO_COSTO, RECIBIR_PEDIDOS};

    @Autowired private UsuarioService usuarioService;
    @Autowired private RoleService roleService;

    private String currentNickname() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : null;
    }

    public Usuario currentUsuario() {
        String nick = currentNickname();
        if (nick == null) return null;
        return usuarioService.findByNickname(nick).orElse(null);
    }

    /** El usuario de la sesión, nunca el que arma el cliente; sin sesión, error. */
    public Usuario requireUsuarioDeSesion() {
        Usuario u = currentUsuario();
        if (u == null) {
            throw new GraphQLException("No autorizado: volvé a iniciar sesión.");
        }
        return u;
    }

    /**
     * Roles de la sesión, leídos una vez por request: {@code Producto.costo} y
     * {@code Producto.existenciaTotal} preguntan por cada producto de una lista.
     */
    private Set<String> currentRoles() {
        String nick = currentNickname();
        if (nick == null) return Collections.emptySet();
        return CacheDeRequest.obtener(PrecioSecurityService.class.getName() + ".roles:" + nick, () -> {
            Usuario u = currentUsuario();
            if (u == null) return Collections.<String>emptySet();
            Set<String> names = new HashSet<>();
            for (Role r : roleService.findByUsuarioId(u.getId())) {
                if (r.getNombre() != null) names.add(r.getNombre().trim().toUpperCase());
            }
            return names;
        });
    }

    /** Costos de productos (#730): EDITAR PRODUCTOS, VER PRECIO COSTO o ADMIN. */
    public boolean puedeVerCostos() {
        return hasAnyRole(ROLES_COSTO);
    }

    /** Costos en las pantallas de compras (#731): ROLES_COSTO, RECIBIR PEDIDOS o ADMIN. */
    public boolean puedeVerCostosCompras() {
        return hasAnyRole(ROLES_COSTO_COMPRAS);
    }

    /** Stock de la sucursal COMPRAS (#729): VER STOCK COMPRAS o ADMIN. */
    public boolean puedeVerStockCompras() {
        return hasAnyRole(VER_STOCK_COMPRAS);
    }

    public boolean hasAnyRole(String... roles) {
        String nick = currentNickname();
        if (nick != null && ADMIN.equalsIgnoreCase(nick)) return true;
        Set<String> mine = currentRoles();
        if (mine.contains(ADMIN)) return true;
        for (String r : roles) {
            if (r != null && mine.contains(r.trim().toUpperCase())) return true;
        }
        return false;
    }

    /** Sin roles = solo ADMIN. */
    public void requireAnyRole(String... roles) {
        if (!hasAnyRole(roles)) {
            throw new GraphQLException(roles.length == 0
                    ? "No autorizado: esta acción es solo para un administrador."
                    : "No autorizado: se requiere el rol " + String.join(" o ", roles) + " para esta acción.");
        }
    }

    /** Crear, editar o cortar un precio especial. */
    public void requireGestionar() {
        if (!hasAnyRole(CREAR, EDITAR)) {
            throw new GraphQLException("No autorizado: se requiere el rol " + CREAR + " o " + EDITAR + " para esta acción.");
        }
    }
}
