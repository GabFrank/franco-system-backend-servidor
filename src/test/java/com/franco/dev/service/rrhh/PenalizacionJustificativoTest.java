package com.franco.dev.service.rrhh;

import com.franco.dev.domain.administrativo.Jornada;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.Justificativo;
import com.franco.dev.domain.rrhh.TipoJustificativo;
import com.franco.dev.repository.rrhh.PenalizacionRepository;
import com.franco.dev.service.administrativo.JornadaService;
import com.franco.dev.service.personas.FuncionarioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** El justificativo que RRHH carga en el desktop lleva fecha y no jornada: tambien frena la penalizacion automatica. */
class PenalizacionJustificativoTest {

    private static final LocalDate DIA = LocalDate.of(2026, 12, 18);

    private final PenalizacionRepository penalizaciones = mock(PenalizacionRepository.class);
    private final JustificativoService justificativos = mock(JustificativoService.class);
    private PenalizacionService service;

    @BeforeEach
    void setUp() {
        Persona p = new Persona();
        p.setId(3L);
        Usuario u = new Usuario();
        u.setId(1L);
        u.setPersona(p);
        Funcionario f = new Funcionario();
        f.setId(7L);
        Jornada j = new Jornada();
        j.setId(10L);
        j.setSucursalId(1L);
        j.setUsuario(u);
        j.setMinutosLlegadaTardia(90L);

        JornadaService jornadas = mock(JornadaService.class);
        when(jornadas.findByFechaRange(DIA.toString(), DIA.toString())).thenReturn(Collections.singletonList(j));
        FuncionarioService funcionarios = mock(FuncionarioService.class);
        when(funcionarios.findByPersonaId(3L)).thenReturn(f);
        ConfiguracionRrhhService config = mock(ConfiguracionRrhhService.class);
        when(config.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        when(config.getNumber(anyString(), any())).thenReturn(BigDecimal.ONE);
        service = new PenalizacionService(penalizaciones, jornadas, funcionarios, justificativos, config, null);
    }

    private void justificarElDia(boolean evita) {
        TipoJustificativo t = new TipoJustificativo();
        t.setEvitaPenalizacion(evita);
        Justificativo x = new Justificativo();
        x.setTipo(t);
        when(justificativos.findByFuncionarioIdAndFecha(7L, DIA)).thenReturn(Collections.singletonList(x));
    }

    @Test
    void justificativoPorFechaEvitaLaPenalizacion() {
        justificarElDia(true);
        assertEquals(0, service.generarPenalizacionesAuto(DIA));
        verify(penalizaciones, never()).save(any());
    }

    @Test
    void unTipoQueNoLaEvitaPenalizaIgual() {
        justificarElDia(false);
        assertEquals(1, service.generarPenalizacionesAuto(DIA));
    }

    @Test
    void sinJustificativoPenaliza() {
        assertEquals(1, service.generarPenalizacionesAuto(DIA));
    }
}
