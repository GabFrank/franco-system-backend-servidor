package com.franco.dev.service.grafico;

import com.franco.dev.domain.operaciones.VentaPorCiudad;
import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorHora;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaService;
import com.franco.dev.graphql.financiero.dto.FormaPagoEstadistica;
import com.franco.dev.graphql.operaciones.dto.ProductoVendidoEstadistica;
import com.franco.dev.graphql.operaciones.dto.ProductoVentaPorPeriodo;
import com.franco.dev.service.operaciones.CobroDetalleService;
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
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Los graficos de ventas en US$ (#807) contra una base real. Se pide a mano:
 *
 *   ./mvnw test -Dit.graficosEnMoneda=true -Dtest=GraficoVentasEnMonedaIT \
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
class GraficoVentasEnMonedaIT {

    private static final long ID = 900000000L;
    private static final long DOLAR = 3L;
    private static final String DESDE = "2090-01-01 00:00:00";
    private static final String HASTA = "2090-02-28 23:59:59";

    @Autowired
    private GraficoVentasEnMonedaService service;
    @Autowired
    private VentaItemService ventaItemService;
    @Autowired
    private CobroDetalleService cobroDetalleService;
    @Autowired
    private MonedaDeSalidaService monedaDeSalidaService;
    @Autowired
    private EntityManager em;

    private MonedaDeSalida dolar;
    private long suc1;
    private long suc2;
    private long usuario1;
    private long usuario2;
    private long presentacion;
    private long producto;

    @BeforeEach
    void sembrar() {
        dolar = monedaDeSalidaService.resolver(DOLAR).orElseThrow(AssertionError::new);
        List<?> sucs = lista("select id from empresarial.sucursal where id > 0 order by id limit 2");
        suc1 = largo(sucs.get(0));
        suc2 = largo(sucs.get(1));
        List<?> usuarios = lista("select u.id from personas.usuario u join personas.persona p on p.id = u.persona_id " +
                "where p.nombre is not null order by u.id limit 2");
        usuario1 = largo(usuarios.get(0));
        usuario2 = largo(usuarios.get(1));
        Object[] pre = (Object[]) lista("select id, producto_id from productos.presentacion " +
                "where producto_id is not null order by id limit 1").get(0);
        presentacion = largo(pre[0]);
        producto = largo(pre[1]);

        cambio(1, 5000, "2090-01-01 00:00:00");
        cambio(2, 8000, "2090-02-01 00:00:00");

        // Enero 10 h, suc1: 50.000 Gs a 5.000 = 10 US$
        venta(1, suc1, usuario1, "2090-01-10 10:15:00", 50000, null, null, null, "CONCLUIDA");
        item(1, suc1, 2, 25000, null);
        // Febrero 10 h, suc1: 50.000 Gs a 8.000 = 6,25 US$ (no a la de enero)
        venta(3, suc1, usuario1, "2090-02-10 10:45:00", 50000, null, null, null, "CONCLUIDA");
        item(3, suc1, 2, 25000, null);
        // Febrero 15 h, suc2: vendida a 20 US$ con su cotizacion 7.000: quedan 20, no 140.000 / 8.000 = 17,50
        venta(5, suc2, usuario2, "2090-02-10 15:00:00", 140000, DOLAR, 7000.0, 20.0, "CONCLUIDA");
        item(5, suc2, 2, 70000, 10.0);
        // Cancelada: no cuenta
        venta(7, suc1, usuario1, "2090-02-10 10:00:00", 999000, null, null, null, "CANCELADA");
        item(7, suc1, 1, 999000, null);
        em.createNativeQuery("update operaciones.venta_item vi set creado_en = v.creado_en from operaciones.venta v " +
                "where v.id = vi.venta_id and v.sucursal_id = vi.sucursal_id and v.id > " + ID).executeUpdate();
    }

    private List<?> lista(String sql) {
        return em.createNativeQuery(sql).getResultList();
    }

    private static long largo(Object o) {
        return ((Number) o).longValue();
    }

    private void cambio(long n, double valor, String fecha) {
        em.createNativeQuery("insert into financiero.cambio (id, moneda_id, valor_en_gs, activo, creado_en) " +
                "values (" + (ID + n) + ", " + DOLAR + ", " + valor + ", true, timestamp '" + fecha + "')").executeUpdate();
    }

    private void venta(long n, long suc, long usuario, String fecha, double totalGs, Long moneda, Double cotizacion,
                       Double totalMoneda, String estado) {
        em.createNativeQuery("insert into operaciones.venta (id, sucursal_id, usuario_id, creado_en, total_gs, " +
                "moneda_id, cotizacion, total_moneda, estado) values (" + (ID + n) + ", " + suc + ", " + usuario +
                ", timestamp '" + fecha + "', " + totalGs + ", " + moneda + ", " + cotizacion + ", " + totalMoneda +
                ", cast('" + estado + "' as operaciones.venta_estado))").executeUpdate();
    }

    private void item(long n, long suc, double cantidad, double precio, Double precioEnMoneda) {
        em.createNativeQuery("insert into operaciones.venta_item (id, sucursal_id, venta_id, presentacion_id, " +
                "producto_id, cantidad, precio, precio_en_moneda) values (" + (ID + n) + ", " + suc + ", " + (ID + n) +
                ", " + presentacion + ", " + producto + ", " + cantidad + ", " + precio + ", " + precioEnMoneda + ")")
                .executeUpdate();
    }

    @Test
    void por_sucursal_cada_venta_con_su_cotizacion() {
        List<VentaPorSucursal> l = service.porSucursal(DESDE, HASTA, dolar);
        assertEquals(2, l.size());
        assertEquals(suc2, l.get(0).getSucId(), "de mayor a menor");
        assertEquals(20.0, l.get(0).getTotal(), 0.001);
        assertEquals(suc1, l.get(1).getSucId());
        assertEquals(16.25, l.get(1).getTotal(), 0.001);
        assertEquals(2.0, l.get(1).getCantidadVentas());
        assertNotNull(l.get(1).getNombre());
    }

    @Test
    void por_ciudad_suma_lo_mismo() {
        List<VentaPorCiudad> l = service.porCiudad(DESDE, HASTA, dolar);
        assertEquals(36.25, l.stream().mapToDouble(VentaPorCiudad::getTotal).sum(), 0.001);
        assertEquals(3.0, l.stream().mapToDouble(VentaPorCiudad::getCantidadVentas).sum());
    }

    @Test
    void por_funcionario_de_todas_las_sucursales() {
        List<VentaPorFuncionario> l = service.porFuncionario(DESDE, HASTA, null, Collections.emptyList(), dolar);
        assertEquals(2, l.size());
        assertEquals(usuario2, l.get(0).getId());
        assertEquals(20.0, l.get(0).getTotal(), 0.001);
        assertEquals(16.25, l.get(1).getTotal(), 0.001);
        assertEquals(2L, l.get(1).getCantidad());
        assertFalse(l.get(1).getSucursales().isEmpty());
    }

    @Test
    void por_funcionario_filtra_sucursal_y_usuarios() {
        assertEquals(1, service.porFuncionario(DESDE, HASTA, suc1, Collections.emptyList(), dolar).size());
        List<VentaPorFuncionario> l = service.porFuncionario(DESDE, HASTA, null, Collections.singletonList(usuario2), dolar);
        assertEquals(1, l.size());
        assertEquals(usuario2, l.get(0).getId());
    }

    @Test
    void por_hora_de_un_dia() {
        List<VentaPorHora> todas = service.porHora("2090-02-10", null, dolar);
        assertEquals(2, todas.size());
        assertEquals(10, todas.get(0).getHora());
        assertEquals(6.25, todas.get(0).getTotal(), 0.001);
        assertEquals(1L, todas.get(0).getCantidad());
        assertEquals(15, todas.get(1).getHora());
        assertEquals(20.0, todas.get(1).getTotal(), 0.001);
        assertEquals(1, service.porHora("2090-02-10", suc2, dolar).size());
    }

    @Test
    void una_venta_sin_cotizacion_corta_en_vez_de_sumar_cero() {
        em.createNativeQuery("update financiero.cambio set activo = false where moneda_id = " + DOLAR).executeUpdate();
        assertThrows(GraphQLException.class, () -> service.porSucursal(DESDE, HASTA, dolar));
        assertThrows(GraphQLException.class, () -> service.porCiudad(DESDE, HASTA, dolar));
        assertThrows(GraphQLException.class,
                () -> service.porFuncionario(DESDE, HASTA, null, Collections.emptyList(), dolar));
        assertThrows(GraphQLException.class, () -> service.porHora("2090-02-10", null, dolar));
    }

    private static final LocalDateTime INICIO = LocalDateTime.of(2090, 1, 1, 0, 0);
    private static final LocalDateTime FIN = LocalDateTime.of(2090, 3, 1, 0, 0);

    private void sql(String sentencia) {
        em.createNativeQuery(sentencia).executeUpdate();
    }

    private void sinCotizaciones() {
        sql("update financiero.cambio set activo = false where moneda_id = " + DOLAR);
    }

    private List<ProductoVendidoEstadistica> productos(Long suc) {
        return ventaItemService.obtenerProductosMasVendidos(INICIO, FIN, 10, suc, null, null, false, null, null, dolar);
    }

    @Test
    void productos_vendidos_cada_venta_con_su_cotizacion() {
        assertEquals(1, productos(null).size());
        assertEquals(36.25, productos(null).get(0).getTotalMonto(), 0.001);
        assertEquals(100.0, productos(null).get(0).getPorcentaje());
        assertEquals(16.25, productos(suc1).get(0).getTotalMonto(), 0.001);
    }

    @Test
    void productos_vendidos_resta_el_descuento_del_item() {
        // 7.000 Gs por unidad x 2, a los 7.000 de la venta = 2 US$ menos
        sql("update operaciones.venta_item set descuento_unitario = 7000 where id = " + (ID + 5));
        assertEquals(18.0, productos(suc2).get(0).getTotalMonto(), 0.001);
    }

    @Test
    void ventas_de_un_producto_por_dia_y_por_mes() {
        List<ProductoVentaPorPeriodo> dias = ventaItemService.obtenerVentasProductoPorDia(INICIO, FIN, producto, null, dolar);
        assertEquals("2090-01-10", dias.get(0).getPeriodo());
        assertEquals(10.0, dias.get(0).getTotalMonto(), 0.001);
        assertEquals(26.25, dias.get(1).getTotalMonto(), 0.001);
        List<ProductoVentaPorPeriodo> meses = ventaItemService.obtenerVentasProductoPorMes(INICIO, FIN, producto, suc1, dolar);
        assertEquals("2090-02", meses.get(1).getPeriodo());
        assertEquals(6.25, meses.get(1).getTotalMonto(), 0.001);
    }

    @Test
    void productos_sin_cotizacion_corta_y_cuenta_cada_venta_una_vez() {
        Object[] otra = (Object[]) lista("select id, producto_id from productos.presentacion where producto_id <> " +
                producto + " order by id limit 1").get(0);
        sql("insert into operaciones.venta_item (id, sucursal_id, venta_id, presentacion_id, producto_id, cantidad, " +
                "precio, creado_en) values (" + (ID + 9) + ", " + suc1 + ", " + (ID + 1) + ", " + otra[0] + ", " +
                otra[1] + ", 1, 5000, timestamp '2090-01-10 10:15:00')");
        sinCotizaciones();
        String aviso = assertThrows(GraphQLException.class, () -> productos(null)).getMessage();
        assertTrue(aviso.startsWith("2 ventas "), aviso);
        assertThrows(GraphQLException.class,
                () -> ventaItemService.obtenerVentasProductoPorDia(INICIO, FIN, producto, null, dolar));
        assertThrows(GraphQLException.class,
                () -> ventaItemService.obtenerVentasProductoPorMes(INICIO, FIN, producto, null, dolar));
        assertEquals(20.0, productos(suc2).get(0).getTotalMonto(), 0.001, "la vendida en US$ no la necesita");
    }

    private void cobro(long n, long suc) {
        sql("insert into operaciones.cobro (id, sucursal_id) values (" + (ID + n) + ", " + suc + ")");
        sql("update operaciones.venta set cobro_id = " + (ID + n) + " where id = " + (ID + n) + " and sucursal_id = " + suc);
    }

    private void detalle(long n, long cobro, long suc, long formaPago, long moneda, double valor, double cambio, boolean vuelto) {
        sql("insert into operaciones.cobro_detalle (id, sucursal_id, cobro_id, forma_pago_id, moneda_id, valor, cambio, " +
                "pago, vuelto) values (" + (ID + n) + ", " + suc + ", " + (ID + cobro) + ", " + formaPago + ", " + moneda +
                ", " + valor + ", " + cambio + ", " + !vuelto + ", " + vuelto + ")");
    }

    private long[] sembrarCobros() {
        List<?> fp = lista("select id from financiero.forma_pago where activo = true order by id limit 2");
        long a = largo(fp.get(0));
        long b = largo(fp.get(1));
        cobro(1, suc1);
        cobro(3, suc1);
        cobro(5, suc2);
        // A 5.000: (60.000 - 10.000 de vuelto) = 10 US$
        detalle(1, 1, suc1, a, 1, 60000, 1, false);
        detalle(2, 1, suc1, a, 1, -10000, 1, true);
        // A 8.000: 42.000 Gs + 10 R$ a 800 = 6,25 US$
        detalle(3, 3, suc1, b, 1, 42000, 1, false);
        detalle(4, 3, suc1, b, 2, 10, 800, false);
        // Venta en US$ a 7.000: 15 US$ cobrados quedan 15, mas 35.000 Gs = 5
        detalle(5, 5, suc2, a, DOLAR, 15, 7000, false);
        detalle(6, 5, suc2, a, 1, 35000, 1, false);
        return new long[]{a, b};
    }

    private FormaPagoEstadistica formaPago(long id, Long suc) {
        return cobroDetalleService.obtenerEstadisticasFormaPagoEnMoneda(INICIO, FIN, suc, dolar).stream()
                .filter(f -> f.getFormaPagoId() == id).findFirst().orElseThrow(AssertionError::new);
    }

    @Test
    void formas_de_pago_lo_cobrado_en_dolares_queda_tal_cual() {
        long[] fp = sembrarCobros();
        assertEquals(30.0, formaPago(fp[0], null).getTotalMonto().doubleValue(), 0.001);
        assertEquals(2L, formaPago(fp[0], null).getCantidadTransacciones());
        assertEquals(6.25, formaPago(fp[1], null).getTotalMonto().doubleValue(), 0.001);
        assertEquals(10.0, formaPago(fp[0], suc1).getTotalMonto().doubleValue(), 0.001);
        assertEquals(15.0, formaPago(fp[0], suc2).getDesgloseMoneda().stream()
                .filter(d -> d.getMonedaId() == DOLAR).findFirst().orElseThrow(AssertionError::new)
                .getTotalMonto().doubleValue(), 0.001, "el desglose sigue en la moneda cobrada");
    }

    @Test
    void formas_de_pago_sin_cotizacion_corta() {
        long[] fp = sembrarCobros();
        sinCotizaciones();
        String aviso = assertThrows(GraphQLException.class, () -> formaPago(fp[0], null)).getMessage();
        assertTrue(aviso.startsWith("2 ventas "), aviso);
        assertEquals(20.0, formaPago(fp[0], suc2).getTotalMonto().doubleValue(), 0.001);
    }

    private void delivery(long n, long suc, String fecha, String estado) {
        sql("insert into operaciones.delivery (id, sucursal_id, precio_delivery_id, creado_en, estado) values (" +
                (ID + n) + ", " + suc + ", " + (ID + 1) + ", timestamp '" + fecha + "', cast('" + estado +
                "' as operaciones.delivery_estado))");
    }

    @Test
    void delivery_a_la_cotizacion_de_su_venta() {
        sql("insert into operaciones.precio_delivery (id, descripcion, valor) values (" + (ID + 1) + ", 'IT', 10000)");
        delivery(1, suc1, "2090-01-10 10:00:00", "CONCLUIDO");   // a 5.000 = 2
        delivery(3, suc1, "2090-02-10 10:00:00", "CONCLUIDO");   // a 8.000 = 1,25
        delivery(5, suc2, "2090-02-10 14:50:00", "CONCLUIDO");   // su venta es en US$ a 7.000 = 1,43
        delivery(7, suc2, "2090-02-10 14:50:00", "CANCELADO");
        sql("update operaciones.venta set delivery_id = id where id in (" + (ID + 1) + ", " + (ID + 3) + ", " + (ID + 5) + ")");

        List<VentaPorSucursal> l = service.deliveryPorSucursal(DESDE, HASTA, dolar);
        assertEquals(2, l.size());
        assertEquals(suc1, l.get(0).getSucId());
        assertEquals(3.25, l.get(0).getTotal(), 0.001);
        assertEquals(2.0, l.get(0).getCantidadVentas());
        assertEquals(1.43, l.get(1).getTotal(), 0.001);

        sinCotizaciones();
        assertThrows(GraphQLException.class, () -> service.deliveryPorSucursal(DESDE, HASTA, dolar));
    }
}
