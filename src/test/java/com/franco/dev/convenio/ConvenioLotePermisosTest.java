package com.franco.dev.convenio;

import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Permisos de la F4 (#746) con el control de roles real: proponer el cierre (y forzarlo con la réplica atrasada),
 * retirar ítems, anular y configurar el corte quedan para el administrador del convenio (CONVENIO ADMIN o ADMIN);
 * RRHH revisa, observa y confirma, pero no propone ni fuerza.
 */
class ConvenioLotePermisosTest {

    private static final Long USUARIO_ID = 88L;

    private UsuarioService usuarioService;
    private RoleService roleService;
    private CierreConvenioService cierres;
    private CierreConfigService configuracion;
    private ConvenioLoteGraphQL g;

    @BeforeEach
    void setUp() {
        usuarioService = mock(UsuarioService.class);
        roleService = mock(RoleService.class);
        TesoreriaSecurityService seg = new TesoreriaSecurityService();
        ReflectionTestUtils.setField(seg, "usuarioService", usuarioService);
        ReflectionTestUtils.setField(seg, "roleService", roleService);
        cierres = mock(CierreConvenioService.class);
        configuracion = mock(CierreConfigService.class);
        g = new ConvenioLoteGraphQL(new ConvenioConfig(true, new MockEnvironment()), seg, cierres, configuracion);
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    private void autenticar(String nickname, String... roles) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(nickname, null, Collections.emptyList()));
        Usuario u = new Usuario();
        u.setId(USUARIO_ID);
        when(usuarioService.findByNickname(nickname)).thenReturn(Optional.of(u));
        List<Role> lista = Arrays.stream(roles).map(n -> { Role r = new Role(); r.setNombre(n); return r; })
                .collect(Collectors.toList());
        when(roleService.findByUsuarioId(USUARIO_ID)).thenReturn(lista);
    }

    private void rechazada(org.junit.jupiter.api.function.Executable op) {
        GraphQLException e = assertThrows(GraphQLException.class, op);
        assertTrue(e.getMessage().contains("No autorizado"), e.getMessage());
    }

    @Test
    void elAdministradorDelConvenioFuerzaElCierreConMotivo() {
        autenticar("ana", ConvenioGraphQL.ROL_ADMIN);
        g.convenioLoteProponer(1L, "2026-11", true, "sucursal 7 sin enlace");
        verify(cierres).proponer(1L, "2026-11", true, "sucursal 7 sin enlace", USUARIO_ID);
        g.convenioEmpresaParCierre(1L, 30, null, null, "corte fin de mes");
        verify(configuracion).configurar(1L, 30, null, null, "corte fin de mes", USUARIO_ID);
    }

    @Test
    void elRolAdminTambienFuerza() {
        autenticar("jefe", TesoreriaSecurityService.ADMIN);
        g.convenioLoteProponer(1L, "2026-11", true, "réplica caída");
        verify(cierres).proponer(1L, "2026-11", true, "réplica caída", USUARIO_ID);
    }

    @Test
    void rrhhRevisaPeroNoProponeNiFuerza() {
        autenticar("rrhh", "RRHH GESTIONAR");
        rechazada(() -> g.convenioLoteProponer(1L, "2026-11", true, "x"));
        rechazada(() -> g.convenioLoteProponer(1L, "2026-11", false, null));
        rechazada(() -> g.convenioLoteItemRetirar("u", "i", "x"));
        rechazada(() -> g.convenioLotePedirAnulacion("u", "x"));
        rechazada(() -> g.convenioEmpresaParCierre(1L, 30, false, "2026-12-01", "x"));
        verify(cierres, never()).proponer(anyLong(), anyString(), anyBoolean(), any(), any());
        verifyNoInteractions(configuracion);
        g.convenioLoteConfirmar("u");
        verify(cierres).confirmar("u", USUARIO_ID);
    }

    @Test
    void tesoreriaYCajaNoTocanLotes() {
        autenticar("tesorero", TesoreriaSecurityService.CPP_PAGAR, TesoreriaSecurityService.GESTIONAR);
        rechazada(() -> g.convenioLoteProponer(1L, "2026-11", true, "x"));
        rechazada(() -> g.convenioLoteConfirmar("u"));
        autenticar("cajero", TesoreriaSecurityService.CAJA);
        rechazada(() -> g.convenioLoteProponer(1L, "2026-11", false, null));
        verifyNoInteractions(cierres, configuracion);
    }

    @Test
    void conLaRedApagadaNadieFuerza() {
        ConvenioLoteGraphQL apagada = new ConvenioLoteGraphQL(new ConvenioConfig(false, new MockEnvironment()),
                (TesoreriaSecurityService) ReflectionTestUtils.getField(g, "seguridad"), cierres, configuracion);
        autenticar("ana", ConvenioGraphQL.ROL_ADMIN);
        assertThrows(RuntimeException.class, () -> apagada.convenioLoteProponer(1L, "2026-11", true, "x"));
        verifyNoInteractions(cierres);
    }
}
