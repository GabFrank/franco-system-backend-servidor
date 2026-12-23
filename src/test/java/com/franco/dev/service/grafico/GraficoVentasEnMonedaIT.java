package com.franco.dev.service.grafico;

import com.franco.dev.domain.operaciones.VentaPorCiudad;
import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorHora;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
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
}
