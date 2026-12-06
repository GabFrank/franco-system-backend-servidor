package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.graphql.personas.input.ClienteInput;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.PersonaService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * saveCliente: cambiar el credito exige ADMIN, o RRHH GESTIONAR / CONFIG si la persona es funcionario (el save
 * se lo copia al legajo). Un credito igual al guardado (null = 0) pasa sin rol, y el control va antes de
 * guardar la persona o el cliente.
 */
class ClienteCreditoRolTest {

    private ClienteGraphQL resolver;
    private ClienteService service;
    private PersonaService personaService;
    private FuncionarioService funcionarioService;
    private Persona persona;
    private com.franco.dev.service.personas.ClienteGrupoConvenioService grupos;

    @BeforeEach
    void setUp() {
        resolver = new ObjenesisStd().newInstance(ClienteGraphQL.class);
        service = mock(ClienteService.class);
        personaService = mock(PersonaService.class);
        funcionarioService = mock(FuncionarioService.class);
        ReflectionTestUtils.setField(resolver, "service", service);
        ReflectionTestUtils.setField(resolver, "personaService", personaService);
        ReflectionTestUtils.setField(resolver, "funcionarioService", funcionarioService);
        grupos = mock(com.franco.dev.service.personas.ClienteGrupoConvenioService.class);
        ReflectionTestUtils.setField(resolver, "reglasConvenio",
                new com.franco.dev.service.personas.ReglasConvenioService(grupos));
        persona = new Persona();
        persona.setId(7L);
        when(personaService.findById(7L)).thenReturn(Optional.of(persona));
        when(service.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private void sesion(String... roles) {
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, roles));
    }

    private void guardado(Float credito) {
        Cliente c = new Cliente();
        c.setId(1L);
        c.setPersona(persona);
        c.setCredito(credito);
        when(service.findById(1L)).thenReturn(Optional.of(c));
    }

    private Funcionario esFuncionario(Float credito) {
        Funcionario f = new Funcionario();
        f.setCredito(credito);
        when(funcionarioService.findByPersonaId(7L)).thenReturn(f);
        return f;
    }

    private static ClienteInput edicion(Float credito) {
        ClienteInput in = new ClienteInput();
        in.setId(1L);
        in.setPersonaId(7L);
        in.setCredito(credito);
        return in;
    }

    private void rechazado(ClienteInput in) {
        assertThrows(GraphQLException.class, () -> resolver.saveCliente(in));
        verify(service, never()).save(any());
        verify(personaService, never()).save(any());
        verify(funcionarioService, never()).save(any());
    }

    private void grupoPrincipalConLimite(String limite) {
        com.franco.dev.domain.personas.GrupoConvenio g = new com.franco.dev.domain.personas.GrupoConvenio();
        g.setActivo(true);
        g.setLimiteCredito(new java.math.BigDecimal(limite));
        when(grupos.principalActivo(1L)).thenReturn(Optional.of(g));
    }

    @Test
    void creditoCeroPorNullSinGrupoNoPideRol() {
        // #735, Review Focus 3: un desktop viejo manda 0 por un credito vacio; sin grupo el limite no cambia.
        sesion("VER USUARIOS");
        guardado(null);
        assertNotNull(resolver.saveCliente(edicion(0f)));
    }

    @Test
    void creditoNullPorCeroConGrupoPideRol() {
        // #735: con grupo de 500.000, pasar de 0 (bloqueado) a vacio (hereda) cambia el limite efectivo.
        sesion("VER USUARIOS");
        guardado(0f);
        grupoPrincipalConLimite("500000");
        rechazado(edicion(null));
        sesion("ADMIN");
        assertNull(resolver.saveCliente(edicion(null)).getCredito());
    }

    @Test
    void creditoVacioConGrupoEditarSinCambiosPasa() {
        sesion("VER USUARIOS");
        guardado(null);
        grupoPrincipalConLimite("500000");
        assertNull(resolver.saveCliente(edicion(null)).getCredito());
    }

    @Test
    void elCreditoVacioSeCopiaAlLegajo() {
        // #735 decision 2: si el legajo quedara en 0, el proximo guardado del legajo bloquearia el limite del grupo.
        guardado(0f);
        Funcionario f = esFuncionario(0f);
        sesion("VER PERSONAS", "RRHH CONFIG");
        resolver.saveCliente(edicion(null));
        assertNull(f.getCredito());
        verify(funcionarioService).save(f);
    }

    @Test
    void conVerPersonasEditarSinTocarElCreditoPasa() {
        sesion("VER PERSONAS");
        guardado(null);
        assertNotNull(resolver.saveCliente(edicion(0f)));
    }

    @Test
    void borrarElCreditoConLaXEsUnCambio() {
        sesion("VER USUARIOS");
        guardado(500000f);
        rechazado(edicion(null));
        sesion("ADMIN");
        assertNull(resolver.saveCliente(edicion(null)).getCredito());
    }

    @Test
    void cambiarElCreditoDeUnClienteSinAdminSeRechaza() {
        sesion("VER USUARIOS", "RRHH GESTIONAR");
        guardado(100000f);
        rechazado(edicion(900000f));
    }

    @Test
    void adminCambiaElCreditoDeUnCliente() {
        sesion("ADMIN");
        guardado(100000f);
        assertEquals(900000f, resolver.saveCliente(edicion(900000f)).getCredito());
    }

