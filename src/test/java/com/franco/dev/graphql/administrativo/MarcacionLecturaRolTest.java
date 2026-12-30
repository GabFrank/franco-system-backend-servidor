package com.franco.dev.graphql.administrativo;

import com.franco.dev.domain.administrativo.Jornada;
import com.franco.dev.domain.administrativo.enums.Turno;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.administrativo.JornadaService;
import com.franco.dev.service.administrativo.MarcacionService;
import com.franco.dev.service.impresion.ImpresionService;
import com.franco.dev.service.rrhh.RrhhSecurityFalso;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import graphql.GraphQLException;
import graphql.GraphqlErrorException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * #714: la lista de marcaciones, las jornadas y el PDF piden un rol RRHH (o ADMIN). Las propias se leen sin rol, y
 * «Marcar horario» (PC compartida) puede leer las recientes de cualquiera. Marcar no cambia: ver MarcacionRolTest.
 */
class MarcacionLecturaRolTest {

    private static final long YO = 40L;
    private static final long OTRO = 41L;

    private MarcacionService marcaciones;
    private JornadaService jornadas;
    private ImpresionService impresion;
    private MarcacionGraphQL marcacionGraphQL;
    private JornadaGraphQL jornadaGraphQL;

    @BeforeEach
    void setUp() {
        marcaciones = mock(MarcacionService.class);
        jornadas = mock(JornadaService.class);
        impresion = mock(ImpresionService.class);
        marcacionGraphQL = new MarcacionGraphQL();
        ReflectionTestUtils.setField(marcacionGraphQL, "service", marcaciones);
        ReflectionTestUtils.setField(marcacionGraphQL, "jornadaService", jornadas);
        ReflectionTestUtils.setField(marcacionGraphQL, "impresionService", impresion);
        jornadaGraphQL = new JornadaGraphQL();
        ReflectionTestUtils.setField(jornadaGraphQL, "service", jornadas);
    }

    private RrhhSecurityFalso sesion(String... roles) {
        RrhhSecurityFalso seg = new RrhhSecurityFalso(roles).comoUsuario(YO);
        ReflectionTestUtils.setField(marcacionGraphQL, "seg", seg);
        ReflectionTestUtils.setField(jornadaGraphQL, "seg", seg);
        return seg;
    }

    private static String hace(int dias) {
        return LocalDate.now().minusDays(dias) + "T00:00:00";
    }

    // ---- lista de horarios (desktop) y jornadas

    @Test
    void sinRolElHistorialDeTodosSeRechaza() {
        sesion("VER FUNCIONARIOS");
        assertThrows(GraphQLException.class,
                () -> jornadaGraphQL.jornadasHistorial(null, hace(7), hace(0), null, null, null, 0, 15));
        verifyNoInteractions(jornadas);
    }

    @Test
    void sinRolElHistorialDeOtroSeRechaza() {
        sesion();
        assertThrows(GraphQLException.class,
                () -> jornadaGraphQL.jornadasHistorial(OTRO, hace(7), hace(0), null, null, null, 0, 15));
        verifyNoInteractions(jornadas);
    }

