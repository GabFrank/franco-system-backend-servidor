package com.franco.dev.graphql.personas.resolver;

import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@code embeddingFacial} con {@code personas.embedding-facial.restringido}. */
class PersonaResolverGaleriaFacialTest {

    private static final String GALERIA = "{\"master\":[0.1]}";
    private final UsuarioService usuarios = mock(UsuarioService.class);
    private final RoleService roles = mock(RoleService.class);
    private final PersonaResolver resolver = new PersonaResolver();
    private final Persona ajena = persona(20L);

    @BeforeEach
    void armar() {
        RrhhSecurityService seg = new RrhhSecurityService();
        ReflectionTestUtils.setField(seg, "usuarioService", usuarios);
        ReflectionTestUtils.setField(seg, "roleService", roles);
        ReflectionTestUtils.setField(resolver, "rrhhSecurityService", seg);
        ReflectionTestUtils.setField(resolver, "embeddingRestringido", true);
        sesion("PEPE", 1L, 10L);
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void laPropiaSiempre() {
        assertEquals(GALERIA, resolver.embeddingFacial(persona(10L)));
    }

    @Test
    void ajenaSinRolEsNull() {
        when(roles.findByUsuarioId(1L)).thenReturn(Collections.singletonList(rol("CAJERO")));
        assertNull(resolver.embeddingFacial(ajena));
    }

    @Test
    void ajenaConRrhhGestionarOAdmin() {
        when(roles.findByUsuarioId(1L)).thenReturn(Arrays.asList(rol("CAJERO"), rol(" rrhh gestionar ")));
        assertEquals(GALERIA, resolver.embeddingFacial(ajena));
        when(roles.findByUsuarioId(1L)).thenReturn(Collections.singletonList(rol("ADMIN")));
        assertEquals(GALERIA, resolver.embeddingFacial(ajena));
    }

    @Test
    void nicknameAdmin() {
        sesion("ADMIN", 2L, 30L);
        when(roles.findByUsuarioId(2L)).thenReturn(Collections.emptyList());
        assertEquals(GALERIA, resolver.embeddingFacial(ajena));
    }

    @Test
    void sinSesionOUsuarioInexistenteEsNull() {
        SecurityContextHolder.clearContext();
        assertNull(resolver.embeddingFacial(ajena));
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("NADIE", null));
        when(usuarios.findByNickname("NADIE")).thenReturn(Optional.empty());
        assertNull(resolver.embeddingFacial(ajena));
    }

    @Test
    void inactivoEsNull() {
        Usuario u = usuarios.findByNickname("PEPE").get();
        u.setActivo(false);
        assertNull(resolver.embeddingFacial(persona(10L)));
    }

    @Test
    void apagadoComoAntes() {
        ReflectionTestUtils.setField(resolver, "embeddingRestringido", false);
        SecurityContextHolder.clearContext();
        assertEquals(GALERIA, resolver.embeddingFacial(ajena));
    }

    private void sesion(String nick, Long usuarioId, Long personaId) {
        Usuario u = new Usuario();
        u.setId(usuarioId);
        u.setNickname(nick);
        u.setPersona(persona(personaId));
        when(usuarios.findByNickname(nick)).thenReturn(Optional.of(u));
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(nick, null));
    }

    private static Persona persona(Long id) {
        Persona p = new Persona();
        p.setId(id);
        p.setEmbedding(GALERIA);
        return p;
    }

    private static Role rol(String nombre) {
        Role r = new Role();
        r.setNombre(nombre);
        return r;
    }
}
