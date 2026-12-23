package com.franco.dev.repository.financiero;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Los graficos de gastos no pueden volver a sumar solo guaranies. En CI no hay base: esto fija la
 * regla en el texto de las cuatro consultas; los montos los prueba {@link GastosEnGsQueriesIT}.
 */
class GastosEnGsSqlTest {

    @ParameterizedTest
    @ValueSource(strings = {"gastosPorCategoria", "gastosPorCategoriaSinSucursal", "gastosPorMes", "gastosPorMesSinSucursal"})
    void suma_las_tres_monedas_a_la_cotizacion_del_gasto(String metodo) {
        Method m = Arrays.stream(GastoRepository.class.getMethods())
                .filter(x -> x.getName().equals(metodo)).findFirst()
                .orElseThrow(() -> new AssertionError("no existe " + metodo));
        String sql = m.getAnnotation(Query.class).value().replaceAll("\\s+", " ");

        for (String columna : new String[]{"retiro_gs", "vuelto_gs", "retiro_rs", "vuelto_rs", "retiro_ds", "vuelto_ds"}) {
            assertTrue(sql.contains("g." + columna), metodo + " ignora " + columna);
        }
        assertTrue(sql.contains("c.creado_en <= g.creado_en"), "la cotizacion vigente al crear el gasto, no la de hoy");
        assertTrue(sql.contains("c.activo IS NOT FALSE AND c.valor_en_gs > 0"), "mismo filtro que findVigenteDelComercio");
    }
}
