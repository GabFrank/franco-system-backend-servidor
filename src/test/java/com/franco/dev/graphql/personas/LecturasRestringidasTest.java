package com.franco.dev.graphql.personas;

import com.franco.dev.domain.configuracion.InicioSesion;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.personas.resolver.UsuarioResolver;
import com.franco.dev.service.configuracion.InicioSesionService;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.LimiteIntentosVerificacionFacial;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.PersonasResumenService;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Control de rol en las lecturas de personas y usuarios, detrás de `personas.lecturas.restringidas`. */
class LecturasRestringidasTest {

    private static final Long YO = 50L;
    private static final Long MI_PERSONA = 500L;
    private static final Long OTRO = 60L;
    private static final Long OTRA_PERSONA = 600L;
    private static final List<Double> CARA = Collections.singletonList(0.1);

    private UsuarioService usuarios;
    private PersonaService personas;
    private Usuario otro;

    @BeforeEach
    void setUp() {
        usuarios = mock(UsuarioService.class);
        personas = mock(PersonaService.class);
        otro = new Usuario();
        otro.setId(OTRO);
        when(usuarios.findById(anyLong())).thenReturn(Optional.of(otro));
        when(usuarios.findByPersonaId(anyLong())).thenReturn(otro);
        when(usuarios.findbyIdOrPersona(anyString())).thenReturn(Collections.singletonList(otro));
        when(usuarios.findAllActivos()).thenReturn(Collections.singletonList(otro));
        when(usuarios.findUsuarioByEmbedding(any(), any())).thenReturn(new UsuarioSimilitudResult(otro, 0.9));
        when(personas.findById(anyLong())).thenReturn(Optional.of(new Persona()));
        when(personas.findByAllWithPage(any(), anyInt(), anyInt())).thenReturn(new PageImpl<>(Collections.emptyList()));
    }

    private static TesoreriaSecurityFalso sesion(String... roles) {
        TesoreriaSecurityFalso seg = new TesoreriaSecurityFalso(YO, roles);
        Persona mia = new Persona();
        mia.setId(MI_PERSONA);
        seg.currentUsuario().setPersona(mia);
        return seg;
    }

    private UsuarioGraphQL usuarioGraphQL(boolean restringidas, TesoreriaSecurityFalso seg) {
        UsuarioGraphQL g = new UsuarioGraphQL();
        ReflectionTestUtils.setField(g, "service", usuarios);
        ReflectionTestUtils.setField(g, "seg", seg);
        ReflectionTestUtils.setField(g, "limiteVerificacion", mock(LimiteIntentosVerificacionFacial.class));
        ReflectionTestUtils.setField(g, "lecturasRestringidas", restringidas);
        return g;
    }

    private PersonaGraphQL personaGraphQL(boolean restringidas, TesoreriaSecurityFalso seg) {
        PersonaGraphQL g = new PersonaGraphQL();
        ReflectionTestUtils.setField(g, "service", personas);
        ReflectionTestUtils.setField(g, "seg", seg);
        ReflectionTestUtils.setField(g, "lecturasRestringidas", restringidas);
        return g;
    }

    @Test
    void apagadoNadaCambia() {
        UsuarioGraphQL u = usuarioGraphQL(false, sesion());
        PersonaGraphQL p = personaGraphQL(false, sesion());
        assertTrue(u.usuario(OTRO).isPresent());
        assertNotNull(u.usuarioPorPersonaId(OTRA_PERSONA));
        assertEquals(1, u.usuarioSearch("FU").size());
        assertEquals(1, u.usuariosActivos().size());
        assertNotNull(u.usuarioPorEmbedding(CARA, Collections.emptyList()));
        assertTrue(p.persona(OTRA_PERSONA).isPresent());
        assertNotNull(p.personaSearchPage("FU", 0, 15));
    }

