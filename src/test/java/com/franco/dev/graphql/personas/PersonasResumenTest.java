package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.personas.input.PersonaInput;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Consultas acotadas: forma de los resúmenes, fotos por titular o RRHH, alta de usuario y documento parcial. */
class PersonasResumenTest {

    private static Persona persona(String documento) {
        Persona p = new Persona();
        p.setId(7L);
        p.setNombre("FULANO");
        p.setApodo("FULA");
        p.setDocumento(documento);
        p.setEmail("fulano@ejemplo.com");
        p.setTelefono("0981000000");
        p.setDireccion("CALLE 1");
        p.setImagenes("7_perfil.png");
        return p;
    }

    @Test
    void documentoParcialSoloMuestraElFinal() {
        assertEquals("•••456", PersonaResumen.documentoParcial("1.234.456"));
        assertEquals("•••456", PersonaResumen.documentoParcial(" 3456 "));
        assertEquals("•••", PersonaResumen.documentoParcial("12"));
        assertEquals("•••", PersonaResumen.documentoParcial("123"));
        assertNull(PersonaResumen.documentoParcial(null));
        assertNull(PersonaResumen.documentoParcial("  "));
    }

    @Test
    void elResumenTraeSoloLoDeElegir() {
        Usuario u = new Usuario();
        u.setId(3L);
        u.setNickname("FULA");
        u.setActivo(true);
        u.setPersona(persona("4567890"));
        UsuarioResumen r = UsuarioResumen.de(u);
        assertEquals(3L, r.getId());
        assertEquals("FULA", r.getNickname());
        assertEquals(7L, r.getPersona().getId());
        assertEquals("FULANO", r.getPersona().getNombre());
        assertEquals("•••890", r.getPersona().getDocumentoParcial());
        // El tipo no tiene dónde llevar contacto, imágenes, roles ni sesión.
        List<String> campos = Arrays.asList("id", "nickname", "activo", "persona");
        for (java.lang.reflect.Field f : UsuarioResumen.class.getDeclaredFields()) assertTrue(campos.contains(f.getName()), f.getName());
        List<String> deLaPersona = Arrays.asList("id", "nombre", "apodo", "documentoParcial");
        for (java.lang.reflect.Field f : PersonaResumen.class.getDeclaredFields()) assertTrue(deLaPersona.contains(f.getName()), f.getName());
        assertNull(UsuarioResumen.de(null));
        assertNull(UsuarioResumen.de(new Usuario()).getPersona());
    }

    private UsuarioGraphQL usuarios(UsuarioService service, Long sesion, String... roles) {
        UsuarioGraphQL g = new UsuarioGraphQL();
        ReflectionTestUtils.setField(g, "service", service);
        ReflectionTestUtils.setField(g, "seg", new TesoreriaSecurityFalso(sesion, roles));
        return g;
    }

    @Test
    void fotosDelTitularORrhh() {
        UsuarioService service = mock(UsuarioService.class);
        when(service.getUserImages(anyLong(), anyString())).thenReturn(Collections.singletonList("b64"));
        assertEquals(1, usuarios(service, 5L).getUsuarioImages(5L, "perfil").size());
        assertEquals(1, usuarios(service, 5L, "RRHH VER").getUsuarioImages(9L, "perfil").size());
        assertEquals(1, usuarios(service, 5L, "RRHH GESTIONAR").getUsuarioImages(9L, "auth").size());
        assertEquals(1, usuarios(service, 5L, "ADMIN").getUsuarioImages(9L, "perfil").size());
    }

    @Test
    void fotosDeOtroSinRolVuelvenVacias() {
        UsuarioService service = mock(UsuarioService.class);
        when(service.getUserImages(anyLong(), anyString())).thenReturn(Collections.singletonList("b64"));
        assertTrue(usuarios(service, 5L, "VENTA TOUCH").getUsuarioImages(9L, "perfil").isEmpty());
        assertTrue(usuarios(service, null).getUsuarioImages(9L, "auth").isEmpty());
        verify(service, never()).getUserImages(9L, "perfil");
    }

    @Test
    void tipoDeImagenDesconocidoSeRechaza() {
        UsuarioService service = mock(UsuarioService.class);
        assertThrows(GraphQLException.class, () -> usuarios(service, 5L).getUsuarioImages(5L, "../x"));
        assertThrows(GraphQLException.class, () -> usuarios(service, 5L, "ADMIN").getUsuarioImages(5L, ""));
        verifyNoInteractions(service);
    }

    @Test
    void verificarUsuarioPideRolDePersonas() {
        UsuarioService service = mock(UsuarioService.class);
        when(service.existsByNickname("X")).thenReturn(true);
        assertThrows(GraphQLException.class, () -> usuarios(service, 5L, "VENTA TOUCH").verificarUsuario("X"));
        assertTrue(usuarios(service, 5L, "CREAR FUNCIONARIOS").verificarUsuario("X"));
        assertTrue(usuarios(service, 5L, "VER USUARIOS").verificarUsuario("X"));
    }

    @Test
    void savePersonaRechazaElDocumentoParcial() {
        PersonaGraphQL g = new PersonaGraphQL();
        ReflectionTestUtils.setField(g, "seg", new TesoreriaSecurityFalso(5L, "EDITAR PERSONAS"));
        ReflectionTestUtils.setField(g, "service", mock(PersonaService.class));
        PersonaInput input = new PersonaInput();
        input.setNombre("FULANO");
        input.setDocumento("•••456");
        GraphQLException e = assertThrows(GraphQLException.class, () -> g.savePersona(input));
        assertTrue(e.getMessage().contains("completo"));
        assertTrue(PersonaService.esDocumentoParcial("•••456"));
        assertFalse(PersonaService.esDocumentoParcial("1234567"));
        assertFalse(PersonaService.esDocumentoParcial(null));
    }

    @Test
    void ningunaEscrituraGuardaUnDocumentoParcial() {
        PersonaService service = new PersonaService(mock(com.franco.dev.repository.personas.PersonaRepository.class));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.save(persona("•••456")));
        assertTrue(e.getMessage().contains("completo"));
    }
}
