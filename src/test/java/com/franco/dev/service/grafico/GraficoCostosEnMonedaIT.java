package com.franco.dev.service.grafico;

import com.franco.dev.graphql.operaciones.dto.EvolucionCostoResponse;
import com.franco.dev.graphql.operaciones.dto.ProductoCostoPorPeriodo;
import com.franco.dev.graphql.operaciones.dto.RankingInflacionItem;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaService;
import com.franco.dev.service.operaciones.VentaItemService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Evolucion e inflacion de costos en US$ (#807) contra una base real. Se pide a mano, como
 * {@link GraficoVentasEnMonedaIT}:
 *
 *   ./mvnw test -Dit.graficosEnMoneda=true -Dtest=GraficoCostosEnMonedaIT \
 *       -Dspring.datasource.url=jdbc:postgresql://localhost:5551/una_base
 *
 * Se siembra en 2090, donde no hay datos reales; es transaccional y se revierte.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=none"
        })
@ActiveProfiles({"dev", "user-dev"})
@Transactional
@EnabledIfSystemProperty(named = "it.graficosEnMoneda", matches = "true")
class GraficoCostosEnMonedaIT {

    private static final long ID = 900000000L;
    private static final long REAL = 2L;
    private static final long DOLAR = 3L;
    private static final LocalDateTime DESDE = LocalDateTime.of(2090, 1, 1, 0, 0);
    private static final LocalDateTime HASTA = LocalDateTime.of(2090, 3, 1, 0, 0);

    @Autowired
    private VentaItemService service;
    @Autowired
    private MonedaDeSalidaService monedaDeSalidaService;
    @Autowired
    private EntityManager em;

    private MonedaDeSalida dolar;

    @BeforeEach
    void sembrar() {
        dolar = monedaDeSalidaService.resolver(DOLAR).orElseThrow(AssertionError::new);
        cambio(1, 5000, "2090-01-01");
        cambio(2, 8000, "2090-02-01");
        producto(1);
        producto(2);
    }

    private void sql(String sentencia) {
        em.createNativeQuery(sentencia).executeUpdate();
    }

    private void cambio(long n, double valor, String fecha) {
        sql("insert into financiero.cambio (id, moneda_id, valor_en_gs, activo, creado_en) values (" + (ID + n) + ", " +
                DOLAR + ", " + valor + ", true, timestamp '" + fecha + "')");
    }

    private void producto(long n) {
        sql("insert into productos.producto (id, descripcion) values (" + (ID + n) + ", 'COSTO IT " + n + "')");
    }

    /** Una fila sin costeo: el ultimo precio de compra, el costo medio en Gs, y la moneda y cotizacion de la nota. */
    private void costo(long n, long producto, String fecha, double precio, double medio, long moneda, double cotizacion) {
        sql("insert into productos.costo_por_producto (id, producto_id, ultimo_precio_compra, costo_medio, moneda_id, " +
                "cotizacion, creado_en) values (" + (ID + n) + ", " + (ID + producto) + ", " + precio + ", " + medio +
                ", " + moneda + ", " + cotizacion + ", timestamp '" + fecha + "')");
    }

    private void costeo(long n, long moneda, double precio) {
        sql("update productos.costo_por_producto set moneda_costeo_id = " + moneda +
                ", ultimo_precio_compra_costeo = " + precio + " where id = " + (ID + n));
    }

    private EvolucionCostoResponse evolucion(MonedaDeSalida salida) {
        return service.obtenerEvolucionCostoProducto(DESDE, HASTA, ID + 1, null, "mes", salida);
    }

    private double costoDeEnero() {
        return evolucion(dolar).getPeriodos().get(0).getCostoPromedio();
    }

    private List<RankingInflacionItem> ranking(String orden, MonedaDeSalida salida) {
        return service.obtenerRankingInflacionCosto(DESDE, HASTA, null, null, 20, orden, salida);
    }

