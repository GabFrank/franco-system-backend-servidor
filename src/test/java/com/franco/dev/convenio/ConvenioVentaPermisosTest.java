package com.franco.dev.convenio;

import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.core.JdbcTemplate;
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

/** Permisos por rol de la red venta por venta (#746 F4 v2), con el control de roles real. */
class ConvenioVentaPermisosTest {

    private static final Long USUARIO_ID = 78L;

    private final UsuarioService usuarioService = mock(UsuarioService.class);
    private final RoleService roleService = mock(RoleService.class);
    private final VentaRedService ventas = mock(VentaRedService.class);
    private final VentaRedDescuentos descuentos = mock(VentaRedDescuentos.class);
    private final CierrePeriodoService cierres = mock(CierrePeriodoService.class);
    private final CierreConfigService configuracion = mock(CierreConfigService.class);

    private final LimiteRedService limites = mock(LimiteRedService.class);

    private ConvenioVentaGraphQL g(boolean redEncendida) {
        TesoreriaSecurityService seg = new TesoreriaSecurityService();
        ReflectionTestUtils.setField(seg, "usuarioService", usuarioService);
        ReflectionTestUtils.setField(seg, "roleService", roleService);
        return new ConvenioVentaGraphQL(new ConvenioConfig(redEncendida, new MockEnvironment()), seg, ventas, descuentos, cierres,
                configuracion, mock(JdbcTemplate.class), limites);
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    private void autenticar(String nickname, String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(nickname, null, Collections.emptyList()));
        Usuario u = new Usuario();
        u.setId(USUARIO_ID);
        when(usuarioService.findByNickname(nickname)).thenReturn(Optional.of(u));
        List<Role> lista = Arrays.stream(roles).map(n -> { Role r = new Role(); r.setNombre(n); return r; }).collect(Collectors.toList());
        when(roleService.findByUsuarioId(USUARIO_ID)).thenReturn(lista);
    }

    /** Acciones de la empleadora (RRHH). */
    private List<Executable> rrhh(ConvenioVentaGraphQL g) {
        return Arrays.asList(() -> g.convenioVentaReclamar("u", "NO_RECONOCIDA", null), () -> g.convenioVentaRetirarReclamo("u"),
                () -> g.convenioVentaNoDescontar("u", "x"), () -> g.convenioVentaVincular("u", 1L),
                () -> g.convenioLimiteAsignar(1L, 2L, "500000", null));
    }

    /** Acciones de la vendedora. */
    private List<Executable> vendedora(ConvenioVentaGraphQL g) {
        return Arrays.asList(() -> g.convenioVentaCorregir("u", "1000", "motivo largo"), () -> g.convenioVentaRechazarReclamo("u", "ticket firmado"));
    }

    private static void pasan(List<Executable> ops) throws Throwable {
        for (Executable op : ops) op.execute();
    }

    private static void rechazadas(List<Executable> ops, String texto) {
        for (Executable op : ops) {
            GraphQLException e = assertThrows(GraphQLException.class, op);
            assertTrue(e.getMessage().contains(texto), e.getMessage());
        }
    }

    @Test
    void rrhhOperaLaEmpleadoraPeroNoLaVendedoraNiElCierre() throws Throwable {
        autenticar("rrhh", "RRHH GESTIONAR");
        ConvenioVentaGraphQL g = g(true);
        pasan(rrhh(g));
        verify(ventas).reclamar("u", "NO_RECONOCIDA", null, USUARIO_ID);
        verify(ventas).vincular("u", 1L, USUARIO_ID);
        rechazadas(vendedora(g), "No autorizado");
        rechazadas(Collections.singletonList(() -> g.convenioCerrarPeriodo(1L, "2026-11")), "No autorizado");
        rechazadas(Collections.singletonList(() -> g.convenioCierreCancelarSaldo(1L, "2026-11")), "No autorizado");
        verify(ventas, never()).corregir(any(), any(), any(), any());
        verifyNoInteractions(cierres);
    }

    @Test
    void tesoreriaOperaLaVendedoraPeroNoReclama() throws Throwable {
        autenticar("tesorero", TesoreriaSecurityService.CPC_COBRAR);
        ConvenioVentaGraphQL g = g(true);
        pasan(vendedora(g));
        verify(ventas).rechazarReclamo("u", "ticket firmado", USUARIO_ID);
        rechazadas(rrhh(g), "No autorizado");
        rechazadas(Collections.singletonList(() -> g.convenioCierreCancelarSaldo(1L, "2026-11")), "No autorizado");
        verify(ventas, never()).reclamar(any(), any(), any(), any());
        verifyNoInteractions(cierres);
    }

    @Test
    void rrhhVerSoloLee() {
        autenticar("lector", "RRHH VER");
        ConvenioVentaGraphQL g = g(true);
        g.convenioVentasRed("EMPLEADORA", null, null, null, null, 50, 0);
        g.convenioLimites();
        rechazadas(rrhh(g), "No autorizado");
        rechazadas(vendedora(g), "No autorizado");
    }

    @Test
    void sinRolNoVeNiOpera() {
        autenticar("cajero", TesoreriaSecurityService.CAJA);
        ConvenioVentaGraphQL g = g(true);
        rechazadas(Collections.singletonList(() -> g.convenioVentasRed("EMPLEADORA", null, null, null, null, 50, 0)), "No autorizado");
        rechazadas(Collections.singletonList(g::convenioLimites), "No autorizado");
        rechazadas(rrhh(g), "No autorizado");
        verifyNoInteractions(ventas);
    }

    @Test
    void administradorDelConvenioCierraYConfigura() throws Throwable {
        autenticar("ana", ConvenioGraphQL.ROL_ADMIN);
        ConvenioVentaGraphQL g = g(true);
        pasan(rrhh(g));
        pasan(vendedora(g));
        g.convenioCerrarPeriodo(1L, "2026-11");
        verify(cierres).cerrar(1L, "2026-11");
        g.convenioCierreCancelarSaldo(1L, "2026-12");
        verify(cierres).cancelarSaldo(1L, "2026-12", USUARIO_ID);
    }

    @Test
    void conLaRedApagadaNoSeOperaNada() {
        autenticar("ana", ConvenioGraphQL.ROL_ADMIN);
        ConvenioVentaGraphQL g = g(false);
        for (Executable op : rrhh(g)) assertThrows(RuntimeException.class, op);
        for (Executable op : vendedora(g)) assertThrows(RuntimeException.class, op);
        verifyNoInteractions(ventas);
    }
}
