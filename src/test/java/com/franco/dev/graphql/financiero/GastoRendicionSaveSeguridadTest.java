package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.GastoRendicion;
import com.franco.dev.domain.financiero.PreGasto;
import com.franco.dev.domain.financiero.enums.EstadoPreGasto;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.financiero.input.GastoRendicionInput;
import com.franco.dev.service.activos.EnteService;
import com.franco.dev.service.financiero.GastoRendicionService;
import com.franco.dev.service.financiero.PreGastoService;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.financiero.TipoGastoService;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * saveGastoRendicion (issue #177). Rinden los involucrados del gasto (responsable, delegado, quien confirmo el
 * retiro o quien creo la solicitud) o caja (ANALISIS DE CAJA / ADMIN); solo un gasto ya entregado (TRAMITE o
 * PAGADO), y una rendicion guardada no se reescribe. La PWA y frc-mobile siempre crean, con su propio usuario.
 */
class GastoRendicionSaveSeguridadTest {

    private static final long RESPONSABLE = 100L, DELEGADO = 101L, RETIRANTE = 102L, CREADOR_USUARIO = 50L;

    private final GastoRendicionService service = mock(GastoRendicionService.class);
    private final PreGastoService preGastoService = mock(PreGastoService.class);
    private final UsuarioService usuarioService = mock(UsuarioService.class);
    private final GastoRendicionGraphQL resolver = new GastoRendicionGraphQL(service, preGastoService,
            mock(TipoGastoService.class), mock(EnteService.class), mock(PersonaService.class), usuarioService);
    private PreGasto gasto;

    @BeforeEach
    void armar() {
        gasto = new PreGasto();
        gasto.setId(7L);
        gasto.setSucursalId(3L);
        gasto.setEstado(EstadoPreGasto.TRAMITE);
        gasto.setMontoRetirado(new BigDecimal("150000"));
        gasto.setFuncionario(persona(RESPONSABLE));
        gasto.setDelegadoA(persona(DELEGADO));
        gasto.setRetiroConfirmadoFuncionario(persona(RETIRANTE));
        Usuario creador = new Usuario();
        creador.setId(CREADOR_USUARIO);
        gasto.setUsuario(creador);
        when(preGastoService.findByIdAndSucursalId(7L, 3L)).thenReturn(gasto);
        when(service.save(any())).thenAnswer(i -> i.getArgument(0));
        when(usuarioService.findById(anyLong())).thenAnswer(i -> {
            Usuario u = new Usuario();
            u.setId(i.getArgument(0));
            return Optional.of(u);
        });
    }

    /** Sesion con usuario {@code usuarioId}, de la persona {@code personaId}, con esos roles. */
    private void sesion(long usuarioId, long personaId, String... roles) {
        TesoreriaSecurityFalso seg = new TesoreriaSecurityFalso(usuarioId, roles);
        seg.currentUsuario().setPersona(persona(personaId));
        ReflectionTestUtils.setField(resolver, "seg", seg);
    }

    private static GastoRendicionInput input() {
        GastoRendicionInput in = new GastoRendicionInput();
        in.setPreGastoId(7L);
        in.setSucursalId(3L);
        in.setMontoTotal(new BigDecimal("120000"));
        return in;
    }

    private void pasa() {
        assertDoesNotThrow(() -> resolver.saveGastoRendicion(input()));
        verify(service).save(any());
        reset(service);
        when(service.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private void rechazado(GastoRendicionInput in) {
        assertThrows(GraphQLException.class, () -> resolver.saveGastoRendicion(in));
        verify(service, never()).save(any());
    }

    @Test
    void losInvolucradosRinden() {
        sesion(1L, RESPONSABLE);
        pasa();
        sesion(2L, DELEGADO);
        pasa();
        sesion(3L, RETIRANTE);
        pasa();
        sesion(CREADOR_USUARIO, 999L);
        pasa();
    }

    @Test
    void cajaYAdminRinden() {
        sesion(4L, 999L, "ANALISIS DE CAJA");
        pasa();
        sesion(5L, 998L, "ADMIN");
        pasa();
    }

    @Test
    void unAjenoSinRolSeRechaza() {
        sesion(6L, 997L, "VENTA TOUCH", "VER FUNCIONARIOS");
        rechazado(input());
    }

    @Test
    void soloGastosEntregados() {
        sesion(1L, RESPONSABLE);
        for (EstadoPreGasto e : EnumSet.complementOf(EnumSet.of(EstadoPreGasto.TRAMITE, EstadoPreGasto.PAGADO))) {
            gasto.setEstado(e);
            rechazado(input());
        }
        gasto.setEstado(EstadoPreGasto.PAGADO);
        pasa();
        gasto.setEstado(EstadoPreGasto.TRAMITE);
        pasa();
    }

    @Test
    void unaRendicionGuardadaNoSeReescribe_niPorAdmin() {
        sesion(5L, 998L, "ADMIN");
        GastoRendicionInput in = input();
        in.setId(40L);
        rechazado(in);
    }

    @Test
    void sinGastoOGastoInexistenteSeRechaza() {
        sesion(4L, 999L, "ANALISIS DE CAJA");
        GastoRendicionInput sinGasto = input();
        sinGasto.setPreGastoId(null);
        rechazado(sinGasto);
        GastoRendicionInput inexistente = input();
        inexistente.setPreGastoId(8L);
        rechazado(inexistente);
    }

    @Test
    void elUsuarioEsElDeLaSesion_noElDelInput() {
        sesion(1L, RESPONSABLE);
        GastoRendicionInput in = input();
        in.setUsuarioId(CREADOR_USUARIO);
        resolver.saveGastoRendicion(in);
        ArgumentCaptor<GastoRendicion> c = ArgumentCaptor.forClass(GastoRendicion.class);
        verify(service).save(c.capture());
        assertEquals(1L, c.getValue().getUsuario().getId());
    }

    private static Persona persona(long id) {
        Persona p = new Persona();
        p.setId(id);
        return p;
    }
}
