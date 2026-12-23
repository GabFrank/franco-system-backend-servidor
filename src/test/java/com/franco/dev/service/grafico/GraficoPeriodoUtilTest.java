package com.franco.dev.service.grafico;

import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GraficoPeriodoUtilTest {

    private static PeriodoGraficoInput periodo(String etiqueta, String inicio, String fin) {
        PeriodoGraficoInput p = new PeriodoGraficoInput();
        p.setEtiqueta(etiqueta);
        p.setInicio(inicio);
        p.setFin(fin);
        return p;
    }

    @Test
    void quitaElMismoRangoRepetidoYConservaElOrden() {
        // Lo que mandaba el desktop con rango de días y 2025 + 2026 seleccionados.
        List<PeriodoGraficoInput> periodos = Arrays.asList(
                periodo("a", "2026-12-17 00:00:00", "2026-12-21 23:59:59"),
                periodo("b", "2026-12-17 00:00:00", "2026-12-21 23:59:59"));

        List<PeriodoGraficoInput> unicos = GraficoPeriodoUtil.sinPeriodosRepetidos(periodos);

        assertEquals(1, unicos.size());
        assertEquals("a", unicos.get(0).getEtiqueta());
    }

    @Test
    void dejaPasarRangosDistintos() {
        List<PeriodoGraficoInput> periodos = Arrays.asList(
                periodo("2025", "2025-12-17 00:00:00", "2025-12-21 23:59:59"),
                periodo("2026", "2026-12-17 00:00:00", "2026-12-21 23:59:59"));

        List<PeriodoGraficoInput> unicos = GraficoPeriodoUtil.sinPeriodosRepetidos(periodos);

        assertEquals(2, unicos.size());
        assertEquals(2025, GraficoPeriodoUtil.extraerAnho(unicos.get(0).getInicio()));
        assertEquals(2026, GraficoPeriodoUtil.extraerAnho(unicos.get(1).getInicio()));
    }
}