    @Test
    void prendidoSinRolSoloLoPropio() {
        UsuarioGraphQL u = usuarioGraphQL(true, sesion());
        PersonaGraphQL p = personaGraphQL(true, sesion());
        assertTrue(u.usuario(YO).isPresent());
        assertNotNull(u.usuarioPorPersonaId(MI_PERSONA));
        assertTrue(p.persona(MI_PERSONA).isPresent());

        assertThrows(GraphQLException.class, () -> u.usuario(OTRO));
        assertThrows(GraphQLException.class, () -> u.usuarioPorPersonaId(OTRA_PERSONA));
        assertThrows(GraphQLException.class, () -> u.usuarioSearch("FU"));
        assertThrows(GraphQLException.class, u::usuariosActivos);
        assertThrows(GraphQLException.class, () -> u.usuarioPorEmbedding(CARA, Collections.emptyList()));
        assertThrows(GraphQLException.class, () -> p.persona(OTRA_PERSONA));
        assertThrows(GraphQLException.class, () -> p.personaSearchPage("FU", 0, 15));
        verify(usuarios, never()).findbyIdOrPersona(anyString());
        verify(personas, never()).findByAllWithPage(any(), anyInt(), anyInt());
    }

    @Test
    void prendidoConRolDeLecturaOAdminLeeTodo() {
        for (String rol : new String[]{"RRHH VER", "VER PERSONAS", "ADMIN"}) {
            UsuarioGraphQL u = usuarioGraphQL(true, sesion(rol));
            PersonaGraphQL p = personaGraphQL(true, sesion(rol));
            assertTrue(u.usuario(OTRO).isPresent(), rol);
            assertEquals(1, u.usuarioSearch("FU").size(), rol);
            assertEquals(1, u.usuariosActivos().size(), rol);
            assertNotNull(u.usuarioPorEmbedding(CARA, Collections.emptyList()), rol);
            assertTrue(p.persona(OTRA_PERSONA).isPresent(), rol);
            assertNotNull(p.personaSearchPage("FU", 0, 15), rol);
        }
    }

    @Test
    void laBusquedaPorCamaraAcotadaSigueAbierta() {
        TesoreriaSecurityFalso seg = sesion();
        UsuarioGraphQL u = usuarioGraphQL(true, seg);
        PersonasResumenGraphQL resumen = new PersonasResumenGraphQL(usuarios, personas,
                mock(PersonasResumenService.class), u, seg);
        assertEquals(OTRO, resumen.usuarioPorEmbeddingResumen(CARA, Collections.emptyList()).getUsuario().getId());
    }

    @Test
    void rolesYSesionDeOtroUsuarioSoloConRol() {
        RoleService roles = mock(RoleService.class);
        Role r = new Role();
        r.setNombre("CAJA");
        when(roles.findByUsuarioId(anyLong())).thenReturn(Collections.singletonList(r));
        InicioSesionService sesiones = mock(InicioSesionService.class);
        when(sesiones.findByUsuarioIdAndHoraFinIsNul(anyLong(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(Collections.singletonList(new InicioSesion())));
        Usuario yo = new Usuario();
        yo.setId(YO);

        UsuarioResolver sinRol = resolver(true, sesion(), roles, sesiones);
        assertNull(sinRol.roles(otro));
        assertNull(sinRol.inicioSesion(otro));
        assertEquals(Collections.singletonList("CAJA"), sinRol.roles(yo));
        assertNotNull(sinRol.inicioSesion(yo));

        UsuarioResolver conRol = resolver(true, sesion("RRHH GESTIONAR"), roles, sesiones);
        assertNotNull(conRol.roles(otro));
        assertNotNull(conRol.inicioSesion(otro));

        UsuarioResolver apagado = resolver(false, sesion(), roles, sesiones);
        assertNotNull(apagado.roles(otro));
        assertNotNull(apagado.inicioSesion(otro));
    }

    private static UsuarioResolver resolver(boolean restringidas, TesoreriaSecurityFalso seg, RoleService roles,
                                            InicioSesionService sesiones) {
        UsuarioResolver r = new UsuarioResolver();
        ReflectionTestUtils.setField(r, "roleService", roles);
        ReflectionTestUtils.setField(r, "inicioSesionService", sesiones);
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "lecturasRestringidas", restringidas);
        return r;
    }
}
