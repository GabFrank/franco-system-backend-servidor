package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.GrupoConvenio;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** #735: limite y tope efectivos. Credito NULL hereda el limite del grupo principal; 0 sigue bloqueando. */
class ReglasConvenioServiceTest {

    private ClienteGrupoConvenioService grupos;
    private ReglasConvenioService reglas;
    private Cliente cliente;

    @BeforeEach
    void setUp() {
        grupos = mock(ClienteGrupoConvenioService.class);
        reglas = new ReglasConvenioService(grupos);
        cliente = new Cliente();
        cliente.setId(5L);
    }

    private void principal(String tope, String limite) {
        GrupoConvenio g = new GrupoConvenio();
        g.setActivo(true);
        g.setDescuentoTopePorcentaje(tope == null ? null : new BigDecimal(tope));
        g.setLimiteCredito(limite == null ? null : new BigDecimal(limite));
        when(grupos.principalActivo(5L)).thenReturn(Optional.of(g));
    }

    @Test
    void creditoPropioGanaAlDelGrupo() {
        cliente.setCredito(300000f);
        principal(null, "500000");
        assertEquals(300000d, reglas.limiteEfectivo(cliente));
    }

    @Test
    void creditoNullHeredaElDelGrupo() {
        principal(null, "500000");
        assertEquals(500000d, reglas.limiteEfectivo(cliente));
    }

    @Test
    void creditoCeroBloqueaAunqueElGrupoTengaLimite() {
        cliente.setCredito(0f);
        principal(null, "500000");
        assertEquals(0d, reglas.limiteEfectivo(cliente));
    }

    @Test
    void creditoNullSinGrupoActivoEsCero() {
        when(grupos.principalActivo(5L)).thenReturn(Optional.empty());
        assertEquals(0d, reglas.limiteEfectivo(cliente));
    }

    @Test
    void limiteConCreditoPropuesto() {
        cliente.setCredito(0f);
        principal(null, "500000");
        assertEquals(500000d, reglas.limiteEfectivo(cliente, null));
        assertEquals(100d, reglas.limiteEfectivo(cliente, 100f));
    }

    @Test
    void topeDelGrupoGanaAlDelCliente() {
        cliente.setDescuentoTopePorcentaje(new BigDecimal("10"));
        principal("30", null);
        assertEquals(0, new BigDecimal("30").compareTo(reglas.topeEfectivo(cliente)));
    }

    @Test
    void grupoSinTopeDejaElDelCliente() {
        cliente.setDescuentoTopePorcentaje(new BigDecimal("10"));
        principal(null, "500000");
        assertEquals(0, new BigDecimal("10").compareTo(reglas.topeEfectivo(cliente)));
        assertFalse(reglas.grupoConTope(cliente).isPresent());
    }

    @Test
    void grupoConTopeSeExpone() {
        principal("30", null);
        assertTrue(reglas.grupoConTope(cliente).isPresent());
    }

    @Test
    void topeNullUsaElDelGrupo() {
        principal("30", null);
        assertEquals(0, new BigDecimal("30").compareTo(reglas.topeEfectivo(cliente)));
    }

    @Test
    void sinGrupoActivoNiTopePropioEsNull() {
        when(grupos.principalActivo(5L)).thenReturn(Optional.empty());
        assertNull(reglas.topeEfectivo(cliente));
    }
}
