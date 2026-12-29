package com.franco.dev.convenio;

import com.franco.dev.domain.financiero.dto.ConvenioRedCompra;
import com.franco.dev.domain.financiero.dto.ConvenioRedCompras;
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

    private Map<String, ConvenioRedCompras> comprasIt(MisCreditosRedService s) {
        return s.comprasDePersona(persona).stream().filter(c -> c.getEmpresa().endsWith(" IT"))
                .collect(Collectors.toMap(ConvenioRedCompras::getEmpresa, c -> c));
    }

    @Test
    void comprasSumanLoMismoQueElUtilizado() {
        venta(PAR_RESTAURANTE, 40_000, "NO_DESCONTAR");
        MisCreditosRedService s = new MisCreditosRedService(jdbc, "https://farmacia-it.example.com/graphql");
        Map<String, ConvenioRedCompras> r = comprasIt(s);
        assertEquals(1, r.size(), "mismas empresas que la tarjeta: sin la vieja ni la sin adhesión");
        ConvenioRedCompras c = r.get("DON FRANCO IT");
        assertEquals(2, c.getTotal(), "VIGENTE y EN_RECLAMO; ANULADA y NO_DESCONTAR no");
        assertEquals(2, c.getCompras().size());
        double suma = c.getCompras().stream().mapToDouble(ConvenioRedCompra::getMonto).sum();
        assertEquals(deIt(s.dePersona(persona)).get("DON FRANCO IT").getUtilizado(), suma);
        assertTrue(c.getCompras().stream().anyMatch(x -> x.getMonto() == 80_000d && x.getMontoOriginal() == 200_000d),
                "pendiente = 200.000 − 120.000 vigente");
        assertTrue(c.getCompras().stream().allMatch(x -> x.getFecha().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[+-]\\d{2}:\\d{2}")),
                "fecha ISO con zona");
        assertTrue(c.getCompras().stream().allMatch(x -> x.getDetalle() == null));
    }

    @Test
    void comprasNoTraenOtroFuncionarioYDevuelvenElDetalle() {
        Long otro = jdbc.queryForObject("select id from personas.funcionario where id <> ? order by id limit 1", Long.class, funcionario);
        jdbc.update("insert into convenio.venta_red (uuid, rol, empresa_par_id, funcionario_id, fecha, periodo, monto_original, monto, estado,"
                + " hash_sha256) values (cast(? as uuid), 'EMPLEADORA', ?, ?, now(), '2026-12', 999, 999, 'VIGENTE', repeat('0', 64))",
                UUID.randomUUID().toString(), PAR_RESTAURANTE, otro);
        jdbc.update("update convenio.venta_red set detalle = cast(? as jsonb) where funcionario_id = ? and empresa_par_id = ? and estado = 'EN_RECLAMO'",
                "{\"items\":[{\"producto\":\"Milanesa\",\"cantidad\":1}]}", funcionario, PAR_RESTAURANTE);
        ConvenioRedCompras c = comprasIt(new MisCreditosRedService(jdbc, "")).get("DON FRANCO IT");
        assertEquals(2, c.getTotal(), "la del otro funcionario no entra");
        assertTrue(c.getCompras().stream().anyMatch(x -> x.getDetalle() != null && x.getDetalle().contains("Milanesa")));

        jdbc.update("update convenio.venta_red set detalle = jsonb_build_object('x', repeat('a', 20000)) where funcionario_id = ? and empresa_par_id = ?"
                + " and estado = 'EN_RECLAMO'", funcionario, PAR_RESTAURANTE);
        ConvenioRedCompras grande = comprasIt(new MisCreditosRedService(jdbc, "")).get("DON FRANCO IT");
        assertTrue(grande.getCompras().stream().allMatch(x -> x.getDetalle() == null), "más de 16 KB: no se manda cortado");
    }

    @Test
    void comprasSeCortanEnElTopeConElTotal() {
        for (int i = 0; i < MisCreditosRedService.TOPE_COMPRAS + 3; i++) venta(PAR_VIEJO, 1_000, "VIGENTE");
        ConvenioRedCompras c = comprasIt(new MisCreditosRedService(jdbc, "")).get("FARMACIA IT");
        assertEquals(MisCreditosRedService.TOPE_COMPRAS + 4, c.getTotal());
        assertEquals(MisCreditosRedService.TOPE_COMPRAS, c.getCompras().size());
    }

    @Test
    void comprasSinPersonaListaVacia() {
        assertTrue(new MisCreditosRedService(jdbc, "").comprasDePersona(null).isEmpty());
        assertTrue(new MisCreditosRedService(jdbc, "").comprasDePersona(-1L).isEmpty());
    }
}
