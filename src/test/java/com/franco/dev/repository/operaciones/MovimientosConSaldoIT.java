package com.franco.dev.repository.operaciones;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * El saldo del reporte de movimientos se calcula en SQL: los tests con el repositorio simulado no lo cubren. Contra una
 * base con el esquema aplicado, revierte lo que inserta (ver {@link CantidadSugeridaQueriesIT}):
 *
 *   ./mvnw test -Dit.movimientosConSaldo=true -Dtest=MovimientosConSaldoIT
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=none"
        })
@ActiveProfiles({"dev", "user-dev"})
@Transactional
@EnabledIfSystemProperty(named = "it.movimientosConSaldo", matches = "true")
class MovimientosConSaldoIT {

    private static final long PRODUCTO_ID = 999111223L;
    private static final LocalDateTime INICIO = LocalDateTime.of(2025, 9, 1, 0, 0);
    private static final LocalDateTime FIN = LocalDateTime.of(2025, 9, 30, 23, 59);
    private static final List<String> TODOS = Arrays.asList("COMPRA", "VENTA", "AJUSTE");

    @Autowired
    private MovimientoStockRepository repository;

    @Autowired
    private EntityManager em;

    private long proximoId = 900000001L;

    @BeforeEach
    void sembrar() {
        em.createNativeQuery("insert into productos.producto (id) values (:id)")
                .setParameter("id", PRODUCTO_ID).executeUpdate();
        mov(1L, "COMPRA", 100, "2025-08-15 10:00", true); // antes del rango: es el saldo con el que se arranca
        mov(1L, "VENTA", -10, "2025-09-03 10:00", true);
        mov(1L, "VENTA", -99, "2025-09-04 10:00", false);
        mov(1L, "AJUSTE", 5, "2025-09-05 10:00", true);
        mov(1L, "VENTA", -1, "2025-09-06 10:00", true); // dos en el mismo instante: desempata el id
        mov(1L, "VENTA", -2, "2025-09-06 10:00", true);
        mov(2L, "COMPRA", 7, "2025-09-04 09:00", true); // otra sucursal, intercalada en el tiempo
        mov(1L, "VENTA", -50, "2025-10-01 10:00", true); // después del rango
        em.flush();
    }

    @Test
    void acumulaPorSucursalDesdeElHistorialYElInactivoNoMueve() {
        assertEquals(Arrays.asList("1:90", "1:90", "1:95", "1:94", "1:92", "2:7"), saldos(Arrays.asList(1L, 2L), TODOS, 100));
    }

    @Test
    void filtrarPorTipoOcultaFilasPeroNoCambiaElSaldo() {
        assertEquals(Arrays.asList("1:90", "1:90", "1:94", "1:92"),
                saldos(Arrays.asList(1L, 2L), Collections.singletonList("VENTA"), 100));
    }

    @Test
    void filtraPorSucursalUsuarioYLimite() {
        assertEquals(Collections.singletonList("2:7"), saldos(Collections.singletonList(2L), TODOS, 100));
        assertEquals(2, saldos(Arrays.asList(1L, 2L), TODOS, 2).size());
        assertEquals(0, repository.movimientosConSaldo(PRODUCTO_ID, INICIO, FIN, Arrays.asList(1L, 2L), TODOS, 1L, 100).size());
    }

    private List<String> saldos(List<Long> sucursales, List<String> tipos, int limite) {
        return repository.movimientosConSaldo(PRODUCTO_ID, INICIO, FIN, sucursales, tipos, 0L, limite).stream()
                .map(f -> f[0] + ":" + ((BigDecimal) f[4]).stripTrailingZeros().toPlainString()).collect(Collectors.toList());
    }

    private void mov(Long sucursalId, String tipo, int cantidad, String creadoEn, boolean estado) {
        em.createNativeQuery("insert into operaciones.movimiento_stock " +
                        "(id, producto_id, tipo_movimiento, referencia, cantidad, creado_en, estado, sucursal_id) " +
                        "values (:id, :pro, cast(:tipo as operaciones.tipo_movimiento), 0, :cant, cast(:fecha as timestamptz), :estado, :suc)")
                .setParameter("id", proximoId)
                .setParameter("pro", PRODUCTO_ID)
                .setParameter("tipo", tipo)
                .setParameter("cant", cantidad)
                .setParameter("fecha", creadoEn)
                .setParameter("estado", estado)
                .setParameter("suc", sucursalId)
                .executeUpdate();
        proximoId += 2; // los pares son de las filiales y un trigger los rechaza
    }
}
