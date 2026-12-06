package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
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
 * Permisos de los grupos de convenio (#735), leidos de la base como en todo el repo (issue #177). Las reglas
 * del grupo pesan lo mismo que las del cliente: el tope pide TESORERIA GESTIONAR y el limite, superusuario.
 */
@Service
public class ConvenioSecurityService {

    public static final String ADMIN = "ADMIN";
    public static final String GRUPOS = "GRUPOS CONVENIO";
    public static final String COBRAR = "COBRAR CONVENIO";
    public static final String TESORERIA_GESTIONAR = "TESORERIA GESTIONAR";
    public static final String RRHH_GESTIONAR = "RRHH GESTIONAR";
    public static final String RRHH_CONFIG = "RRHH CONFIG";
    /** Los roles con los que el desktop abre Clientes y Personas (mismos que ClienteGraphQL). */
    public static final String[] ROLES_CLIENTES = {"VER USUARIOS", "VER PERSONAS"};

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

    private Set<String> currentRoles() {
        String nick = currentNickname();
        if (nick == null) return Collections.emptySet();
        return CacheDeRequest.obtener(ConvenioSecurityService.class.getName() + ".roles:" + nick, () -> {
            Usuario u = currentUsuario();
            if (u == null) return Collections.<String>emptySet();
            Set<String> names = new HashSet<>();
            for (Role r : roleService.findByUsuarioId(u.getId())) {
                if (r.getNombre() != null) names.add(r.getNombre().trim().toUpperCase());
            }
            return names;
        });
    }

    /** Sin roles = solo ADMIN. */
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

    public void requireAnyRole(String... roles) {
        if (!hasAnyRole(roles)) {
            throw new GraphQLException(roles.length == 0
                    ? "No autorizado: esta acción es solo para un administrador."
                    : "No autorizado: se requiere el rol " + String.join(" o ", roles) + " para esta acción.");
        }
    }

    public void requireSuperusuario() {
        requireAnyRole();
    }
}
