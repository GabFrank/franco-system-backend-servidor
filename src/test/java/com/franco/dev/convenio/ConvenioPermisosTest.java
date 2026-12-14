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
import org.junit.jupiter.api.function.Executable;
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
 * Permisos por rol de la red de convenios (#746), con el control de roles real (no un mock de hasAnyRole).
 * Decisión del propietario (9/12): la compensación queda solo para el administrador del convenio
 * (CONVENIO ADMIN o ADMIN); los pagos entre empresas siguen con los permisos de tesorería.
 */
class ConvenioPermisosTest {

    private static final Long USUARIO_ID = 77L;

    private UsuarioService usuarioService;
    private RoleService roleService;
    private CompensacionService comp;
    private DeudaMovimientoService movimientos;
    private ConvenioGraphQL g;

    @BeforeEach
    void setUp() {
        usuarioService = mock(UsuarioService.class);
        roleService = mock(RoleService.class);
        TesoreriaSecurityService seg = new TesoreriaSecurityService();
        ReflectionTestUtils.setField(seg, "usuarioService", usuarioService);
        ReflectionTestUtils.setField(seg, "roleService", roleService);
        comp = mock(CompensacionService.class);
        movimientos = mock(DeudaMovimientoService.class);
        g = new ConvenioGraphQL(new ConvenioConfig(true, new MockEnvironment()), mock(EmpresaParService.class),
                mock(ConvenioTokenService.class), mock(BandejaSalidaService.class), mock(ConvenioRecepcionService.class),
                seg, mock(DeudaEmpresaService.class), movimientos, comp, "Empresa", "80000001-1");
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

    private List<Executable> compensaciones() {
        return Arrays.asList(
                () -> g.convenioSugerirCompensacion(1L, "PYG"), () -> g.convenioProponerCompensacion(1L, null),
                () -> g.convenioConfirmarCompensacion("u"), () -> g.convenioRechazarCompensacion("u", "x"),
                () -> g.convenioRetirarCompensacion("u", null), () -> g.convenioPedirAnulacionCompensacion("u", "x"),
                () -> g.convenioAplicarCompensacion("u"), () -> g.convenioCompensaciones(null, null),
                () -> g.convenioCompensacion("u"), () -> g.convenioCompensacionItems("u"),
                g::convenioCompensacionesPendientes);
    }

    private void todasPasan(List<Executable> ops) throws Throwable {
        for (Executable op : ops) op.execute();
    }

    private void todasRechazadas(List<Executable> ops) {
        for (Executable op : ops) {
            GraphQLException e = assertThrows(GraphQLException.class, op);
            assertTrue(e.getMessage().contains("No autorizado"), e.getMessage());
        }
    }

    @Test
    void elAdministradorDelConvenioCompensa() throws Throwable {
        autenticar("ana", ConvenioGraphQL.ROL_ADMIN);
        todasPasan(compensaciones());
        verify(comp).proponer(eq(1L), anyList(), eq(USUARIO_ID));
        verify(comp).confirmar("u", USUARIO_ID);
        verify(comp).aplicar("u", USUARIO_ID);
    }

    @Test
    void elRolAdminCompensa() throws Throwable {
        autenticar("jefe", TesoreriaSecurityService.ADMIN);
        todasPasan(compensaciones());
        verify(comp).pedirAnulacion("u", "x", USUARIO_ID);
    }

    @Test
    void tesoreriaSinAdministradorDelConvenioNoCompensa() {
        autenticar("tesorero", TesoreriaSecurityService.CPP_PAGAR, TesoreriaSecurityService.CPC_COBRAR,
                TesoreriaSecurityService.GESTIONAR);
        todasRechazadas(compensaciones());
        verifyNoInteractions(comp);
    }

    @Test
    void sinRolNoCompensa() {
        autenticar("cajero", TesoreriaSecurityService.CAJA);
        todasRechazadas(compensaciones());
        verifyNoInteractions(comp);
    }

    @Test
    void losPagosSiguenConLosPermisosDeTesoreria() throws Throwable {
        // Pagar (y anular un pago) pide CPP; confirmar lo que entró (o rechazarlo) pide CPC.
        autenticar("tesorero", TesoreriaSecurityService.CPP_PAGAR);
        g.convenioPedirAnulacionMovimiento("m", "x");
        todasRechazadas(Collections.singletonList(() -> g.convenioRechazarMovimiento("m", "x")));

        autenticar("cobrador", TesoreriaSecurityService.CPC_COBRAR);
        g.convenioRechazarMovimiento("m", "x");
        todasRechazadas(Collections.singletonList(() -> g.convenioPedirAnulacionMovimiento("m2", "x")));

        // El administrador del convenio solo no paga: compensar y pagar son permisos distintos a propósito.
        autenticar("ana", ConvenioGraphQL.ROL_ADMIN);
        todasRechazadas(Arrays.asList(() -> g.convenioPedirAnulacionMovimiento("m3", "x"),
                () -> g.convenioRechazarMovimiento("m3", "x")));

        verify(movimientos).pedirAnulacion("m", "x", USUARIO_ID);
        verify(movimientos).rechazar("m", "x", USUARIO_ID);
        verify(movimientos, never()).pedirAnulacion(eq("m2"), any(), any());
        verify(movimientos, never()).pedirAnulacion(eq("m3"), any(), any());
        verify(movimientos, never()).rechazar(eq("m3"), any(), any());
    }
}