    @Test
    void sinRolElHistorialPropioSeLee() {
        sesion();
        jornadaGraphQL.jornadasHistorial(YO, hace(7), hace(0), null, null, null, 0, 15);
        verify(jornadas).findHistorial(eq(YO), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void cualquierRolRrhhLeeElHistorialDeTodos() {
        for (String rol : RrhhSecurityService.TODOS) {
            sesion(rol);
            assertDoesNotThrow(() -> jornadaGraphQL.jornadasHistorial(null, hace(7), hace(0), null, null, null, 0, 15),
                    rol);
        }
        sesion(RrhhSecurityService.ADMIN);
        assertDoesNotThrow(() -> jornadaGraphQL.jornadasHistorial(null, hace(7), hace(0), null, null, null, 0, 15));
    }

    @Test
    void rrhhSucursalNoAbreLaListaGeneral() {
        sesion(RrhhSecurityService.SUCURSAL);
        assertThrows(GraphQLException.class,
                () -> jornadaGraphQL.jornadasHistorial(null, hace(7), hace(0), null, null, null, 0, 15));
    }

    @Test
    void jornadasYJornadasPorUsuarioPidenRolSalvoLasPropias() {
        sesion();
        assertThrows(GraphQLException.class, () -> jornadaGraphQL.jornadas(hace(7), hace(0), 0, 10));
        assertThrows(GraphQLException.class, () -> jornadaGraphQL.jornadasPorUsuario(OTRO, null, null));
        assertDoesNotThrow(() -> jornadaGraphQL.jornadasPorUsuario(YO, null, null));
        sesion(RrhhSecurityService.VER);
        assertDoesNotThrow(() -> jornadaGraphQL.jornadas(hace(7), hace(0), 0, 10));
        assertDoesNotThrow(() -> jornadaGraphQL.jornadasPorUsuario(OTRO, null, null));
    }

    @Test
    void unaJornadaAjenaPideRol() {
        Usuario otro = new Usuario();
        otro.setId(OTRO);
        Jornada j = new Jornada();
        j.setUsuario(otro);
        when(jornadas.findById(any())).thenReturn(java.util.Optional.of(j));
        sesion();
        assertThrows(GraphQLException.class, () -> jornadaGraphQL.jornada(1L, 13L));
        sesion(RrhhSecurityService.VER);
        assertTrue(jornadaGraphQL.jornada(1L, 13L).isPresent());
    }

    @Test
    void elEstadoDeMarcacionSigueAbierto() {
        ReflectionTestUtils.setField(jornadaGraphQL, "estadoMarcacionService",
                mock(com.franco.dev.service.administrativo.EstadoMarcacionService.class));
        sesion();
        assertDoesNotThrow(() -> jornadaGraphQL.estadoMarcacionUsuario(OTRO));
    }

    // ---- consultas de marcaciones

    @Test
    void marcacionesDeTodosPidenRol() {
        sesion();
        assertThrows(GraphQLException.class, () -> marcacionGraphQL.marcaciones(hace(7), hace(0), 0, 10));
        sesion(RrhhSecurityService.VER);
        assertDoesNotThrow(() -> marcacionGraphQL.marcaciones(hace(7), hace(0), 0, 10));
    }

    @Test
    void marcarHorarioLeeLasRecientesDeOtroSinRol() {
        sesion();
        // lo que manda el desktop: inicio de ayer y fin de hoy, en UTC
        String inicio = LocalDate.now().minusDays(1) + "T03:00:00.000Z";
        String fin = LocalDate.now() + "T02:59:59.000Z";
        marcacionGraphQL.marcacionesPorUsuario(OTRO, inicio, fin, 0, 100);
        verify(marcaciones).findByUsuarioIdAndFechaRange(OTRO, inicio, fin, 0, 100);
    }

    @Test
    void sinRolLasViejasOSinFechasDeOtroSeRechazan() {
        sesion();
        assertThrows(GraphQLException.class, () -> marcacionGraphQL.marcacionesPorUsuario(OTRO, null, null, 0, 10));
        assertThrows(GraphQLException.class,
                () -> marcacionGraphQL.marcacionesPorUsuario(OTRO, hace(30), hace(0), 0, 10));
        assertThrows(GraphQLException.class,
                () -> marcacionGraphQL.marcacionesPorUsuario(OTRO, "basura", hace(0), 0, 10));
        verifyNoInteractions(marcaciones);
    }

    @Test
    void lasPropiasYConRolSinLimite() {
        sesion();
        assertDoesNotThrow(() -> marcacionGraphQL.marcacionesPorUsuario(YO, null, null, 0, 10));
        sesion(RrhhSecurityService.GESTIONAR);
        assertDoesNotThrow(() -> marcacionGraphQL.marcacionesPorUsuario(OTRO, hace(300), hace(0), 0, 10));
    }

    // ---- PDF

    @Test
    void elPdfPideRol() {
        sesion("VER PERSONAS");
        assertThrows(GraphQLException.class,
                () -> marcacionGraphQL.imprimirReporteMarcaciones(null, hace(7), hace(0), YO, null, null, null));
        verifyNoInteractions(jornadas, impresion);
    }

    @Test
    void elPdfPideFechasYUnRangoAcotado() {
        sesion(RrhhSecurityService.VER);
        assertThrows(GraphqlErrorException.class,
                () -> marcacionGraphQL.imprimirReporteMarcaciones(null, null, null, YO, null, null, null));
        assertThrows(GraphqlErrorException.class,
                () -> marcacionGraphQL.imprimirReporteMarcaciones(OTRO, null, null, YO, null, null, null));
        assertThrows(GraphqlErrorException.class,
                () -> marcacionGraphQL.imprimirReporteMarcaciones(null, hace(0), hace(7), YO, null, null, null));
        assertThrows(GraphqlErrorException.class,
                () -> marcacionGraphQL.imprimirReporteMarcaciones(null, hace(400), hace(0), YO, null, null, null));
        verifyNoInteractions(jornadas, impresion);
    }

    @Test
    void elResponsableDelPdfEsLaSesionNoElDelCliente() {
        RrhhSecurityFalso seg = sesion(RrhhSecurityService.VER);
        when(jornadas.findTodasDelHistorial(any(), any(), any(), any(), any(), any())).thenReturn(Collections.emptyList());
        String inicio = LocalDate.now().minusDays(7).toString();
        String fin = LocalDate.now().toString();
        marcacionGraphQL.imprimirReporteMarcaciones(null, inicio, fin, 999L, null, null, null);
        verify(impresion).imprimirMarcaciones(anyList(), eq(inicio), eq(fin), same(seg.currentUsuario()));
    }

    @Test
    void elPdfDeUnFuncionarioFiltraPorEl() {
        sesion(RrhhSecurityService.VER);
        String inicio = LocalDate.now().minusDays(7).toString();
        String fin = LocalDate.now().toString();
        marcacionGraphQL.imprimirReporteMarcaciones(OTRO, inicio, fin, null, null, null, null);
        verify(jornadas).findTodasDelHistorial(OTRO, inicio, fin, null, null, null);
    }

    /** #802: el PDF salia con todos los turnos y sucursales aunque la lista estuviera filtrada. */
    @Test
    void elPdfImprimeLoQueMuestraLaListaConTurnoYSucursales() {
        RrhhSecurityFalso seg = sesion(RrhhSecurityService.VER);
        String inicio = LocalDate.now().minusDays(7).toString();
        String fin = LocalDate.now().toString();
        List<Jornada> filtradas = Collections.singletonList(new Jornada());
        when(jornadas.findTodasDelHistorial(OTRO, inicio, fin, Turno.NOCHE, 13L, 1L)).thenReturn(filtradas);
        marcacionGraphQL.imprimirReporteMarcaciones(OTRO, inicio, fin, null, Turno.NOCHE, 13L, 1L);
        verify(impresion).imprimirMarcaciones(same(filtradas), eq(inicio), eq(fin), same(seg.currentUsuario()));
    }
}
