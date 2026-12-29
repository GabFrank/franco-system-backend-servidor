package com.franco.dev.convenio;

import com.franco.dev.domain.financiero.dto.ConvenioRemoto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Crédito de la red para la PWA (pwa #191) contra una base real con el esquema convenio. Todo en una transacción
 * que se deshace. NO corre en CI: -Dit.convenio.db=jdbc:postgresql://.../alpha_it -Dit.convenio.user=... -Dit.convenio.pass=...
 */
@EnabledIfSystemProperty(named = "it.convenio.db", matches = "jdbc:.*")
class MisCreditosRedIT {

    static final long PAR_RESTAURANTE = 990001L;
    static final long PAR_VIEJO = 990002L;    // mismo host que convenio.remoto.url: lo muestra la tarjeta vieja
    static final long PAR_SIN_ADHESION = 990003L;

    private SingleConnectionDataSource ds;
    private JdbcTemplate jdbc;
    private Long funcionario;
    private Long persona;

    @BeforeEach
    void preparar() throws Exception {
        ds = new SingleConnectionDataSource(System.getProperty("it.convenio.db"), System.getProperty("it.convenio.user", "franco"),
                System.getProperty("it.convenio.pass", ""), true);
        Connection c = ds.getConnection();
        c.setAutoCommit(false);
        jdbc = new JdbcTemplate(ds);
        Map<String, Object> f = jdbc.queryForMap("select id, persona_id from personas.funcionario where activo = true and persona_id is not null order by id limit 1");
        funcionario = ((Number) f.get("id")).longValue();
        persona = ((Number) f.get("persona_id")).longValue();
        par(PAR_RESTAURANTE, "DON FRANCO IT", "https://app.gourmet-it.com");
        par(PAR_VIEJO, "FARMACIA IT", "https://Farmacia-IT.example.com:8443/graphql");
        par(PAR_SIN_ADHESION, "SIN ADHESION IT", "https://otra-it.example.com");
        adhesion(PAR_RESTAURANTE);
        adhesion(PAR_VIEJO);
        limite(PAR_RESTAURANTE, 1_000_000);
        limite(PAR_VIEJO, 500_000);
        limite(PAR_SIN_ADHESION, 700_000); // límite sin adhesión activa: no aparece
        long v1 = venta(PAR_RESTAURANTE, 200_000, "VIGENTE");
        venta(PAR_RESTAURANTE, 50_000, "EN_RECLAMO");
        venta(PAR_RESTAURANTE, 80_000, "ANULADA");
        venta(PAR_VIEJO, 10_000, "VIGENTE");
        descuento(v1, 120_000, true);
        descuento(v1, 30_000, false); // revertido: no cuenta
    }

    @AfterEach
    void deshacer() throws Exception {
        ds.getConnection().rollback();
        ds.destroy();
    }

    private void par(long id, String nombre, String url) {
        jdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo) values (?, ?, ?, ?, 'AMBAS', true)",
                id, nombre, "8000" + id + "-1", url);
    }

    private void adhesion(long par) {
        jdbc.update("insert into convenio.adhesion (funcionario_id, empresa_par_id, tipo, activo, constancia) values (?, ?, 'COMPLETA', true, 'IT')",
                funcionario, par);
    }

    private void limite(long par, long monto) {
        jdbc.update("insert into convenio.limite_empleadora (funcionario_id, empresa_par_id, limite) values (?, ?, ?)", funcionario, par, monto);
    }

    private long venta(long par, long monto, String estado) {
        return jdbc.queryForObject("insert into convenio.venta_red (uuid, rol, empresa_par_id, funcionario_id, fecha, periodo, monto_original,"
                + " monto, estado, hash_sha256) values (cast(? as uuid), 'EMPLEADORA', ?, ?, now(), '2026-12', ?, ?, ?, repeat('0', 64)) returning id",
                Long.class, UUID.randomUUID().toString(), par, funcionario, monto, monto, estado);
    }

    private void descuento(long venta, long monto, boolean vigente) {
        jdbc.update("insert into convenio.venta_red_descuento (uuid, rol, venta_red_id, periodo, monto_descontado, remanente, vigente)"
                + " values (cast(? as uuid), 'EMPLEADORA', ?, '2026-12', ?, 0, ?)", UUID.randomUUID().toString(), venta, monto, vigente);
    }

    private Map<String, ConvenioRemoto> deIt(List<ConvenioRemoto> l) {
        return l.stream().filter(c -> c.getEmpresa().endsWith(" IT")).collect(Collectors.toMap(ConvenioRemoto::getEmpresa, c -> c));
    }

    @Test
    void limiteMenosLoPendienteYSinLaEmpresaDeLaTarjetaVieja() {
        Map<String, ConvenioRemoto> r = deIt(new MisCreditosRedService(jdbc, "https://farmacia-it.example.com/graphql").dePersona(persona));
        assertEquals(1, r.size(), "solo el restaurante: la vieja se omite por host y sin adhesión no aparece");
        ConvenioRemoto c = r.get("DON FRANCO IT");
        assertEquals(1_000_000d, c.getLimite());
        assertEquals(130_000d, c.getUtilizado(), "200.000 − 120.000 descontado + 50.000 en reclamo; anulada y revertido no cuentan");
    }

    @Test
    void sinConfiguracionViejaSeMuestranTodas() {
        Map<String, ConvenioRemoto> r = deIt(new MisCreditosRedService(jdbc, "").dePersona(persona));
        assertEquals(2, r.size());
        assertEquals(10_000d, r.get("FARMACIA IT").getUtilizado());
    }

    @Test
    void laEmpresaInactivaNoAparece() {
        jdbc.update("update convenio.empresa_par set activo = false where id = ?", PAR_RESTAURANTE);
        assertTrue(deIt(new MisCreditosRedService(jdbc, "").dePersona(persona)).containsKey("FARMACIA IT"));
        assertFalse(deIt(new MisCreditosRedService(jdbc, "").dePersona(persona)).containsKey("DON FRANCO IT"));
    }

    @Test
    void sinPersonaOSinFuncionarioListaVacia() {
        MisCreditosRedService s = new MisCreditosRedService(jdbc, "");
        assertTrue(s.dePersona(null).isEmpty());
        assertTrue(s.dePersona(-1L).isEmpty());
    }

    @Test
    void hostSinEsquemaPuertoNiRuta() {
        assertEquals("farmacia-api.frcsuite.com", MisCreditosRedService.host("https://Farmacia-API.frcsuite.com:443/graphql"));
        assertEquals("farmacia-api.frcsuite.com", MisCreditosRedService.host("farmacia-api.frcsuite.com"));
        assertNull(MisCreditosRedService.host(""));
        assertNull(MisCreditosRedService.host(null));
    }
}
