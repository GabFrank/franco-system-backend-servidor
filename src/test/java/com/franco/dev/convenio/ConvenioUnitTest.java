package com.franco.dev.convenio;

import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.env.MockEnvironment;

import com.franco.dev.service.financiero.TesoreriaSecurityService;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConvenioUnitTest {

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    // ---- documento canónico ----

    @Test
    void ciQuedaSoloDigitosSinCerosALaIzquierda() {
        assertEquals("1234567", DocumentoCanonico.de("CI", " 1.234.567 "));
        assertEquals("1234567", DocumentoCanonico.de("ci", "01234567"));
        assertThrows(IllegalArgumentException.class, () -> DocumentoCanonico.de("CI", "1234567-8"));
    }

    @Test
    void rucLlevaDvYNoSeConfundeConUnaCi() {
        assertEquals("80012345-6", DocumentoCanonico.de("RUC", "80.012.345 - 6"));
        assertThrows(IllegalArgumentException.class, () -> DocumentoCanonico.de("RUC", "80012345"));
        assertNotEquals(DocumentoCanonico.de("CI", "1234567"), DocumentoCanonico.de("RUC", "123456-7"));
    }

    // ---- url de la empresa par ----

    @Test
    void laUrlTieneQueSerHttpsSinCredencialesNiParametros() {
        assertEquals("https://bodega-api.frcsuite.com", EmpresaParService.validarUrl("https://bodega-api.frcsuite.com/"));
        assertThrows(IllegalArgumentException.class, () -> EmpresaParService.validarUrl("http://bodega-api.frcsuite.com"));
        assertThrows(IllegalArgumentException.class, () -> EmpresaParService.validarUrl("https://u:p@host.com"));
        assertThrows(IllegalArgumentException.class, () -> EmpresaParService.validarUrl("https://host.com?x=1"));
        assertThrows(IllegalArgumentException.class, () -> EmpresaParService.validarUrl("file:///etc/passwd"));
    }

    // ---- reintentos de la bandeja ----

    @Test
    void esperaCreceHastaUnaHora() {
        assertEquals(60, BandejaSalidaService.esperaSegundos(1));
        assertEquals(120, BandejaSalidaService.esperaSegundos(2));
        assertEquals(240, BandejaSalidaService.esperaSegundos(3));
        assertEquals(3600, BandejaSalidaService.esperaSegundos(7));
        assertEquals(3600, BandejaSalidaService.esperaSegundos(19));
    }

    // ---- clave técnica ----

    @Test
    void elHashEsSha256Hex() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ConvenioTokenService.hash(""));
    }

    private ConvenioConfig config(boolean on) {
        return new ConvenioConfig(on, new MockEnvironment());
    }

    @Test
    void conLaRedApagadaLaClaveSeRechazaSinConsultarLaBase() {
        ConvenioTokenService tokens = mock(ConvenioTokenService.class);
        ConvenioTokenAuthenticationProvider p = new ConvenioTokenAuthenticationProvider(config(false), tokens, mock(ConvenioAuditoria.class));
        assertThrows(BadCredentialsException.class, () -> p.authenticate(new ConvenioParAuthentication("frc_cv_xxxxxxxxxxxxxxxx", "1.1.1.1")));
        verifyNoInteractions(tokens);
    }

    @Test
    void conLaRedApagadaLaAdministracionRespondeApagadaSinTocarNada() {
        EmpresaParService empresas = mock(EmpresaParService.class);
        ConvenioTokenService tokens = mock(ConvenioTokenService.class);
        BandejaSalidaService bandeja = mock(BandejaSalidaService.class);
        TesoreriaSecurityService seguridad = mock(TesoreriaSecurityService.class);
        DeudaEmpresaService deudas = mock(DeudaEmpresaService.class);
        CompensacionService comp = mock(CompensacionService.class);
        ConvenioGraphQL g = new ConvenioGraphQL(config(false), empresas, tokens, bandeja,
                mock(ConvenioRecepcionService.class), seguridad, deudas, mock(DeudaMovimientoService.class), comp, "Empresa", "80000001-1");
        java.util.List<org.junit.jupiter.api.function.Executable> ops = Arrays.asList(
                g::convenioEmpresasPar, () -> g.convenioEmitirToken(1L), () -> g.convenioRevocarToken(1L),
                () -> g.convenioBandeja("ERROR", 10), () -> g.convenioReintentar(1L),
                () -> g.convenioProponerDeuda(1L, "ACREEDORA", "PRESTAMO", "PYG", "1000", null, null, null, null, "x", false),
                () -> g.convenioConfirmarDeuda("u"), () -> g.convenioDeudas(null, null), () -> g.convenioSaldoEmpresa(1L),
                // F2c: compensaciones
                () -> g.convenioSugerirCompensacion(1L, "PYG"), () -> g.convenioProponerCompensacion(1L, null),
                () -> g.convenioConfirmarCompensacion("u"), () -> g.convenioRechazarCompensacion("u", "x"),
                () -> g.convenioRetirarCompensacion("u", null), () -> g.convenioPedirAnulacionCompensacion("u", "x"),
                () -> g.convenioCompensaciones(null, null), () -> g.convenioCompensacion("u"));
        // Con permiso: «apagada». Sin permiso: «No autorizado», sin decir si la red está apagada.
        when(seguridad.hasAnyRole(any())).thenReturn(true);
        for (org.junit.jupiter.api.function.Executable op : ops) {
            graphql.GraphQLException e = assertThrows(graphql.GraphQLException.class, op);
            assertTrue(e.getMessage().contains("apagada"), e.getMessage());
        }
        when(seguridad.hasAnyRole(any())).thenReturn(false);
        for (org.junit.jupiter.api.function.Executable op : ops) {
            graphql.GraphQLException e = assertThrows(graphql.GraphQLException.class, op);
            assertTrue(e.getMessage().contains("No autorizado"), e.getMessage());
        }
        verifyNoInteractions(empresas, tokens, bandeja, deudas, comp);
    }

    @Test
    void claveInvalidaSeRechazaYSeAudita() {
        ConvenioTokenService tokens = mock(ConvenioTokenService.class);
        ConvenioAuditoria auditoria = mock(ConvenioAuditoria.class);
        when(tokens.validar(any())).thenReturn(null);
        ConvenioTokenAuthenticationProvider p = new ConvenioTokenAuthenticationProvider(config(true), tokens, auditoria);
        assertThrows(BadCredentialsException.class, () -> p.authenticate(new ConvenioParAuthentication("frc_cv_malamalamalamala", "1.1.1.1")));
        verify(auditoria).registrar(isNull(), isNull(), eq("autenticacion"), eq(false), any(), eq("1.1.1.1"));
    }

    @Test
    void claveValidaDaSesionDeEmpresaPar() {
        ConvenioTokenService tokens = mock(ConvenioTokenService.class);
        when(tokens.validar("frc_cv_buenabuenabuena")).thenReturn(new long[]{9L, 3L});
        ConvenioTokenAuthenticationProvider p = new ConvenioTokenAuthenticationProvider(config(true), tokens, mock(ConvenioAuditoria.class));
        Authentication a = p.authenticate(new ConvenioParAuthentication("frc_cv_buenabuenabuena", "1.1.1.1"));
        assertTrue(a.isAuthenticated());
        assertEquals(3L, ((ConvenioParAuthentication) a).getEmpresaParId());
        assertEquals(ConvenioParAuthentication.ROL, a.getAuthorities().iterator().next().getAuthority());
        assertNull(a.getCredentials());
    }

    // ---- lista blanca ----

    public static class ResolverDePrueba implements GraphQLQueryResolver {
        public String clientes() { return "todos los clientes"; }
        public String convenioEmitirToken() { return "admin"; }
        @ConvenioPar
        public String convenioPing() { return "pong"; }
    }

    private ResolverDePrueba conAspecto(ConvenioAuditoria auditoria) {
        AspectJProxyFactory f = new AspectJProxyFactory(new ResolverDePrueba());
        f.setProxyTargetClass(true);
        f.addAspect(new ConvenioParAspect(auditoria));
        return f.getProxy();
    }

    @Test
    void laEmpresaParSoloLlegaALoQueEstaEnLaListaBlanca() {
        ConvenioAuditoria auditoria = mock(ConvenioAuditoria.class);
        ResolverDePrueba r = conAspecto(auditoria);
        SecurityContextHolder.getContext().setAuthentication(new ConvenioParAuthentication(3L, 9L, "1.1.1.1"));

        assertEquals("pong", r.convenioPing());
        assertThrows(GraphQLException.class, r::clientes);
        assertThrows(GraphQLException.class, r::convenioEmitirToken); // administración: fuera de la lista
        verify(auditoria).registrar(eq(3L), eq(9L), contains("convenioPing"), eq(true), isNull(), any());
        verify(auditoria).registrar(eq(3L), eq(9L), contains("clientes"), eq(false), any(), any());
        verify(auditoria).registrar(eq(3L), eq(9L), contains("convenioEmitirToken"), eq(false), any(), any());
    }

    @Test
    void unUsuarioNoPuedeLlamarLasOperacionesDeLaEmpresaPar() {
        ConvenioAuditoria auditoria = mock(ConvenioAuditoria.class);
        ResolverDePrueba r = conAspecto(auditoria);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("ADMIN", "x", Collections.emptyList()));

        assertEquals("todos los clientes", r.clientes());
        assertThrows(GraphQLException.class, r::convenioPing);
        verifyNoInteractions(auditoria);
    }

    // F2c: con la red apagada ninguna mutación de compensación toca la base (las deudas quedan congeladas, no se mueven).
    @Test
    void compensacionConRedApagadaNoMuta() {
        org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        CompensacionService s = new CompensacionService(jdbc, mock(BandejaSalidaService.class), mock(DeudaEmpresaService.class),
                mock(DeudaMovimientoService.class), mock(com.franco.dev.service.financiero.ClienteCuentaService.class), config(false),
                mock(org.springframework.transaction.PlatformTransactionManager.class), "80011111-1", 72);
        String u = java.util.UUID.randomUUID().toString();
        assertThrows(IllegalStateException.class, () -> s.proponer(1L, Collections.emptyList(), null));
        assertThrows(IllegalStateException.class, () -> s.confirmar(u, null));
        assertThrows(IllegalStateException.class, () -> s.rechazar(u, "x", null));
        assertThrows(IllegalStateException.class, () -> s.retirar(u, "x", null));
        assertThrows(IllegalStateException.class, () -> s.pedirAnulacion(u, "x", null));
        verifyNoInteractions(jdbc);
    }

    // F2c: sin el rol CONVENIO ADMIN (o ADMIN) ninguna operación de compensación llega al servicio, con la red encendida.
    @Test
    void compensacionSinRolNoLlegaAlServicio() {
        TesoreriaSecurityService seguridad = mock(TesoreriaSecurityService.class);
        when(seguridad.hasAnyRole(any())).thenReturn(false);
        CompensacionService comp = mock(CompensacionService.class);
        ConvenioGraphQL g = new ConvenioGraphQL(config(true), mock(EmpresaParService.class), mock(ConvenioTokenService.class),
                mock(BandejaSalidaService.class), mock(ConvenioRecepcionService.class), seguridad, mock(DeudaEmpresaService.class),
                mock(DeudaMovimientoService.class), comp, "Empresa", "80000001-1");
        java.util.List<org.junit.jupiter.api.function.Executable> ops = Arrays.asList(
                () -> g.convenioSugerirCompensacion(1L, "PYG"),
                () -> g.convenioProponerCompensacion(1L, Collections.emptyList()),
                () -> g.convenioConfirmarCompensacion("u"), () -> g.convenioRechazarCompensacion("u", "x"),
                () -> g.convenioRetirarCompensacion("u", "x"), () -> g.convenioPedirAnulacionCompensacion("u", "x"),
                () -> g.convenioAplicarCompensacion("u"), () -> g.convenioCompensaciones(1L, null),
                () -> g.convenioCompensacion("u"), () -> g.convenioCompensacionItems("u"), g::convenioCompensacionesPendientes);
        for (org.junit.jupiter.api.function.Executable op : ops) assertThrows(GraphQLException.class, op);
        verifyNoInteractions(comp);
    }

    @Test
    void conLiquidacionEnElSistemaNoSeRegistraElDescuentoManual() {
        org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(jdbc.queryForObject(contains("liquida_en_sistema"), eq(Boolean.class), eq(1L))).thenReturn(true);
        VentaRedDescuentos d = new VentaRedDescuentos(jdbc, mock(BandejaSalidaService.class));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> d.descuentoManual(1L, "2026-12", null));
        assertTrue(e.getMessage().contains("liquidación de sueldos del sistema"));
        assertTrue(mockingDetails(jdbc).getInvocations().stream().noneMatch(inv -> inv.getMethod().getName().equals("queryForList")));
    }

    @Test
    void lasComprasDeUnParManualNoEntranEnLaLiquidacion() {
        org.springframework.jdbc.core.JdbcTemplate jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        VentaRedDescuentos d = new VentaRedDescuentos(jdbc, mock(BandejaSalidaService.class));
        d.planificar(5L, "2026-12", new java.math.BigDecimal("100"), "MENSUAL", 1L);
        d.reintegros(5L, "MENSUAL", 1L);
        java.util.List<String> sqls = new java.util.ArrayList<>();
        for (org.mockito.invocation.Invocation inv : mockingDetails(jdbc).getInvocations())
            if (inv.getMethod().getName().equals("queryForList")) sqls.add(String.valueOf((Object) inv.getArgument(0)));
        assertEquals(2, sqls.size());
        for (String sql : sqls) assertTrue(sql.contains(VentaRedDescuentos.LIQUIDA_EN_SISTEMA), sql);
    }

    @Test
    void laBandejaSeEnviaEnElOrdenEnQueSeEncolo() {
        BandejaSalidaService bandeja = mock(BandejaSalidaService.class);
        EmpresaParService empresas = mock(EmpresaParService.class);
        ConvenioParCliente cliente = mock(ConvenioParCliente.class);
        java.util.List<java.util.Map<String, Object>> filas = new java.util.ArrayList<>();
        for (long id : new long[]{11, 13, 10, 9, 12}) {
            java.util.Map<String, Object> f = new java.util.HashMap<>();
            f.put("id", id);
            f.put("uuid", "u" + id);
            f.put("empresa_par_id", 1L);
            f.put("tipo", "T" + id);
            f.put("payload", "{}");
            f.put("intentos", 0);
            filas.add(f);
        }
        when(bandeja.reclamar(50)).thenReturn(filas);
        java.util.Map<String, Object> par = new java.util.HashMap<>();
        par.put("activo", true);
        par.put("url_api", "https://par.invalid");
        when(empresas.buscar(1L)).thenReturn(par);
        java.util.List<Object> enviados = new java.util.ArrayList<>();
        when(cliente.ejecutar(eq(1L), anyString(), anyString(), anyMap())).thenAnswer(inv -> {
            enviados.add(((java.util.Map<?, ?>) inv.getArgument(3)).get("tipo"));
            return null;
        });
        assertEquals(5, new ConvenioBandejaScheduler(config(true), bandeja, empresas, cliente).procesar(50));
        assertEquals(Arrays.asList("T9", "T10", "T11", "T12", "T13"), enviados);
    }
}
