package com.franco.dev.service.operaciones;

import com.franco.dev.domain.operaciones.dto.LucroPorFuncionarioDto;
import com.franco.dev.repository.operaciones.VentaItemRepository;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaTest;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** #745: lucro por funcionario en otra moneda que la de la empresa. */
class LucroPorFuncionarioEnMonedaTest {

    private static final String INICIO = "2026-12-01T07:00:00";
    private static final String FIN = "2026-12-14T06:59:00";
    private static final LocalDateTime DESDE = LocalDateTime.of(2026, 12, 2, 0, 0);

    private VentaItemRepository repository;
    private VentaService service;
    private MonedaDeSalida salida;

    @BeforeEach
    void setUp() {
        repository = mock(VentaItemRepository.class);
        service = mock(VentaService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service, "ventaItemRepository", repository);
        salida = new MonedaDeSalida(MonedaDeSalidaTest.dolar(), DESDE, new BigDecimal("7650"));
    }

    private void filas(Object[]... filas) {
        when(repository.findLucroPorFuncionarioEnMoneda(any(), any(), any(), anyList(), any(), any(), anyList(),
                anyList(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(Arrays.asList(filas));
    }

    @Test
    void usaLaConsultaEnMonedaConLosDatosDelCosteo() {
        filas(new Object[]{7L, "ANA", new BigDecimal("6.104"), new BigDecimal("10"), new BigDecimal("10.5"),
                new BigDecimal("0.333"), new BigDecimal("0.125"), 0L});

        List<LucroPorFuncionarioDto> r = service.findLucroPorFuncionarios(INICIO, FIN,
                Collections.singletonList(null), null, null, null, null, salida);

        verify(repository, never()).findLucroPorFuncionarioNative(anyList(), any(), any(), anyList(), anyList(),
                any(), any(), anyBoolean(), anyBoolean(), anyBoolean());
        verify(repository).findLucroPorFuncionarioEnMoneda(eq(3L), eq(DESDE), eq(new BigDecimal("7650")),
                eq(Collections.singletonList(-1L)), any(), any(), anyList(), anyList(), isNull(), isNull(),
                eq(false), eq(false), eq(false));
        LucroPorFuncionarioDto ana = r.get(0);
        assertEquals(0.33, ana.getTotalDescuento(), 1e-12);
        assertEquals(0.13, ana.getTotalAumento(), 1e-12, "HALF_UP a 2 decimales");
        assertEquals(4.2, ana.getLucro(), 1e-12, "10,5 - 6,104 - 0,33 + 0,13 = 4,196");
    }

    @Test
    void sumaLasVentasSinCotizacionDeTodosLosFuncionariosYAvisa() {
        filas(new Object[]{7L, "ANA", 1.0, 1.0, 2.0, 0.0, 0.0, 1L},
                new Object[]{9L, "LUIS", 1.0, 1.0, 2.0, 0.0, 0.0, 2L});

        GraphQLException e = assertThrows(GraphQLException.class, () -> service.findLucroPorFuncionarios(INICIO,
                FIN, null, null, null, null, null, salida));
        assertTrue(e.getMessage().startsWith("3 ventas"), e.getMessage());
    }

    @Test
    void sinMonedaDeSalidaEsLaConsultaDeSiempre() {
        when(repository.findLucroPorFuncionarioNative(anyList(), any(), any(), anyList(), anyList(), any(), any(),
                anyBoolean(), anyBoolean(), anyBoolean()))
                .thenReturn(Collections.singletonList(new Object[]{7L, "ANA", 600.0, 10.0, 1000.0, 50.4, 0.0}));

        List<LucroPorFuncionarioDto> r = service.findLucroPorFuncionarios(INICIO, FIN, null, null, null, null,
                null, null);

        verify(repository, never()).findLucroPorFuncionarioEnMoneda(any(), any(), any(), anyList(), any(), any(),
                anyList(), anyList(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean());
        assertEquals(50.0, r.get(0).getTotalDescuento(), 1e-12, "en Gs, a enteros como siempre");
        assertEquals(350.0, r.get(0).getLucro(), 1e-12);
    }
}
