package com.franco.dev.graphql.personas.resolver;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.RrhhAlcanceService;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code Funcionario.sueldo} (issue #177): lo ve el titular, cualquier rol RRHH (o ADMIN), y RRHH SUCURSAL solo
 * para los funcionarios de sus sucursales. Los demas reciben null. El credito no se oculta: es el limite de venta
 * a credito, se edita en el legajo y ya es publico como Cliente.credito.
 */
class FuncionarioResolverSueldoTest {

    private static final BigDecimal SUELDO = new BigDecimal("3500000");

    private final UsuarioService usuarios = mock(UsuarioService.class);
    private final RoleService roles = mock(RoleService.class);
    private final RrhhAlcanceService alcance = mock(RrhhAlcanceService.class);
    private final FuncionarioResolver resolver = new FuncionarioResolver();

    @BeforeEach
    void armar() {
        RrhhSecurityService seg = new RrhhSecurityService();
        ReflectionTestUtils.setField(seg, "usuarioService", usuarios);
        ReflectionTestUtils.setField(seg, "roleService", roles);
        ReflectionTestUtils.setField(resolver, "rrhhSecurityService", seg);
        ReflectionTestUtils.setField(resolver, "rrhhAlcanceService", alcance);
        when(alcance.sucursales()).thenReturn(Collections.singletonList(5L));
        sesion("PEPE", 1L, 10L);
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void titular_loVe() {
        conRoles("CAJERO");
        assertEquals(SUELDO, resolver.sueldo(funcionario(10L, 1L)));
    }

    @Test
    void otroSinRol_null() {
        conRoles("CAJERO", "VER FUNCIONARIOS", "EDITAR FUNCIONARIOS");
        assertNull(resolver.sueldo(funcionario(20L, 1L)));
    }

    @Test
    void cualquierRolRrhh_loVe() {
        for (String r : RrhhSecurityService.TODOS) {
            conRoles(r.toLowerCase() + " ");
            assertEquals(SUELDO, resolver.sueldo(funcionario(20L, 1L)), r);
        }
    }

    @Test
    void rolAdmin_loVe() {
        conRoles("ADMIN");
        assertEquals(SUELDO, resolver.sueldo(funcionario(20L, 1L)));
    }

    @Test
    void nicknameAdminPelado_loVe() {
        sesion("ADMIN", 2L, 30L);
        when(roles.findByUsuarioId(2L)).thenReturn(Collections.emptyList());
        assertEquals(SUELDO, resolver.sueldo(funcionario(20L, 1L)));
    }

    @Test
    void rrhhSucursal_soloSusSucursales() {
        conRoles("RRHH SUCURSAL");
        assertEquals(SUELDO, resolver.sueldo(funcionario(20L, 5L)));
        assertNull(resolver.sueldo(funcionario(21L, 6L)));
        assertNull(resolver.sueldo(funcionario(22L, null)));
    }

    @Test
    void sinSesion_null() {
        SecurityContextHolder.clearContext();
        assertNull(resolver.sueldo(funcionario(20L, 1L)));
    }

    @Test
    void usuarioInactivo_null_auncomoTitular() {
        conRoles("CAJERO");
        usuarios.findByNickname("PEPE").get().setActivo(false);
        assertNull(resolver.sueldo(funcionario(10L, 1L)));
    }

    @Test
    void sueldoNull_sigueNull() {
        conRoles("RRHH VER");
        Funcionario f = funcionario(20L, 1L);
        f.setSueldo(null);
        assertNull(resolver.sueldo(f));
    }

    @Test
    void enUnaLista_losRolesSeLeenUnaVezPorRequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        conRoles("RRHH SUCURSAL");
        for (long i = 0; i < 20; i++) resolver.sueldo(funcionario(100L + i, 5L));
        // una lectura para TODOS y otra para SUCURSAL, sin importar cuantas filas tenga la lista
        verify(roles, atMost(2)).findByUsuarioId(anyLong());
        verify(alcance, times(1)).sucursales();
    }

    private void conRoles(String... nombres) {
        Role[] rs = Arrays.stream(nombres).map(n -> {
            Role r = new Role();
            r.setNombre(n);
            return r;
        }).toArray(Role[]::new);
        when(roles.findByUsuarioId(1L)).thenReturn(Arrays.asList(rs));
    }

    private void sesion(String nick, Long usuarioId, Long personaId) {
        Usuario u = new Usuario();
        u.setId(usuarioId);
        u.setNickname(nick);
        u.setActivo(true);
        u.setPersona(persona(personaId));
        when(usuarios.findByNickname(nick)).thenReturn(Optional.of(u));
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(nick, null));
    }

    private static Funcionario funcionario(Long personaId, Long sucursalId) {
        Funcionario f = new Funcionario();
        f.setPersona(persona(personaId));
        if (sucursalId != null) {
            Sucursal s = new Sucursal();
            s.setId(sucursalId);
            f.setSucursal(s);
        }
        f.setSueldo(SUELDO);
        return f;
    }

    private static Persona persona(Long id) {
        Persona p = new Persona();
        p.setId(id);
        return p;
    }
}
