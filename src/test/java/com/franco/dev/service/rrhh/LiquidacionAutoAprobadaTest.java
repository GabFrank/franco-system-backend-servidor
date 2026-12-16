package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.LiquidacionSueldo;
import com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado;
import com.franco.dev.repository.rrhh.LiquidacionSueldoRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Aprobación automática del día 1 y marca «Revisado» (decisión de Gabriel, 16/12/2026). */
class LiquidacionAutoAprobadaTest {

    @Mock private LiquidacionSueldoRepository repository;
    @InjectMocks private LiquidacionSueldoService service;
    private AutoCloseable mocks;

    private final String cerrado = YearMonth.now(ZoneId.of("America/Asuncion")).minusMonths(1).toString();

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    private static Map<String, Object> fila(long id, boolean nuevo) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("nuevo", nuevo);
        return m;
    }

    @Test
    void el_dia_1_genera_las_que_faltan_rearma_las_viejas_y_aprueba_todas() {
        LiquidacionSueldoService liq = mock(LiquidacionSueldoService.class);
        JdbcTemplate jdbc = jdbc(Arrays.asList(7L, 8L), Arrays.asList(fila(100, false), fila(101, true), fila(102, true)));
        when(liq.generarLote(Arrays.asList(7L, 8L), cerrado, null)).thenReturn(2);

        LiquidacionAutoScheduler.Resultado r = new LiquidacionAutoScheduler(true, liq, jdbc).ejecutar(cerrado);

        assertEquals(2, r.generadas);
        assertEquals(1, r.rearmadas);
        assertEquals(3, r.aprobadas);
        verify(liq).rearmarConvenioDe(100L);
        verify(liq, never()).rearmarConvenioDe(101L);
        verify(liq).aprobarAutomatica(100L);
        verify(liq).aprobarAutomatica(101L);
        verify(liq).aprobarAutomatica(102L);
    }

    @Test
    void la_que_falla_queda_en_borrador_y_no_frena_a_las_demas() {
        LiquidacionSueldoService liq = mock(LiquidacionSueldoService.class);
        JdbcTemplate jdbc = jdbc(Collections.emptyList(), Arrays.asList(fila(1, true), fila(2, true)));
        doThrow(new GraphQLException("neto negativo")).when(liq).aprobarAutomatica(1L);

        LiquidacionAutoScheduler.Resultado r = new LiquidacionAutoScheduler(true, liq, jdbc).ejecutar(cerrado);

        assertEquals(1, r.aprobadas);
        assertEquals(1, r.sinAprobar.size());
        assertTrue(r.sinAprobar.get(0).startsWith("1:"));
        verify(liq).aprobarAutomatica(2L);
    }

    @Test
    void no_corre_apagada_ni_con_el_mes_abierto() {
        LiquidacionSueldoService liq = mock(LiquidacionSueldoService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        assertThrows(GraphQLException.class, () -> new LiquidacionAutoScheduler(false, liq, jdbc).ejecutar(cerrado));
        String enCurso = YearMonth.now(ZoneId.of("America/Asuncion")).toString();
        assertThrows(GraphQLException.class, () -> new LiquidacionAutoScheduler(true, liq, jdbc).ejecutar(enCurso));
        assertThrows(GraphQLException.class, () -> new LiquidacionAutoScheduler(true, liq, jdbc).ejecutar("2099-01"));
        verify(liq, never()).aprobarAutomatica(anyLong());
    }

    @Test
    void sin_marca_de_revisado_no_se_paga() {
        LiquidacionSueldo l = new LiquidacionSueldo();
        l.setId(5L);
        // Aprobada a mano: se paga como hoy, sin marca (el desktop viejo no la tiene).
        LiquidacionSueldoService.exigirRevisada(l);
        l.setAprobacionAutomatica(true);
        assertThrows(GraphQLException.class, () -> LiquidacionSueldoService.exigirRevisada(l));
        l.setRevisadoEn(java.time.LocalDateTime.now());
        LiquidacionSueldoService.exigirRevisada(l);
    }

    @Test
    void pagar_sin_revisado_falla_antes_de_mover_plata() {
        LiquidacionSueldo l = new LiquidacionSueldo();
        l.setId(6L);
        l.setEstado(LiquidacionSueldoEstado.APROBADA);
        l.setAprobacionAutomatica(true);
        l.setTotalNeto(BigDecimal.TEN);
        when(repository.findById(6L)).thenReturn(Optional.of(l));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.pagar(6L, 1L));
        assertTrue(e.getMessage().contains("revisada"));
    }

    @Test
    void marcar_solo_en_aprobada_y_queda_quien() {
        LiquidacionSueldo l = new LiquidacionSueldo();
        l.setId(9L);
        l.setEstado(LiquidacionSueldoEstado.BORRADOR);
        when(repository.findById(9L)).thenReturn(Optional.of(l));
        assertThrows(GraphQLException.class, () -> service.marcarRevisada(9L, new Usuario()));

        l.setEstado(LiquidacionSueldoEstado.APROBADA);
        Usuario u = new Usuario();
        service.marcarRevisada(9L, u);
        assertNotNull(l.getRevisadoEn());
        assertEquals(u, l.getRevisadoPor());

        service.desmarcarRevisada(9L);
        assertNull(l.getRevisadoEn());
    }

    @Test
    void volver_a_borrador_borra_la_marca() {
        LiquidacionSueldo l = new LiquidacionSueldo();
        l.setId(10L);
        l.setEstado(LiquidacionSueldoEstado.APROBADA);
        l.setRevisadoEn(java.time.LocalDateTime.now());
        l.setRevisadoPor(new Usuario());
        when(repository.findById(10L)).thenReturn(Optional.of(l));
        l.setAprobacionAutomatica(true);
        service.volverBorrador(10L);
        assertEquals(Boolean.FALSE, l.getAprobacionAutomatica());
        assertNull(l.getRevisadoEn());
        assertNull(l.getRevisadoPor());
    }

    @Test
    void aprobar_automatica_queda_marcada_y_la_manual_no() {
        LiquidacionSueldo a = new LiquidacionSueldo();
        a.setId(12L);
        a.setEstado(LiquidacionSueldoEstado.BORRADOR);
        a.setTotalNeto(BigDecimal.TEN);
        when(repository.findById(12L)).thenReturn(Optional.of(a));
        service.aprobarAutomatica(12L);
        assertEquals(LiquidacionSueldoEstado.APROBADA, a.getEstado());
        assertEquals(Boolean.TRUE, a.getAprobacionAutomatica());
        assertNull(a.getAprobadoPor());

        LiquidacionSueldo m = new LiquidacionSueldo();
        m.setId(13L);
        m.setEstado(LiquidacionSueldoEstado.BORRADOR);
        m.setTotalNeto(BigDecimal.TEN);
        when(repository.findById(13L)).thenReturn(Optional.of(m));
        service.aprobar(13L, null);
        assertEquals(Boolean.FALSE, m.getAprobacionAutomatica());
    }

    @Test
    void anular_borra_la_marca() {
        LiquidacionSueldo l = new LiquidacionSueldo();
        l.setId(11L);
        l.setEstado(LiquidacionSueldoEstado.APROBADA);
        l.setRevisadoEn(java.time.LocalDateTime.now());
        l.setRevisadoPor(new Usuario());
        when(repository.findById(11L)).thenReturn(Optional.of(l));
        service.anular(11L);
        assertEquals(LiquidacionSueldoEstado.ANULADA, l.getEstado());
        assertNull(l.getRevisadoEn());
        assertNull(l.getRevisadoPor());
    }

    /** JdbcTemplate falso:la consulta de funcionarios sin liquidación y la de borradores del período. */
    private static JdbcTemplate jdbc(List<Long> sinLiquidacion, List<Map<String, Object>> borradores) {
        return mock(JdbcTemplate.class, inv -> {
            if (!"queryForList".equals(inv.getMethod().getName())) return null;
            String sql = inv.getArgument(0);
            return sql.contains("personas.funcionario") ? sinLiquidacion : borradores;
        });
    }
}
