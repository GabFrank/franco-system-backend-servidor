package com.franco.dev.graphql.personas;

import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Las consultas de personas y usuarios piden el rol de las pantallas que las usan; ADMIN pasa siempre. */
class ConsultasPersonasUsuariosRolTest {

    private UsuarioGraphQL usuarios;
    private PersonaGraphQL personas;

    @BeforeEach
    void setUp() {
        UsuarioService usuarioService = mock(UsuarioService.class);
        when(usuarioService.findbyIdOrPersonaPaginated(any(), any(), any())).thenReturn(Page.empty());
        when(usuarioService.findbyIdOrPersonaPaginated(any(), any(), any(), any())).thenReturn(Page.empty());
        when(usuarioService.findbyIdOrPersonaPaginated(any(), any(), any(), any(), any())).thenReturn(Page.empty());
        usuarios = new UsuarioGraphQL();
        ReflectionTestUtils.setField(usuarios, "service", usuarioService);
        personas = new PersonaGraphQL();
        ReflectionTestUtils.setField(personas, "service", mock(PersonaService.class));
    }

    private void sesion(String... roles) {
        TesoreriaSecurityFalso seg = new TesoreriaSecurityFalso(7L, roles);
        ReflectionTestUtils.setField(usuarios, "seg", seg);
        ReflectionTestUtils.setField(personas, "seg", seg);
    }

    /** Cada consulta con los roles de las pantallas que la usan (los del plan). */
    private Map<String, Runnable> consultas() {
        Map<String, Runnable> m = new LinkedHashMap<>();
        m.put("usuarios", () -> usuarios.usuarios(0, 10));
        m.put("countUsuario", () -> usuarios.countUsuario());
        m.put("isUserFaceAuth", () -> usuarios.isUserFaceAuth(1L));
        m.put("usuarioSearchPaginated", () -> usuarios.usuarioSearchPaginated("A", 0, 10));
        m.put("usuarioSearchPaginatedPorRoles", () -> usuarios.usuarioSearchPaginatedPorRoles("A", 0, 10, null));
        m.put("usuarioSearchPaginatedConFiltros", () -> usuarios.usuarioSearchPaginatedConFiltros("A", 0, 10, null, true));
        m.put("personas", () -> personas.personas(0, 10));
        m.put("countPersona", () -> personas.countPersona());
        m.put("personaSearch", () -> personas.personaSearch("A"));
        return m;
    }

    private void pasa(String rol, String... nombres) {
        sesion(rol);
        Map<String, Runnable> c = consultas();
        for (String n : nombres) assertDoesNotThrow(c.get(n)::run, n + " con " + rol);
    }

    private void rechaza(String rol, String... nombres) {
        sesion(rol);
        Map<String, Runnable> c = consultas();
        for (String n : nombres) {
            GraphQLException e = assertThrows(GraphQLException.class, c.get(n)::run, n + " con " + rol);
            assertTrue(e.getMessage().startsWith("No autorizado"), e.getMessage());
        }
    }

    @Test
    void sinRolNingunaPasa() {
        sesion();
        consultas().forEach((n, r) -> assertThrows(GraphQLException.class, r::run, n));
        // El cajero del PDV o el usuario de marcación: roles que no habilitan ninguna.
        rechaza("VENTA TOUCH", consultas().keySet().toArray(new String[0]));
    }

    @Test
    void adminPasaTodas() {
        pasa("ADMIN", consultas().keySet().toArray(new String[0]));
    }

    @Test
    void laPantallaDeUsuariosVeUsuariosPeroNoElListadoDePersonas() {
        pasa("VER USUARIOS", "usuarios", "countUsuario", "isUserFaceAuth", "usuarioSearchPaginated",
                "usuarioSearchPaginatedPorRoles", "usuarioSearchPaginatedConFiltros", "personaSearch");
        rechaza("VER USUARIOS", "personas", "countPersona");
    }

    @Test
    void laPantallaDePersonasVePersonasPeroNoUsuarios() {
        pasa("VER PERSONAS", "personas", "countPersona", "personaSearch");
        rechaza("VER PERSONAS", "usuarios", "countUsuario", "isUserFaceAuth", "usuarioSearchPaginated");
    }

    @Test
    void elBuscadorDeUsuarioLoUsanTesoreriaYAnalisisDeCajaPeroNoLaListaDeUsuarios() {
        for (String rol : new String[]{"TESORERIA VER", "TESORERIA GESTIONAR", "TESORERIA CAJA", "ANALISIS DE CAJA"}) {
            pasa(rol, "usuarioSearchPaginated");
            rechaza(rol, "usuarioSearchPaginatedPorRoles", "usuarioSearchPaginatedConFiltros");
        }
    }

    @Test
    void personaSearchLaUsanTesoreriaYFacturacionPorLosRolesDeCompras() {
        // add-cuenta-bancaria (tesorería) y facturas legales en el central (ANALISIS DE CAJA): dependen de ROLES_COMPRAS.
        pasa("TESORERIA VER", "personaSearch");
        pasa("ANALISIS DE CAJA", "personaSearch");
        pasa("RRHH VER", "personaSearch");
        // Nominar una factura legal (FACTURACION EMITIR) y el listado de facturas (FACTURACION VER).
        pasa("FACTURACION EMITIR", "personaSearch");
        pasa("FACTURACION VER", "personaSearch");
        rechaza("FACTURACION EMITIR", "personas", "usuarios", "usuarioSearchPaginated");
        // Los listados completos no tienen pantalla que los use: solo los roles de usuarios / personas.
        rechaza("TESORERIA VER", "usuarios", "countUsuario", "isUserFaceAuth", "personas", "countPersona");
        rechaza("RRHH VER", "usuarios", "personas");
        rechaza("TESORERIA CAJA", "personaSearch", "personas", "usuarios");
    }
}
