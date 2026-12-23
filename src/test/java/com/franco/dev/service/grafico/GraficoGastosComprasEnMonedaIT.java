package com.franco.dev.service.grafico;

import com.franco.dev.domain.financiero.GastoPorCategoria;
import com.franco.dev.domain.financiero.GastoPorMes;
import com.franco.dev.domain.grafico.CompraPorProveedor;
import com.franco.dev.domain.grafico.CompraProveedorDetalle;
import com.franco.dev.domain.operaciones.VentaPorMes;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.service.financiero.GastoService;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ingresos vs gastos, gastos por categoria y compras por proveedor en US$ (#807) contra una base real.
 * Se pide a mano, como {@link GraficoVentasEnMonedaIT}:
 *
 *   ./mvnw test -Dit.graficosEnMoneda=true -Dtest=GraficoGastosComprasEnMonedaIT \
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
class GraficoGastosComprasEnMonedaIT {

    private static final long ID = 900000000L;
    private static final long DOLAR = 3L;
    private static final String DESDE = "2090-01-01 00:00:00";
    private static final String HASTA = "2090-02-28 23:59:59";

    @Autowired
    private GastoService gastoService;
    @Autowired
    private GraficoVentasEnMonedaService ventas;
    @Autowired
    private CompraProveedorGraficoService compras;
    @Autowired
    private MonedaDeSalidaService monedaDeSalidaService;
    @Autowired
    private EntityManager em;

    private MonedaDeSalida dolar;
    private long suc1;
    private long suc2;

    @BeforeEach
    void sembrar() {
        dolar = monedaDeSalidaService.resolver(DOLAR).orElseThrow(AssertionError::new);
        List<?> sucs = lista("select id from empresarial.sucursal where id > 0 order by id limit 2");
        suc1 = largo(sucs.get(0));
        suc2 = largo(sucs.get(1));
        cambio(1, 2, 1000, "2090-01-01");
        cambio(2, DOLAR, 5000, "2090-01-01");
        cambio(3, DOLAR, 8000, "2090-02-01");
    }

    private void sql(String sentencia) {
        em.createNativeQuery(sentencia).executeUpdate();
    }

    private List<?> lista(String sql) {
        return em.createNativeQuery(sql).getResultList();
    }

    private static long largo(Object o) {
        return ((Number) o).longValue();
    }

    private void cambio(long n, long moneda, double valor, String fecha) {
        sql("insert into financiero.cambio (id, moneda_id, valor_en_gs, activo, creado_en) values (" + (ID + n) + ", " +
                moneda + ", " + valor + ", true, timestamp '" + fecha + "')");
    }

    private void sinCotizaciones() {
        sql("update financiero.cambio set activo = false where moneda_id = " + DOLAR);
    }

    // ---------------------------------------------------------------- gastos

    private void gasto(long n, long suc, String fecha, String montos) {
        sql("insert into financiero.gasto (id, sucursal_id, creado_en, activo, " +
                "retiro_gs, retiro_rs, retiro_ds, vuelto_gs, vuelto_rs, vuelto_ds) values (" + (ID + n) + ", " + suc +
                ", timestamp '" + fecha + "', true, " + montos + ")");
    }

    private void sembrarGastos() {
        // Enero a 5.000: 60.000 - 10.000 Gs, 60 - 10 R$ a 1.000 y 8 - 3 US$ = 10 + 10 + 5 = 25
        gasto(1, suc1, "2090-01-20", "60000, 60, 8, 10000, 10, 3");
        // Febrero a 8.000: 50.000 Gs = 6,25
        gasto(3, suc1, "2090-02-10", "50000, 0, 0, 0, 0, 0");
        // Solo dolares: quedan como estan
        gasto(5, suc2, "2090-02-10", "0, 0, 70, 0, 0, 0");
    }

    @Test
    void gastos_por_mes_lo_pagado_en_dolares_queda_tal_cual() {
        sembrarGastos();
        List<GastoPorMes> l = gastoService.gastosPorMesEnMoneda(2090, null, dolar);
        assertEquals(2, l.size());
        assertEquals(1, l.get(0).getMes());
        assertEquals(25.0, l.get(0).getTotal(), 0.001);
        assertEquals(76.25, l.get(1).getTotal(), 0.001);
        assertEquals(2L, l.get(1).getCantidad());
        assertEquals(70.0, gastoService.gastosPorMesEnMoneda(2090, suc2, dolar).get(0).getTotal(), 0.001);
    }

    @Test
    void gastos_por_categoria() {
        sembrarGastos();
        List<GastoPorCategoria> l = gastoService.gastosPorCategoriaEnMoneda(DESDE, HASTA, null, dolar);
        assertEquals(1, l.size());
        assertEquals("Sin Categoría", l.get(0).getCategoria());
        assertEquals(101.25, l.get(0).getTotal(), 0.001);
        assertEquals(3L, l.get(0).getCantidad());
        assertEquals(31.25, gastoService.gastosPorCategoriaEnMoneda(DESDE, HASTA, suc1, dolar).get(0).getTotal(), 0.001);
    }

    @Test
    void gastos_sin_cotizacion_corta_salvo_los_pagados_solo_en_dolares() {
        sembrarGastos();
        sinCotizaciones();
        String aviso = assertThrows(GraphQLException.class,
                () -> gastoService.gastosPorMesEnMoneda(2090, null, dolar)).getMessage();
        assertTrue(aviso.startsWith("2 gastos "), aviso);
        assertThrows(GraphQLException.class,
                () -> gastoService.gastosPorCategoriaEnMoneda(DESDE, HASTA, suc1, dolar));
        assertEquals(70.0, gastoService.gastosPorMesEnMoneda(2090, suc2, dolar).get(0).getTotal(), 0.001);
    }

    // ---------------------------------------------------------------- ingresos

    private void venta(long n, long suc, String fecha, String moneda, String cotizacion) {
        sql("insert into operaciones.cobro (id, sucursal_id) values (" + (ID + n) + ", " + suc + ")");
        sql("insert into operaciones.venta (id, sucursal_id, cobro_id, creado_en, moneda_id, cotizacion, estado) values (" +
                (ID + n) + ", " + suc + ", " + (ID + n) + ", timestamp '" + fecha + "', " + moneda + ", " + cotizacion +
                ", cast('CONCLUIDA' as operaciones.venta_estado))");
    }

    private void cobro(long n, long venta, long suc, String formaPago, long moneda, double valor, double cambio, boolean vuelto) {
        sql("insert into operaciones.cobro_detalle (id, sucursal_id, cobro_id, forma_pago_id, moneda_id, valor, cambio, " +
                "pago, vuelto) values (" + (ID + n) + ", " + suc + ", " + (ID + venta) + ", " +
                "(select id from financiero.forma_pago where descripcion = '" + formaPago + "' order by id limit 1), " +
                moneda + ", " + valor + ", " + cambio + ", " + !vuelto + ", " + vuelto + ")");
    }

    private void sembrarVentas() {
        // Enero a 5.000: 60.000 - 10.000 en efectivo y 25.000 con tarjeta = 10 + 5
        venta(1, suc1, "2090-01-10", "null", "null");
        cobro(1, 1, suc1, "EFECTIVO", 1, 60000, 1, false);
        cobro(2, 1, suc1, "EFECTIVO", 1, -10000, 1, true);
        cobro(3, 1, suc1, "TARJETA", 1, 25000, 1, false);
        // Febrero, venta en US$ a 7.000: 15 US$ quedan 15, y 35.000 Gs = 5
        venta(5, suc2, "2090-02-10", "3", "7000");
        cobro(5, 5, suc2, "EFECTIVO", DOLAR, 15, 7000, false);
        cobro(6, 5, suc2, "EFECTIVO", 1, 35000, 1, false);
    }

    @Test
    void ingresos_por_mes_con_su_desglose() {
        sembrarVentas();
        List<VentaPorMes> l = ventas.ingresosPorMes(2090, null, dolar);
        assertEquals(2, l.size());
        assertEquals(1, l.get(0).getMes());
        assertEquals(15.0, l.get(0).getTotal(), 0.001);
        assertEquals(10.0, l.get(0).getEfvo(), 0.001);
        assertEquals(5.0, l.get(0).getTarjeta(), 0.001);
        assertEquals(0.0, l.get(0).getOtros(), 0.001);
        assertEquals(1L, l.get(0).getCantidad());
        assertEquals(20.0, l.get(1).getTotal(), 0.001);
        assertEquals(1, ventas.ingresosPorMes(2090, suc1, dolar).size());
    }

    @Test
    void ingresos_sin_cotizacion_corta() {
        sembrarVentas();
        sinCotizaciones();
        String aviso = assertThrows(GraphQLException.class, () -> ventas.ingresosPorMes(2090, null, dolar)).getMessage();
        assertTrue(aviso.startsWith("1 venta "), aviso);
        assertEquals(20.0, ventas.ingresosPorMes(2090, suc2, dolar).get(0).getTotal(), 0.001);
    }

    // ---------------------------------------------------------------- compras

    private long proveedor;
    private long producto;

    private void nota(long n, String fecha, long moneda, double cotizacion, int plazo, double cantidad, double precio) {
        sql("insert into operaciones.pedido (id, proveedor_id, moneda_id, plazo_credito) values (" + (ID + n) + ", " +
                proveedor + ", " + moneda + ", " + plazo + ")");
        sql("insert into operaciones.nota_recepcion (id, pedido_id, moneda_id, cotizacion, fecha) values (" + (ID + n) +
                ", " + (ID + n) + ", " + moneda + ", " + cotizacion + ", timestamp '" + fecha + "')");
        sql("insert into operaciones.nota_recepcion_item (id, nota_recepcion_id, producto_id, cantidad_en_nota, " +
                "precio_unitario_en_nota) values (" + (ID + n) + ", " + (ID + n) + ", " + producto + ", " + cantidad +
                ", " + precio + ")");
        sql("insert into operaciones.nota_recepcion_item_distribucion (id, nota_recepcion_item_id, sucursal_entrega_id, " +
                "sucursal_influencia_id, cantidad) values (" + (ID + n) + ", " + (ID + n) + ", " + suc1 + ", " + suc1 +
                ", " + cantidad / 2 + ")");
    }

    private void sembrarCompras() {
        Object[] pre = (Object[]) lista("select id, producto_id, cantidad from productos.presentacion " +
                "where producto_id is not null order by id limit 1").get(0);
        producto = largo(pre[1]);
        proveedor = largo(lista("select id from personas.proveedor order by id limit 1").get(0));
        nota(1, "2090-01-15", 1, 1, 30, 10, 5000);        // 50.000 Gs a 5.000 = 10
        nota(3, "2090-02-15", 2, 1200, 0, 20, 10);        // 200 R$ a 1.200 = 240.000 Gs, a 8.000 = 30
        nota(5, "2090-02-20", DOLAR, 7500, 30, 4, 12.5);  // en US$: 50, aunque su cotizacion no sea la del dia
        // Venta de febrero del producto: 2 x 40.000 a 8.000 = 10
        venta(7, suc1, "2090-02-10", "null", "null");
        sql("insert into operaciones.venta_item (id, sucursal_id, venta_id, presentacion_id, producto_id, cantidad, " +
                "precio, activo, creado_en) values (" + (ID + 7) + ", " + suc1 + ", " + (ID + 7) + ", " + pre[0] + ", " +
                producto + ", 2, 40000, true, timestamp '2090-02-10')");
        sql("insert into operaciones.devolucion (id, sucursal_origen_id, fecha, usuario_id, proveedor_id, tipo) values (" +
                (ID + 1) + ", " + suc1 + ", timestamp '2090-02-25', (select min(id) from personas.usuario), " + proveedor +
                ", 'CON_PROVEEDOR')");
        sql("insert into operaciones.devolucion_item (id, devolucion_id, producto_id, cantidad, costo_unitario) values (" +
                (ID + 1) + ", " + (ID + 1) + ", " + producto + ", 4, 6000)"); // 24.000 a 8.000 = 3
    }

    private static PeriodoGraficoInput periodo(String etiqueta, String inicio, String fin) {
        PeriodoGraficoInput p = new PeriodoGraficoInput();
        p.setEtiqueta(etiqueta);
        p.setInicio(inicio);
        p.setFin(fin);
        return p;
    }

    private static final List<PeriodoGraficoInput> ENERO_Y_FEBRERO = Arrays.asList(
            periodo("Enero", "2090-01-01 00:00:00", "2090-01-31 23:59:59"),
            periodo("Febrero", "2090-02-01 00:00:00", "2090-02-28 23:59:59"));

    @Test
    void compras_por_proveedor_cada_nota_con_su_cotizacion() {
        sembrarCompras();
        List<CompraPorProveedor> l = compras.comprasPorProveedorMulti(ENERO_Y_FEBRERO, null, 10, null, dolar);
        assertEquals(1, l.size());
        assertEquals(90.0, l.get(0).getTotal(), 0.001);
        assertEquals(3, l.get(0).getCantidadNotas());
        assertEquals(10.0, l.get(0).getDesglosePeriodos().get(0).getTotal(), 0.001);
        assertEquals(45.0, compras.comprasPorProveedorMulti(
                ENERO_Y_FEBRERO, Collections.singletonList(suc1), 10, null, dolar).get(0).getTotal(), 0.001);
    }

    @Test
    void detalle_del_proveedor_todo_en_dolares() {
        sembrarCompras();
        CompraProveedorDetalle d = compras.compraProveedorDetalle(proveedor, "2090-02", null, 10, dolar);
        assertEquals(80.0, d.getTotal(), 0.001);
        assertEquals(10.0, d.getTotalMesAnterior(), 0.001);
        assertEquals(700.0, d.getVariacionMesAnterior(), 0.001);
        assertEquals(80.0, d.getTotalComprasMes(), 0.001);
        assertEquals(50.0, d.getTotalCredito(), 0.001);
        assertEquals(30.0, d.getTotalContado(), 0.001);
        assertEquals(1, d.getDevoluciones());
        assertEquals(3.0, d.getMontoDevoluciones(), 0.001);
        assertEquals(80.0, d.getProductosComprados().get(0).getTotalComprado(), 0.001);
        assertEquals(24.0, d.getProductosComprados().get(0).getCantidadComprada(), 0.001);
        assertEquals(10.0, d.getProductosVendidos().get(0).getTotalVendido(), 0.001);
    }

    @Test
    void compras_sin_cotizacion_corta_salvo_las_notas_en_dolares() {
        sembrarCompras();
        sinCotizaciones();
        String aviso = assertThrows(GraphQLException.class,
                () -> compras.comprasPorProveedorMulti(ENERO_Y_FEBRERO, null, 10, null, dolar)).getMessage();
        assertTrue(aviso.startsWith("2 compras "), aviso);
        assertThrows(GraphQLException.class,
                () -> compras.compraProveedorDetalle(proveedor, "2090-02", null, 10, dolar));
        List<PeriodoGraficoInput> soloDolares = Collections.singletonList(
                periodo("Febrero", "2090-02-20 00:00:00", "2090-02-20 23:59:59"));
        assertEquals(50.0, compras.comprasPorProveedorMulti(soloDolares, null, 10, null, dolar).get(0).getTotal(), 0.001);
    }

    @Test
    void en_guaranies_queda_como_siempre() {
        sembrarCompras();
        assertEquals(665000.0, compras.comprasPorProveedorMulti(ENERO_Y_FEBRERO, null, 10, null, null)
                .get(0).getTotal(), 0.001);
        CompraProveedorDetalle d = compras.compraProveedorDetalle(proveedor, "2090-02", null, 10, null);
        assertEquals(615000.0, d.getTotal(), 0.001);
        assertEquals(24000.0, d.getMontoDevoluciones(), 0.001);
        assertEquals(80000.0, d.getProductosVendidos().get(0).getTotalVendido(), 0.001);
    }
}
