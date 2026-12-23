package com.franco.dev.repository.financiero;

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

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Los graficos de gastos suman tambien lo pagado en R$ y US$, en guaranies a la cotizacion vigente al
 * crear el gasto. Corre contra una base con el esquema aplicado, y se pide a mano:
 *
 *   ./mvnw test -Dit.gastosEnGs=true -Dtest=GastosEnGsQueriesIT \
 *       -Dspring.datasource.url=jdbc:postgresql://localhost:5551/una_base
 *
 * Todo se siembra en 2090, donde no hay datos reales; es transaccional y se revierte.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=none"
        })
@ActiveProfiles({"dev", "user-dev"})
@Transactional
@EnabledIfSystemProperty(named = "it.gastosEnGs", matches = "true")
class GastosEnGsQueriesIT {

    private static final long ID = 900000000L;
    private static final LocalDateTime DESDE = LocalDateTime.of(2090, 1, 1, 0, 0);
    private static final LocalDateTime HASTA = LocalDateTime.of(2090, 12, 31, 23, 59, 59);

    @Autowired
    private GastoRepository repository;

    @Autowired
    private EntityManager em;

    private long suc1;
    private long suc2;

    @BeforeEach
    void sembrar() {
        List<?> sucs = em.createNativeQuery("select id from empresarial.sucursal where id > 0 order by id limit 2")
                .getResultList();
        suc1 = ((Number) sucs.get(0)).longValue();
        suc2 = ((Number) sucs.get(1)).longValue();

        cambio(1, 2, 1000, true, "2090-01-01");
        cambio(2, 3, 7000, true, "2090-01-01");
        cambio(3, 3, 9999, false, "2090-01-15"); // desactivada: no rige
        cambio(4, 3, 8000, true, "2090-02-01");

        // Enero, suc1: 50.000 Gs + 100 R$ (vuelto 10) a 1.000 = 140.000
        gasto(1, suc1, "2090-01-20", 60000, 100, 0, 10000, 10, 0);
        // Enero, suc1: 10 US$ a 7.000 = 70.000 (no a la desactivada ni a la de febrero)
        gasto(3, suc1, "2090-01-20", 0, 0, 10, 0, 0, 0);
        // Febrero, suc2: 10 US$ (vuelto 2) a 8.000 = 64.000
        gasto(5, suc2, "2090-02-10", 0, 0, 10, 0, 0, 2);
    }

    private void cambio(long n, long moneda, double valor, boolean activo, String fecha) {
        em.createNativeQuery("insert into financiero.cambio (id, moneda_id, valor_en_gs, activo, creado_en) " +
                        "values (?1, ?2, ?3, ?4, cast('" + fecha + "' as timestamp))")
                .setParameter(1, ID + n).setParameter(2, moneda).setParameter(3, valor).setParameter(4, activo)
                .executeUpdate();
    }

    private void gasto(long n, long suc, String fecha, double gs, double rs, double ds,
                       double vueltoGs, double vueltoRs, double vueltoDs) {
        em.createNativeQuery("insert into financiero.gasto (id, sucursal_id, creado_en, activo, " +
                        "retiro_gs, retiro_rs, retiro_ds, vuelto_gs, vuelto_rs, vuelto_ds) " +
                        "values (?1, ?2, cast('" + fecha + "' as timestamp), true, ?3, ?4, ?5, ?6, ?7, ?8)")
                .setParameter(1, ID + n).setParameter(2, suc).setParameter(3, gs).setParameter(4, rs)
                .setParameter(5, ds).setParameter(6, vueltoGs).setParameter(7, vueltoRs).setParameter(8, vueltoDs)
                .executeUpdate();
    }

    private static void fila(Object[] f, double total, long cantidad) {
        assertEquals(total, ((Number) f[1]).doubleValue(), 0.001);
        assertEquals(cantidad, ((Number) f[2]).longValue());
    }

    @Test
    void por_mes_de_todas_las_sucursales() {
        List<Object[]> l = repository.gastosPorMesSinSucursal(DESDE, HASTA);
        assertEquals(2, l.size());
        fila(l.get(0), 210000, 2);
        fila(l.get(1), 64000, 1);
    }

    @Test
    void por_mes_de_una_sucursal() {
        List<Object[]> l = repository.gastosPorMes(DESDE, HASTA, suc2);
        assertEquals(1, l.size());
        fila(l.get(0), 64000, 1);
    }

    @Test
    void por_categoria_de_todas_las_sucursales() {
        List<Object[]> l = repository.gastosPorCategoriaSinSucursal(DESDE, HASTA);
        assertEquals(1, l.size());
        fila(l.get(0), 274000, 3);
    }

    @Test
    void por_categoria_de_una_sucursal() {
        List<Object[]> l = repository.gastosPorCategoria(DESDE, HASTA, suc1);
        assertEquals(1, l.size());
        fila(l.get(0), 210000, 2);
    }
}
