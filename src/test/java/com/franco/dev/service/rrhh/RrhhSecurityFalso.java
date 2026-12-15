package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Usuario;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Sesión fija para tests de resolvers: usa los require* reales con los roles que se le pasan. */
public class RrhhSecurityFalso extends RrhhSecurityService {

    private final Set<String> roles;
    private Usuario usuario;

    public RrhhSecurityFalso(String... roles) {
        this.roles = new HashSet<>(Arrays.asList(roles));
    }

    /** La sesion pasa a ser la de este usuario (por defecto no hay usuario). */
    public RrhhSecurityFalso comoUsuario(Long id) {
        usuario = new Usuario();
        usuario.setId(id);
        return this;
    }

    @Override
    public Usuario currentUsuario() { return usuario != null ? usuario : super.currentUsuario(); }

    @Override
    public Set<String> currentRoles() { return roles; }

    @Override
    public boolean hasAnyRole(String... pedidos) {
        if (roles.contains(ADMIN)) return true;
        for (String r : pedidos) if (roles.contains(r)) return true;
        return false;
    }
}
