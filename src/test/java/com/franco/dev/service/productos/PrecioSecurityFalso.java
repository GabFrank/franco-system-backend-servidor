package com.franco.dev.service.productos;

import com.franco.dev.domain.personas.Usuario;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Sesión fija para tests de resolvers: usa los require* reales con los roles que se le pasan. */
public class PrecioSecurityFalso extends PrecioSecurityService {

    private final Set<String> roles;
    private Usuario usuario;

    public PrecioSecurityFalso(String... roles) {
        this.roles = new HashSet<>(Arrays.asList(roles));
    }

    /** Usuario de la sesión para los resolvers que lo leen; sin llamar queda sin sesión. */
    public PrecioSecurityFalso conUsuario(Usuario usuario) {
        this.usuario = usuario;
        return this;
    }

    @Override
    public Usuario currentUsuario() {
        return usuario;
    }

    @Override
    public boolean hasAnyRole(String... pedidos) {
        if (roles.contains(ADMIN)) return true;
        for (String r : pedidos) if (roles.contains(r)) return true;
        return false;
    }
}
