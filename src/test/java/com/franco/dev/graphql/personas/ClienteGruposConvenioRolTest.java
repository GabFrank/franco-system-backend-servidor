package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.ClienteGrupoConvenio;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.service.personas.*;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/**
 * #735 decision 1: asignar grupos pide el permiso de editar clientes; si cambian las reglas vigentes del grupo
 * principal, ademas lo que pide cambiar esa regla al cliente: tope → TESORERIA GESTIONAR; limite → ADMIN, o
 * RRHH GESTIONAR/CONFIG si la persona es funcionario.
 */
class ClienteGruposConvenioRolTest {

    private ClienteGrupoConvenioService service;
    private GrupoConvenioService grupos;
    private ClienteService clientes;
    private FuncionarioService funcionarios;
    private final List<ClienteGrupoConvenio> actuales = new ArrayList<>();
    private Cliente cliente;

    @BeforeEach
    void setUp() {
        service = mock(ClienteGrupoConvenioService.class);
        grupos = mock(GrupoConvenioService.class);
        clientes = mock(ClienteService.class);
        funcionarios = mock(FuncionarioService.class);
        when(service.deCliente(5L)).thenReturn(actuales);
        Persona p = new Persona();
        p.setId(7L);
        Cliente c = new Cliente();
        c.setId(5L);
        c.setPersona(p);
        when(clientes.findById(5L)).thenReturn(Optional.of(c));
        cliente = c;
        grupo(1L, null, null);
        grupo(2L, "20", null);
        grupo(3L, null, "500000");
    }

    private void grupo(Long id, String tope, String limite) {
        GrupoConvenio g = new GrupoConvenio();
        g.setId(id);
        g.setNombre("G" + id);
        g.setActivo(true);
        g.setDescuentoTopePorcentaje(tope == null ? null : new BigDecimal(tope));
        g.setLimiteCredito(limite == null ? null : new BigDecimal(limite));
        when(grupos.findById(id)).thenReturn(Optional.of(g));
    }

    private void tienePrincipal(Long grupoId) {
        ClienteGrupoConvenio m = new ClienteGrupoConvenio();
        m.setGrupoConvenio(grupos.findById(grupoId).get());
        m.setPrincipal(true);
        actuales.add(m);
    }

    private ClienteGrupoConvenioGraphQL resolver(String... roles) {
        return new ClienteGrupoConvenioGraphQL(service, grupos, clientes, funcionarios, new ConvenioSecurityFalso(roles));
    }

    private void rechazado(ClienteGrupoConvenioGraphQL r, List<Long> ids, Long principal) {
        assertThrows(GraphQLException.class, () -> r.saveClienteGruposConvenio(5L, ids, principal));
        verify(service, never()).reemplazar(any(), anyList(), any(), any());
    }

    @Test
    void sinRolDeClientesSeRechaza() {
        rechazado(resolver("VENTA TOUCH"), Collections.singletonList(1L), 1L);
    }

    @Test
    void grupoSinReglasConVerUsuarios() {
        resolver("VER USUARIOS").saveClienteGruposConvenio(5L, Collections.singletonList(1L), 1L);
        verify(service).reemplazar(eq5(), anyList(), any(), any());
    }

    @Test
    void principalConTopePideTesoreriaGestionar() {
        rechazado(resolver("VER USUARIOS"), Collections.singletonList(2L), 2L);
        resolver("VER USUARIOS", ConvenioSecurityService.TESORERIA_GESTIONAR)
                .saveClienteGruposConvenio(5L, Collections.singletonList(2L), 2L);
        verify(service).reemplazar(eq5(), anyList(), any(), any());
    }

    @Test
    void sacarElPrincipalConTopePideTesoreriaGestionar() {
        tienePrincipal(2L);
        rechazado(resolver("VER USUARIOS"), Collections.emptyList(), null);
    }

    @Test
    void secundarioConTopeNoPideMas() {
        tienePrincipal(1L);
        resolver("VER USUARIOS").saveClienteGruposConvenio(5L, Arrays.asList(1L, 2L), 1L);
        verify(service).reemplazar(eq5(), anyList(), any(), any());
    }

    @Test
    void principalConLimitePideAdmin() {
        rechazado(resolver("VER USUARIOS", ConvenioSecurityService.TESORERIA_GESTIONAR), Collections.singletonList(3L), 3L);
        resolver(ConvenioSecurityService.ADMIN).saveClienteGruposConvenio(5L, Collections.singletonList(3L), 3L);
        verify(service).reemplazar(eq5(), anyList(), any(), any());
    }

    @Test
    void principalConLimiteEnFuncionarioPideRrhh() {
        when(funcionarios.findByPersonaId(7L)).thenReturn(new Funcionario());
        resolver("VER USUARIOS", ConvenioSecurityService.RRHH_GESTIONAR)
                .saveClienteGruposConvenio(5L, Collections.singletonList(3L), 3L);
        verify(service).reemplazar(eq5(), anyList(), any(), any());
    }

    @Test
    void unSoloGrupoSinPrincipalCuentaComoPrincipal() {
        rechazado(resolver("VER USUARIOS"), Collections.singletonList(2L), null);
    }

    private static Long eq5() {
        return org.mockito.ArgumentMatchers.eq(5L);
    }

    /** #735: al quedar en un grupo principal con tope, el tope propio del cliente se borra (ya no rige). */
    @Test
    void principalConTopeBorraElTopePropio() {
        cliente.setDescuentoTopePorcentaje(new BigDecimal("50"));
        resolver("VER USUARIOS", ConvenioSecurityService.TESORERIA_GESTIONAR)
                .saveClienteGruposConvenio(5L, Collections.singletonList(2L), 2L);
        assertNull(cliente.getDescuentoTopePorcentaje());
        verify(clientes).save(cliente);
    }

    @Test
    void principalSinTopeConservaElTopePropio() {
        cliente.setDescuentoTopePorcentaje(new BigDecimal("50"));
        resolver("VER USUARIOS").saveClienteGruposConvenio(5L, Collections.singletonList(1L), 1L);
        assertEquals(0, new BigDecimal("50").compareTo(cliente.getDescuentoTopePorcentaje()));
        verify(clientes, never()).save(any());
    }
}