    @Test
    void elCreditoDeUnFuncionarioLoCambiaRrhhYSeCopiaAlLegajo() {
        guardado(100000f);
        Funcionario f = esFuncionario(100000f);
        sesion("VER PERSONAS");
        rechazado(edicion(900000f));
        sesion("VER PERSONAS", "RRHH CONFIG");
        resolver.saveCliente(edicion(900000f));
        assertEquals(900000f, f.getCredito());
        verify(funcionarioService).save(f);
    }

    @Test
    void sinCambioDeCreditoNoSeTocaElLegajo() {
        sesion("VER PERSONAS");
        guardado(100000f);
        esFuncionario(100000f);
        resolver.saveCliente(edicion(100000f));
        verify(funcionarioService, never()).save(any());
    }

    @Test
    void elAltaConCreditoSinAdminSeRechazaYSinCreditoPasa() {
        sesion("VER USUARIOS");
        ClienteInput alta = new ClienteInput();
        alta.setPersonaId(7L);
        alta.setCredito(50000f);
        rechazado(alta);
        alta.setCredito(0f);
        assertNotNull(resolver.saveCliente(alta));
    }

    @Test
    void elAltaParaUnFuncionarioNoLePisaElCredito() {
        sesion("VER USUARIOS");
        esFuncionario(100000f);
        ClienteInput alta = new ClienteInput();
        alta.setPersonaId(7L);
        alta.setCredito(0f);
        rechazado(alta);
        alta.setCredito(100000f);
        assertNotNull(resolver.saveCliente(alta));
        verify(funcionarioService, never()).save(any());
    }

    @Test
    void pasarElClienteAOtraPersonaSinAdminSeRechaza() {
        sesion("VER PERSONAS", "RRHH GESTIONAR");
        guardado(100000f);
        Persona otra = new Persona();
        otra.setId(8L);
        when(personaService.findById(8L)).thenReturn(Optional.of(otra));
        Funcionario ajeno = new Funcionario();
        ajeno.setCredito(0f);
        when(funcionarioService.findByPersonaId(8L)).thenReturn(ajeno);
        ClienteInput in = edicion(100000f);
        in.setPersonaId(8L);
        rechazado(in);
        sesion("ADMIN");
        resolver.saveCliente(in);
        assertEquals(100000f, ajeno.getCredito());
    }

    @Test
    void editarSinSucursalConservaLaGuardada() {
        sesion("VER PERSONAS");
        com.franco.dev.domain.empresarial.Sucursal sucursal = new com.franco.dev.domain.empresarial.Sucursal();
        sucursal.setId(13L);
        Cliente c = new Cliente();
        c.setId(1L);
        c.setPersona(persona);
        c.setSucursal(sucursal);
        when(service.findById(1L)).thenReturn(Optional.of(c));
        assertSame(sucursal, resolver.saveCliente(edicion(null)).getSucursal());
    }

    @Test
    void editarConSucursalLaCambia() {
        sesion("VER PERSONAS");
        com.franco.dev.domain.empresarial.Sucursal vieja = new com.franco.dev.domain.empresarial.Sucursal();
        vieja.setId(13L);
        com.franco.dev.domain.empresarial.Sucursal nueva = new com.franco.dev.domain.empresarial.Sucursal();
        nueva.setId(24L);
        com.franco.dev.service.empresarial.SucursalService sucursalService = mock(com.franco.dev.service.empresarial.SucursalService.class);
        when(sucursalService.findById(24L)).thenReturn(Optional.of(nueva));
        ReflectionTestUtils.setField(resolver, "sucursalService", sucursalService);
        Cliente c = new Cliente();
        c.setId(1L);
        c.setPersona(persona);
        c.setSucursal(vieja);
        when(service.findById(1L)).thenReturn(Optional.of(c));
        ClienteInput in = edicion(null);
        in.setSucursalId(24L);
        assertSame(nueva, resolver.saveCliente(in).getSucursal());
    }

    @Test
    void elAltaSinSucursalQuedaSinSucursal() {
        sesion("VER USUARIOS");
        ClienteInput alta = new ClienteInput();
        alta.setPersonaId(7L);
        alta.setCredito(0f);
        assertNull(resolver.saveCliente(alta).getSucursal());
    }

    @Test
    void editarUnClienteQueNoExisteSeRechaza() {
        sesion("VER PERSONAS");
        when(service.findById(2L)).thenReturn(Optional.empty());
        ClienteInput in = edicion(0f);
        in.setId(2L);
        rechazado(in);
    }

    @Test
    void editarConservaElSaldoDeLaCuentaCorriente() {
        sesion("VER PERSONAS");
        Cliente c = new Cliente();
        c.setId(1L);
        c.setPersona(persona);
        c.setSaldoActual(new java.math.BigDecimal("250000"));
        when(service.findById(1L)).thenReturn(Optional.of(c));
        assertEquals(0, new java.math.BigDecimal("250000").compareTo(resolver.saveCliente(edicion(null)).getSaldoActual()));
    }

    @Test
    void editarConservaLaFechaDeAlta() {
        sesion("VER PERSONAS");
        java.time.LocalDateTime alta = java.time.LocalDateTime.of(2024, 3, 15, 10, 30);
        Cliente c = new Cliente();
        c.setId(1L);
        c.setPersona(persona);
        c.setCreadoEn(alta);
        when(service.findById(1L)).thenReturn(Optional.of(c));
        assertEquals(alta, resolver.saveCliente(edicion(null)).getCreadoEn());
    }
}
