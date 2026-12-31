package com.franco.dev.service.administrativo;

import com.franco.dev.domain.administrativo.EstadoMarcacionUsuario;
import com.franco.dev.domain.administrativo.Jornada;
import com.franco.dev.domain.administrativo.Marcacion;
import com.franco.dev.domain.administrativo.enums.AccionMarcacionPendiente;
import com.franco.dev.domain.administrativo.enums.EstadoJornada;
import com.franco.dev.domain.administrativo.enums.Turno;
import com.franco.dev.service.administrativo.helper.JornadaMarcacionRules;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * El id de la jornada se numera por sucursal: la de ayer en una sucursal grande puede tener un id
 * mucho mayor que la de hoy en una chica. La app ofrecia de nuevo la entrada ya marcada.
 */
class JornadaRelevanteEntreSucursalesTest {

    private static final LocalDate AYER = LocalDate.of(2026, 12, 30);
    private static final LocalDate HOY = AYER.plusDays(1);

    private final JornadaMarcacionRules rules = new JornadaMarcacionRules(mock(JornadaService.class));

    private Jornada jornada(long id, long sucursalId, LocalDateTime entrada, Turno turno, EstadoJornada estado) {
        Marcacion marcacion = new Marcacion();
        marcacion.setFechaEntrada(entrada);
        Jornada j = new Jornada();
        j.setId(id);
        j.setSucursalId(sucursalId);
        j.setFecha(entrada.toLocalDate());
        j.setTurno(turno);
        j.setEstado(estado);
        j.setMarcacionEntrada(marcacion);
        return j;
    }

    @Test
    void ayerSinSalidaEnOtraSucursalConIdMayor_ofreceLaSalidaDeHoy() {
        Jornada ayer = jornada(4337L, 13L, AYER.atTime(7, 50), Turno.DIA, EstadoJornada.INCOMPLETO);
        Jornada hoy = jornada(37L, 14L, HOY.atTime(8, 19), Turno.DIA, EstadoJornada.INCOMPLETO);

        EstadoMarcacionUsuario estado = rules.construirEstado(Arrays.asList(ayer, hoy), HOY, HOY.atTime(8, 20));

        assertSame(hoy, estado.getJornadaRelevante());
        assertEquals(AccionMarcacionPendiente.SALIDA, estado.getAccionPendiente());
        assertFalse(estado.isPuedeMarcarEntrada());
    }

    @Test
    void dosCerradasElMismoDia_laRelevanteEsLaDeEntradaMasTarde() {
        Jornada manana = jornada(4337L, 13L, HOY.atTime(8, 0), Turno.DIA, EstadoJornada.NORMAL);
        Jornada tarde = jornada(37L, 14L, HOY.atTime(14, 0), Turno.DIA, EstadoJornada.NORMAL);

        assertSame(tarde, rules.seleccionarJornadaRelevante(Arrays.asList(tarde, manana), HOY));
    }

    @Test
    void laNocturnaAbiertaSigueTeniendoPrioridad() {
        Jornada noche = jornada(37L, 14L, AYER.atTime(17, 0), Turno.NOCHE, EstadoJornada.INCOMPLETO);
        Jornada dia = jornada(4337L, 13L, HOY.atTime(0, 30), Turno.DIA, EstadoJornada.INCOMPLETO);

        assertSame(noche, rules.seleccionarJornadaRelevante(Arrays.asList(dia, noche), HOY));
    }

    @Test
    void ayerVencidaSinSalidaYHoyCerrada_laRelevanteEsLaDeHoy() {
        Jornada ayer = jornada(4337L, 13L, AYER.atTime(7, 50), Turno.DIA, EstadoJornada.INCOMPLETO);
        Jornada hoy = jornada(37L, 14L, HOY.atTime(8, 19), Turno.DIA, EstadoJornada.NORMAL);

        EstadoMarcacionUsuario estado = rules.construirEstado(Arrays.asList(ayer, hoy), HOY, HOY.atTime(17, 5));

        assertSame(hoy, estado.getJornadaRelevante());
        assertEquals(AccionMarcacionPendiente.ENTRADA, estado.getAccionPendiente());
    }

    @Test
    void lasJornadasSinEntradaNoRompenElOrden() {
        Jornada sinMarcacion = jornada(4337L, 13L, HOY.atTime(8, 0), Turno.DIA, EstadoJornada.NORMAL);
        sinMarcacion.setMarcacionEntrada(null);
        Jornada sinFecha = jornada(4339L, 13L, HOY.atTime(8, 0), Turno.DIA, EstadoJornada.NORMAL);
        sinFecha.getMarcacionEntrada().setFechaEntrada(null);
        Jornada conEntrada = jornada(37L, 14L, HOY.atTime(8, 19), Turno.DIA, EstadoJornada.NORMAL);

        assertSame(conEntrada, rules.seleccionarJornadaRelevante(
                Arrays.asList(sinMarcacion, conEntrada, sinFecha), HOY));
    }

    @Test
    void dosNocturnasAbiertas_ganaLaMasNueva() {
        Jornada vieja = jornada(4337L, 13L, AYER.minusDays(1).atTime(17, 0), Turno.NOCHE, EstadoJornada.INCOMPLETO);
        Jornada nueva = jornada(37L, 14L, AYER.atTime(17, 0), Turno.NOCHE, EstadoJornada.INCOMPLETO);

        assertSame(nueva, rules.seleccionarJornadaRelevante(Arrays.asList(nueva, vieja), HOY));
    }
}
