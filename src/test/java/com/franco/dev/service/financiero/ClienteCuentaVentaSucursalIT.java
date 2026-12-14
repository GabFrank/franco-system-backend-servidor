package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.MovimientoCliente;
import com.franco.dev.domain.financiero.enums.MovimientoClienteTipo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Libro del cliente contra la DB real (#746, F1-pre): la sucursal de la venta a crédito se guarda en
 * movimiento_cliente.venta_credito_sucursal_id, y el lock del cliente serializa movimientos concurrentes
 * (saldo final y cadena saldo_anterior/posterior sin huecos).
 *
 * NO corre en CI (no hay DB): se activa con -Dit.financiero=true. Commits reales: al terminar borra sus
 * movimientos y devuelve el saldo del cliente.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles({"dev", "user-dev"})
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.financiero", matches = "true")
class ClienteCuentaVentaSucursalIT {

    private static final String MARCA = "IT F1PRE CLIENTE";

    @Autowired private ClienteCuentaService clienteCuentaService;
    @Autowired private PlatformTransactionManager txManager;
    @PersistenceContext private EntityManager em;

    private TransactionTemplate tx;
    private Long clienteId;
    private Object saldoOriginal;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(txManager);
        List<?> filas = tx.execute(s -> em.createNativeQuery(
                "select id, saldo_actual from personas.cliente order by id").setMaxResults(1).getResultList());
        assumeTrue(filas != null && !filas.isEmpty(), "la base no tiene clientes");
        Object[] f = (Object[]) filas.get(0);
        clienteId = ((Number) f[0]).longValue();
        saldoOriginal = f[1];
    }

    @AfterEach
    void limpiar() {
        if (clienteId == null) return;
        tx.execute(s -> {
            em.createNativeQuery("delete from financiero.movimiento_cliente where descripcion like :m")
                    .setParameter("m", MARCA + "%").executeUpdate();
            em.createNativeQuery("update personas.cliente set saldo_actual = cast(:s as numeric) where id = :id")
                    .setParameter("s", saldoOriginal == null ? null : saldoOriginal.toString())
                    .setParameter("id", clienteId).executeUpdate();
            return null;
        });
    }

    private MovimientoCliente plantilla(String sufijo) {
        MovimientoCliente p = new MovimientoCliente();
        p.setVentaCreditoId(8595L);
        p.setVentaCreditoSucursalId(7L);
        p.setDescripcion(MARCA + " " + sufijo);
        return p;
    }

    @Test
    void guardaLaSucursalDeLaVentaEnLaBase() {
        MovimientoCliente m = clienteCuentaService.registrar(clienteId, MovimientoClienteTipo.CARGO,
                new BigDecimal("1000"), plantilla("sucursal"), null);

        Object guardada = tx.execute(s -> em.createNativeQuery(
                "select venta_credito_sucursal_id from financiero.movimiento_cliente where id = :id")
                .setParameter("id", m.getId()).getSingleResult());
        assertEquals(7L, ((Number) guardada).longValue());
    }

    @Test
    void movimientosConcurrentesNoPierdenSaldo() throws Exception {
        BigDecimal antes = tx.execute(s -> (BigDecimal) em.createNativeQuery(
                "select coalesce(saldo_actual, 0) from personas.cliente where id = :id")
                .setParameter("id", clienteId).getSingleResult());
        int hilos = 8;
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < hilos; i++) {
            final int n = i;
            fs.add(pool.submit(() -> {
                largada.await();
                return clienteCuentaService.registrar(clienteId, MovimientoClienteTipo.CARGO,
                        new BigDecimal("100"), plantilla("concurrente " + n), null);
            }));
        }
        largada.countDown();
        for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();

        BigDecimal despues = tx.execute(s -> (BigDecimal) em.createNativeQuery(
                "select saldo_actual from personas.cliente where id = :id")
                .setParameter("id", clienteId).getSingleResult());
        assertEquals(0, antes.add(new BigDecimal("800")).compareTo(despues), "se perdió un cargo concurrente");

        // La cadena anterior → posterior no tiene huecos ni saldos repetidos.
        List<?> cadena = tx.execute(s -> em.createNativeQuery(
                "select saldo_anterior, saldo_posterior from financiero.movimiento_cliente"
                        + " where descripcion like :m order by saldo_anterior")
                .setParameter("m", MARCA + " concurrente%").getResultList());
        assertEquals(hilos, cadena.size());
        BigDecimal esperado = antes;
        for (Object o : cadena) {
            Object[] r = (Object[]) o;
            assertEquals(0, esperado.compareTo((BigDecimal) r[0]));
            esperado = esperado.add(new BigDecimal("100"));
            assertEquals(0, esperado.compareTo((BigDecimal) r[1]));
        }
    }
}
