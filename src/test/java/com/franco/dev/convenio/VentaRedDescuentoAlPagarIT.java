package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Red de convenios, lado de la empresa del funcionario: el descuento de la liquidación se avisa a la empresa que vendió
 * recién al PAGAR (2026-12-16). Antes se avisaba al guardar el borrador y la vendedora devolvía el crédito sin que nadie
 * hubiera cobrado.
 *
 * <p>Contra una base real con las tablas de convenio (bodega3 local), todo dentro de una transacción que se deshace.
 * NO corre en CI: {@code -Dit.convenio.db=jdbc:postgresql://localhost:5551/bodega3 -Dit.convenio.user=... -Dit.convenio.pass=...}</p>
 */
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.convenio.db", matches = "jdbc:.*")
class VentaRedDescuentoAlPagarIT {

    static final long PAR = 999902L;
    static final long LIQ = -77L;
    static final String PERIODO = "2026-12";

    private SingleConnectionDataSource ds;
    private DataSourceTransactionManager tx;
    private TransactionStatus status;
    private JdbcTemplate jdbc;
    private VentaRedDescuentos red;
    private long funcionario;
    private long venta;

    @BeforeEach
    void preparar() {
        ds = new SingleConnectionDataSource(System.getProperty("it.convenio.db"), System.getProperty("it.convenio.user"),
                System.getProperty("it.convenio.pass"), true);
        tx = new DataSourceTransactionManager(ds);
        status = tx.getTransaction(new DefaultTransactionDefinition());
        jdbc = new JdbcTemplate(ds);
        red = new VentaRedDescuentos(jdbc, new BandejaSalidaService(jdbc, new ObjectMapper()));
        // La migración V304.3, por si la base todavía no la tiene (el DDL también se deshace).
        jdbc.execute("alter table convenio.venta_red_descuento add column if not exists avisado_en timestamp null");
        funcionario = jdbc.queryForObject("select min(id) from personas.funcionario", Long.class);
        jdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol) values (?, 'PAR IT', '80099999-9',"
                + " 'https://par.invalid', 'AMBAS')", PAR);
        venta = jdbc.queryForObject("insert into convenio.venta_red (uuid, rol, empresa_par_id, funcionario_id, fecha, periodo,"
                + " monto_original, monto, estado, hash_sha256) values (gen_random_uuid(), 'EMPLEADORA', ?, ?, now(), ?, 50000, 50000,"
                + " 'VIGENTE', repeat('0', 64)) returning id", Long.class, PAR, funcionario, PERIODO);
    }

    @AfterEach
    void deshacer() {
        tx.rollback(status);
        ds.destroy();
    }

    private void borrador(long monto) {
        Map<String, Object> it = new HashMap<>();
        it.put("par_id", PAR);
        it.put("monto", new BigDecimal(monto));
        it.put("item_id", null);
        red.sincronizar("MENSUAL", LIQ, funcionario, PERIODO, Collections.singletonList(it), false);
    }

    private int mensajes(String tipo) {
        return jdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = ?",
                Integer.class, PAR, tipo);
    }

    private List<Map<String, Object>> vigentes() {
        return jdbc.queryForList("select uuid::text as uuid, monto_descontado, avisado_en from convenio.venta_red_descuento"
                + " where venta_red_id = ? and rol = 'EMPLEADORA' and vigente", venta);
    }

    @Test
    void elBorradorNoAvisaYElPagoSi() {
        borrador(30000);
        assertEquals(1, vigentes().size(), "el borrador reserva el descuento (para no tomar dos veces la misma venta)");
        assertNull(vigentes().get(0).get("avisado_en"));
        assertEquals(0, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO), "el borrador no avisa a la vendedora");

        // Rearmar el borrador tampoco avisa nada (ni reversión de lo que nunca salió).
        borrador(40000);
        assertEquals(0, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO));
        assertEquals(0, mensajes(VentaRedDescuentos.DESCUENTO_REVERTIDO));
        assertEquals(0, new BigDecimal("40000").compareTo((BigDecimal) vigentes().get(0).get("monto_descontado")));

        assertEquals(1, red.avisarAprobacion("MENSUAL", LIQ));
        assertEquals(1, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO));
        assertNotNull(vigentes().get(0).get("avisado_en"));
        String uuid = String.valueOf(vigentes().get(0).get("uuid"));
        assertEquals(uuid, jdbc.queryForObject("select payload->>'descuentoUuid' from convenio.bandeja_salida where empresa_par_id = ?"
                + " and tipo = ?", String.class, PAR, VentaRedDescuentos.DESCUENTO_APLICADO));

        assertEquals(0, red.avisarAprobacion("MENSUAL", LIQ), "pagar dos veces (tesorería reentra) no repite el aviso");
        assertEquals(1, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO));
    }

    @Test
    void anularElPagoRevierteYVolverAPagarAvisaConOtroUuid() {
        borrador(30000);
        red.avisarAprobacion("MENSUAL", LIQ);
        String primero = String.valueOf(vigentes().get(0).get("uuid"));

        assertEquals(1, red.retirarAviso("MENSUAL", LIQ, "PAGO_ANULADO"));
        assertEquals(1, mensajes(VentaRedDescuentos.DESCUENTO_REVERTIDO));
        assertEquals(1, vigentes().size(), "sigue reservado, otra vez como previsto");
        assertNull(vigentes().get(0).get("avisado_en"));
        String segundo = String.valueOf(vigentes().get(0).get("uuid"));
        assertNotEquals(primero, segundo, "la vendedora no acepta dos veces el mismo uuid");

        red.avisarAprobacion("MENSUAL", LIQ);
        assertEquals(2, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO));
        assertEquals(segundo, jdbc.queryForObject("select payload->>'descuentoUuid' from convenio.bandeja_salida where empresa_par_id = ?"
                + " and tipo = ? order by id desc limit 1", String.class, PAR, VentaRedDescuentos.DESCUENTO_APLICADO));

        // Anular la liquidación pagada: revierte lo avisado.
        assertEquals(1, red.revertir("MENSUAL", LIQ, "LIQUIDACION_ANULADA"));
        assertEquals(2, mensajes(VentaRedDescuentos.DESCUENTO_REVERTIDO));
        assertEquals(0, vigentes().size());
    }

    @Test
    void anularUnBorradorNoAvisaNada() {
        borrador(30000);
        assertEquals(1, red.revertir("MENSUAL", LIQ, "LIQUIDACION_ANULADA"));
        assertEquals(0, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO));
        assertEquals(0, mensajes(VentaRedDescuentos.DESCUENTO_REVERTIDO));
        assertEquals(0, vigentes().size());
    }

    @Test
    void elDescuentoManualSeAvisaEnElActo() {
        jdbc.update("update convenio.empresa_par set liquida_en_sistema = false where id = ?", PAR);
        assertEquals(1, red.descuentoManual(PAR, PERIODO, null));
        assertEquals(1, mensajes(VentaRedDescuentos.DESCUENTO_APLICADO));
        assertNotNull(vigentes().get(0).get("avisado_en"));
    }
}
