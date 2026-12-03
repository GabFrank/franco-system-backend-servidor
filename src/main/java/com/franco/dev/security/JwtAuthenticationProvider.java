package com.franco.dev.security;

import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.security.model.JwtAuthenticationToken;
import com.franco.dev.security.model.JwtUserDetails;
import com.franco.dev.service.personas.UsuarioService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.AbstractUserDetailsAuthenticationProvider;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component
public class JwtAuthenticationProvider extends AbstractUserDetailsAuthenticationProvider {

    private static final String CUENTA_ADMIN = "ADMIN";

    @Autowired
    private JwtValidator validator;

    @Autowired
    private final UsuarioService usuarioService;

    public JwtAuthenticationProvider(UsuarioService usuarioService) {
        this.usuarioService = usuarioService;
    }

    @Override
    protected void additionalAuthenticationChecks(UserDetails userDetails,
            UsernamePasswordAuthenticationToken usernamePasswordAuthenticationToken) throws AuthenticationException {

    }

    @Override
    protected UserDetails retrieveUser(String username,
            UsernamePasswordAuthenticationToken usernamePasswordAuthenticationToken) throws AuthenticationException {

        JwtAuthenticationToken jwtAuthenticationToken = (JwtAuthenticationToken) usernamePasswordAuthenticationToken;
        String token = jwtAuthenticationToken.getToken();

        JwtUser jwtUser = validator.validate(token);

        // AuthenticationException: el filtro responde 401. El username llega como NONE_PROVIDED, no se compara.
        if (jwtUser == null) {
            throw new BadCredentialsException("Token de sesion invalido");
        }
        exigirActivo(jwtUser.getNickname());
        // Sin autoridades: los roles se leen de la base en cada request (los *SecurityService),
        // no del token. Antes esto armaba la autoridad literal "null" (issue #177).
        List<GrantedAuthority> grantedAuthorities = Collections.emptyList();
        return new JwtUserDetails(jwtUser.getNickname(), jwtUser.getPassword(),
                token,
                grantedAuthorities);
    }

    /**
     * Los tokens no vencen: sin esto, dar de baja a un usuario no lo sacaba, solo le impedia volver a loguearse
     * (issue #177, H8). Se mira la base en cada request, sin cache (decision de Diego 2026-12-03), con la misma
     * regla que el login: solo {@code activo = false} es baja. La cuenta ADMIN queda exenta para que una baja
     * por error no deje al sistema sin administrador.
     */
    private void exigirActivo(String nickname) {
        if (CUENTA_ADMIN.equalsIgnoreCase(nickname)) return;
        Usuario usuario = usuarioService.findByNickname(nickname).orElse(null);
        if (usuario == null) {
            throw new BadCredentialsException("El usuario de la sesion no existe");
        }
        if (Boolean.FALSE.equals(usuario.getActivo())) {
            throw new DisabledException("Usuario inactivo, contacte al administrador");
        }
    }

    @Override
    public boolean supports(Class<?> aClass) {
        return (JwtAuthenticationToken.class.isAssignableFrom(aClass));
    }
}
