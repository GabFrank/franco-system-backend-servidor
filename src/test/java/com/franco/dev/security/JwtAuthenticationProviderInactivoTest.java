package com.franco.dev.security;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.security.model.JwtAuthenticationToken;
import com.franco.dev.service.personas.UsuarioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Issue #177 (H8): los tokens no vencen, asi que dar de baja a un usuario no lo sacaba; solo el login miraba
 * {@code activo}. Ahora cada request lo mira en la base (sin cache, decision de Diego 2026-12-03). La cuenta
 * ADMIN queda exenta para que una baja por error no deje al sistema sin administrador.
 */
class JwtAuthenticationProviderInactivoTest {

    private final UsuarioService usuarios = mock(UsuarioService.class);
    private final JwtValidator validator = mock(JwtValidator.class);
    private JwtAuthenticationProvider provider;

    @BeforeEach
    void armar() {
        provider = new JwtAuthenticationProvider(usuarios);
        ReflectionTestUtils.setField(provider, "validator", validator);
    }

    private void tokenDe(String token, String nickname) {
        JwtUser u = new JwtUser();
        u.setNickname(nickname);
        when(validator.validate(token)).thenReturn(u);
    }

    private static Usuario usuario(String nickname, Boolean activo) {
        Usuario u = new Usuario();
        u.setNickname(nickname);
        u.setActivo(activo);
        return u;
    }

    private UserDetails autenticar(String token) {
        return provider.retrieveUser("NONE_PROVIDED", new JwtAuthenticationToken(token));
    }

    @Test
    void activo_pasa() {
        tokenDe("T", "PEPE");
        when(usuarios.findByNickname("PEPE")).thenReturn(Optional.of(usuario("PEPE", true)));
        assertEquals("PEPE", autenticar("T").getUsername());
    }

    @Test
    void activoNull_pasa() {
        // La columna tiene default true; un null viejo no se trata como baja (igual que el login).
        tokenDe("T", "PEPE");
        when(usuarios.findByNickname("PEPE")).thenReturn(Optional.of(usuario("PEPE", null)));
        assertEquals("PEPE", autenticar("T").getUsername());
    }

    @Test
    void inactivo_401() {
        tokenDe("T", "PEPE");
        when(usuarios.findByNickname("PEPE")).thenReturn(Optional.of(usuario("PEPE", false)));
        assertThrows(DisabledException.class, () -> autenticar("T"));
    }

    @Test
    void nicknameInexistente_401() {
        tokenDe("T", "BORRADO");
        when(usuarios.findByNickname("BORRADO")).thenReturn(Optional.empty());
        assertThrows(BadCredentialsException.class, () -> autenticar("T"));
    }

    @Test
    void adminPelado_pasaSinConsultar() {
        tokenDe("T", "admin");
        assertEquals("admin", autenticar("T").getUsername());
        verify(usuarios, never()).findByNickname(anyString());
    }

    @Test
    void tokenDelFilial_conSubject_pasa() {
        // JwtValidator ya resolvio el nickname desde el subject (token del filial): se busca igual en la base.
        tokenDe("DEL_FILIAL", "CAJERO1");
        when(usuarios.findByNickname("CAJERO1")).thenReturn(Optional.of(usuario("CAJERO1", true)));
        assertEquals("CAJERO1", autenticar("DEL_FILIAL").getUsername());
    }

    @Test
    void tokenInvalido_401SinConsultar() {
        assertThrows(BadCredentialsException.class, () -> autenticar("MALO"));
        verify(usuarios, never()).findByNickname(anyString());
    }

    @Test
    void sinCache_unaBajaHaceEfectoEnElRequestSiguiente() {
        tokenDe("T", "PEPE");
        when(usuarios.findByNickname("PEPE"))
                .thenReturn(Optional.of(usuario("PEPE", true)))
                .thenReturn(Optional.of(usuario("PEPE", false)));
        autenticar("T");
        assertThrows(DisabledException.class, () -> autenticar("T"));
    }
}
