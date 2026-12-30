package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * El límite que asigna la empleadora manda sobre el crédito del cliente y no se pierde en los recálculos (#830).
 *
 * <p>Contra una base real con las tablas de convenio (bodega3 local), todo dentro de una transacción que se deshace.
 * NO corre en CI: {@code -Dit.convenio.db=jdbc:postgresql://localhost:5551/bodega3 -Dit.convenio.user=... -Dit.convenio.pass=...}</p>
 */
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.convenio.db", matches = "jdbc:.*")
class LimiteAsignadoIT {

    static final long PAR = 999930L;
    static final long OTRA_PAR = 999931L;
    static final String DOC = "778899930";

    private final ObjectMapper json = new ObjectMapper();
    private SingleConnectionDataSource ds;
    private DataSourceTransactionManager tx;
    private TransactionStatus status;
    private JdbcTemplate jdbc;
    private ConvenioFuncionarioReceptor receptor;
    private VentaRedService ventas;

    @BeforeEach
    void preparar() {
        ds = new SingleConnectionDataSource(System.getProperty("it.convenio.db"), System.getProperty("it.convenio.user"),
                System.getProperty("it.convenio.pass"), true);
        tx = new DataSourceTransactionManager(ds);
        status = tx.getTransaction(new DefaultTransactionDefinition());
        jdbc = new JdbcTemplate(ds);
        // La migración V313.3, por si la base todavía no la tiene (el DDL también se deshace).
        jdbc.execute("alter table convenio.vinculo add column if not exists limite_version bigint null");
        receptor = new ConvenioFuncionarioReceptor(jdbc, json);
        BandejaSalidaService bandeja = new BandejaSalidaService(jdbc, json);
        ventas = new VentaRedService(jdbc, bandeja, json, new VentaRedDescuentos(jdbc, bandeja), receptor, "80011111-1");
        for (long par : new long[]{PAR, OTRA_PAR}) {
            Long grupo = jdbc.queryForObject("insert into personas.grupo_convenio (nombre) values (?) returning id", Long.class, "IT 830 " + par);
            jdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, grupo_convenio_id, limite_credito_alta)"
                    + " values (?, ?, ?, 'https://par.invalid', 'AMBAS', true, ?, 400000)", par, "PAR IT " + par, par + "-9", grupo);
        }
    }

    @AfterEach
    void deshacer() {
        tx.rollback(status);
        ds.destroy();
    }

    private JsonNode nodo(String s) {
        try {
            return json.readTree(s.replace('\'', '"'));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void alta(long par, String id, int version) {
        receptor.recibir(par, "FUNC_ALTA", nodo("{'idRemoto':'" + id + "','tipoDoc':'CI','documento':'" + DOC + "','nombre':'IT LIMITE','version':" + version + "}"));
    }

    private void baja(long par, String id, int version) {
        receptor.recibir(par, "FUNC_BAJA", nodo("{'idRemoto':'" + id + "','version':" + version + ",'fechaEgreso':'2026-12-30'}"));
    }

    private void limite(long par, String id, long monto, long version) {
        ventas.recibir(par, UUID.randomUUID(), VentaRedService.LIMITE_ASIGNADO, nodo("{'idRemotoFuncionario':'" + id + "','limite':'" + monto
                + "','vigenteDesde':'2026-12-30'" + (version > 0 ? ",'version':" + version : "") + "}"));
    }

    private Map<String, Object> vinculo(long par, String id) {
        return jdbc.queryForMap("select * from convenio.vinculo where empresa_par_id = ? and id_remoto = ?", par, id);
    }

    private void credito(long esperado) {
        BigDecimal c = jdbc.queryForObject("select cast(c.credito as numeric) from personas.cliente c join personas.persona p on p.id = c.persona_id"
                + " where p.documento = ?", BigDecimal.class, DOC);
        assertEquals(0, BigDecimal.valueOf(esperado).compareTo(c), "crédito " + c + ", esperado " + esperado);
    }

    private void clienteConCreditoPropio(long monto) {
        Long persona = jdbc.queryForObject("insert into personas.persona (nombre, documento, creado_en) values ('IT LIMITE', ?, now()) returning id", Long.class, DOC);
        jdbc.update("insert into personas.cliente (persona_id, credito, tipo, activo) values (?, ?, 'NORMAL', true)", persona, monto);
    }

    @Test
    void elLimiteAsignadoSobreviveAUnAltaReenviada() {
        alta(PAR, "1", 1);
        credito(400000);
        limite(PAR, "1", 250000, 10);
        credito(250000);
        alta(PAR, "1", 2);
        credito(250000);
    }

    @Test
    void sobreviveALaResolucionManualYALaBajaDeOtraEmpresa() {
        alta(PAR, "1", 1);
        limite(PAR, "1", 900000, 10);
        Map<String, Object> v = vinculo(PAR, "1");
        receptor.resolver(((Number) v.get("id")).longValue(), ((Number) v.get("cliente_id")).longValue(), false, "it");
        credito(900000);
        alta(OTRA_PAR, "7", 1);
        credito(900000);
        baja(OTRA_PAR, "7", 2);
        credito(900000);
    }

    @Test
    void laEmpleadoraSubeYBajaAunqueElClienteTengaCreditoPropio() {
        clienteConCreditoPropio(1000000);
        alta(PAR, "1", 1);
        credito(1000000); // nadie asignó: vale el mayor
        limite(PAR, "1", 500000, 10);
        credito(500000);
        limite(PAR, "1", 1500000, 11);
        credito(1500000);
        limite(PAR, "1", 0, 12);
        credito(0);
        baja(PAR, "1", 2);
        credito(1000000); // sin convenio vuelve el propio
    }

    @Test
    void unLimiteQueLlegaDespuesDeLaBajaNoDaCredito() {
        alta(PAR, "1", 1);
        baja(PAR, "1", 2);
        limite(PAR, "1", 700000, 10);
        credito(0);
        alta(PAR, "1", 3); // reingresa con el mismo legajo: el límite guardado vale
        credito(700000);
    }

    @Test
    void unReintentoViejoNoPisaElLimiteNuevo() {
        alta(PAR, "1", 1);
        limite(PAR, "1", 200000, 20);
        limite(PAR, "1", 500000, 10);
        credito(200000);
        limite(PAR, "1", 300000, 0); // una par que todavía no manda versión
        credito(300000);
    }

    @Test
    void conOtroLegajoElLimiteAnteriorNoVale() {
        alta(PAR, "1", 1);
        limite(PAR, "1", 900000, 10);
        alta(PAR, "2", 1);
        credito(400000);
        assertNull(vinculo(PAR, "2").get("limite_asignado"));
    }

    @Test
    void conDosEmpleadorasRigeElLimiteMayor() {
        alta(PAR, "1", 1);
        alta(OTRA_PAR, "7", 1);
        limite(PAR, "1", 300000, 10);
        limite(OTRA_PAR, "7", 100000, 10);
        credito(300000);
        baja(PAR, "1", 2);
        credito(100000);
    }

    @Test
    void cadaEmpresaSoloVeElCreditoDeSusFuncionarios() {
        alta(PAR, "1", 1);
        limite(PAR, "1", 250000, 10);
        List<Map<String, Object>> r = receptor.creditosParaPar(PAR, Arrays.asList("1", "99"));
        assertEquals(1, r.size());
        assertEquals("250000", r.get(0).get("credito"));
        assertEquals("ACTIVO", r.get(0).get("estado"));
        assertTrue(receptor.creditosParaPar(OTRA_PAR, Arrays.asList("1")).isEmpty());
    }

    @Test
    void laEmpleadoraVeElCreditoYLosEnviosSalenEnOrden() {
        Long f = jdbc.queryForObject("select min(id) from personas.funcionario where activo", Long.class);
        jdbc.update("insert into convenio.adhesion (funcionario_id, empresa_par_id, tipo, activo, constancia) values (?, ?, 'SOLO_BAJA', true, 'IT')", f, PAR);
        ventas.asignarLimite(PAR, f, new BigDecimal("500000"), null, null);
        ventas.asignarLimite(PAR, f, new BigDecimal("200000"), null, null);
        List<Long> versiones = jdbc.queryForList("select cast(payload->>'version' as bigint) from convenio.bandeja_salida"
                + " where empresa_par_id = ? order by id", Long.class, PAR);
        assertEquals(2, versiones.size());
        assertTrue(versiones.get(1) > versiones.get(0));

        ConvenioParCliente par = mock(ConvenioParCliente.class);
        when(par.ejecutar(eq(PAR), anyString(), anyString(), anyMap())).thenReturn(
                nodo("{'convenioCreditoFuncionarios':[{'idRemoto':'" + f + "','estado':'ACTIVO','credito':'800000'}]}"));
        Map<String, Object> fila = fila(new LimiteRedService(jdbc, par).listar());
        assertEquals("800000", fila.get("credito_actual"));
        assertEquals("200000", fila.get("limite_asignado"));
        assertEquals("PENDIENTE", fila.get("envio"));
        assertFalse(fila.containsKey("url_api"));

        ConvenioParCliente caida = mock(ConvenioParCliente.class);
        when(caida.ejecutar(anyLong(), anyString(), anyString(), anyMap())).thenThrow(new IllegalStateException("sin conexión"));
        LimiteRedService.Limites r = new LimiteRedService(jdbc, caida).listar();
        assertTrue(r.getAviso().contains("PAR IT " + PAR));
        assertNull(fila(r).get("credito_actual"));
        assertEquals("200000", fila(r).get("limite_asignado"));
    }

    private static Map<String, Object> fila(LimiteRedService.Limites r) {
        return r.getFilas().stream()
                .filter(m -> ((Number) m.get("empresa_par_id")).longValue() == PAR).findFirst().get();
    }
}