    @Test
    void comprado_en_guaranies_va_a_la_cotizacion_de_su_fecha() {
        costo(1, 1, "2090-01-10", 10000, 10000, 1, 1);
        costo(2, 1, "2090-01-20", 20000, 10000, 1, 1);
        costo(3, 1, "2090-02-10", 12000, 10000, 1, 1);
        EvolucionCostoResponse r = evolucion(dolar);
        assertEquals(2, r.getPeriodos().size());
        ProductoCostoPorPeriodo enero = r.getPeriodos().get(0);
        assertEquals(3.0, enero.getCostoPromedio(), 1e-9);
        assertEquals(2.0, enero.getCostoMinimo(), 1e-9);
        assertEquals(4.0, enero.getCostoMaximo(), 1e-9);
        assertEquals(1.5, r.getPeriodos().get(1).getCostoPromedio(), 1e-9);
        assertEquals(3.0, r.getResumen().getCostoInicial(), 1e-9);
        assertEquals(1.5, r.getResumen().getCostoFinal(), 1e-9);
        assertEquals(-50.0, r.getResumen().getVariacionPorcentual(), 1e-9);
    }

    @Test
    void comprado_en_dolares_queda_al_precio_de_la_nota() {
        costo(1, 1, "2090-01-10", 60000, 60000, DOLAR, 6000);
        assertEquals(10.0, costoDeEnero(), 1e-9);
    }

    @Test
    void comprado_en_dolares_guardado_en_la_moneda_de_la_nota() {
        costo(1, 1, "2090-01-10", 10, 60000, DOLAR, 6000);
        assertEquals(10.0, costoDeEnero(), 1e-9);
    }

    @Test
    void comprado_en_reales_pasa_por_guaranies() {
        costo(1, 1, "2090-01-10", 25000, 25000, REAL, 1000);
        assertEquals(5.0, costoDeEnero(), 1e-9);
    }

    @Test
    void con_costeo_en_dolares_manda_el_costo_real_guardado() {
        costo(1, 1, "2090-01-10", 10000, 10000, 1, 1);
        costeo(1, DOLAR, 1.7234);
        assertEquals(1.7234, costoDeEnero(), 1e-9);
    }

    @Test
    void el_costeo_en_otra_moneda_no_se_usa() {
        costo(1, 1, "2090-01-10", 10000, 10000, 1, 1);
        costeo(1, 1, 10000);
        assertEquals(2.0, costoDeEnero(), 1e-9);
    }

    @Test
    void ranking_mide_la_variacion_en_dolares() {
        // En Gs sube 20 %; con el dolar de 5.000 a 8.000, en US$ baja 25 %
        costo(1, 1, "2090-01-10", 10000, 10000, 1, 1);
        costo(2, 1, "2090-02-10", 12000, 10000, 1, 1);
        // Comprado en US$: de 10 a 11
        costo(3, 2, "2090-01-10", 50000, 50000, DOLAR, 5000);
        costo(4, 2, "2090-02-10", 88000, 80000, DOLAR, 8000);
        List<RankingInflacionItem> suba = ranking("suba", dolar);
        assertEquals(2, suba.size());
        assertEquals("COSTO IT 2", suba.get(0).getDescripcion());
        assertEquals(10.0, suba.get(0).getCostoInicial(), 1e-9);
        assertEquals(11.0, suba.get(0).getCostoFinal(), 1e-9);
        assertEquals(10.0, suba.get(0).getVariacionPorcentual(), 1e-6);
        assertEquals(-25.0, suba.get(1).getVariacionPorcentual(), 1e-6);
        assertEquals("COSTO IT 1", ranking("baja", dolar).get(0).getDescripcion());
    }

    @Test
    void sin_cotizacion_corta_salvo_lo_que_ya_esta_en_dolares() {
        sql("update financiero.cambio set activo = false where moneda_id = " + DOLAR);
        costo(1, 1, "2090-01-10", 60000, 60000, DOLAR, 6000);
        costo(2, 1, "2090-02-10", 66000, 60000, DOLAR, 6000);
        assertEquals(10.0, costoDeEnero(), 1e-9);
        assertEquals(1, ranking("suba", dolar).size());
        costo(3, 1, "2090-01-11", 10000, 10000, 1, 1);
        String aviso = assertThrows(GraphQLException.class, () -> evolucion(dolar)).getMessage();
        assertTrue(aviso.startsWith("1 costo "), aviso);
        assertThrows(GraphQLException.class, () -> ranking("suba", dolar));
    }

    @Test
    void en_guaranies_es_el_de_siempre() {
        costo(1, 1, "2090-01-10", 10, 60000, DOLAR, 6000);
        costo(2, 1, "2090-02-10", 66000, 60000, 1, 1);
        assertEquals(60000.0, evolucion(null).getPeriodos().get(0).getCostoPromedio(), 1e-6);
        assertEquals(10.0, ranking("suba", null).get(0).getVariacionPorcentual(), 1e-6);
    }
}
