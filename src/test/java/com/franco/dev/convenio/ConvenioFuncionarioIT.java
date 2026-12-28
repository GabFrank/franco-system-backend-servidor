package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.franco.dev.FrancoSystemsApplication;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.service.personas.FuncionarioService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.support.HttpRequestWrapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F3 punta a punta entre DOS instancias del central (#746): Bodega (contexto del test, alpha_it) es la EMPLEADORA y
 * Farmacia (segundo contexto, alpha_farmacia_it) la ACREEDORA. HTTP real entre las dos por la bandeja.
 *
 * NO corre en CI: -Dit.convenio.db2=jdbc:postgresql://.../alpha_farmacia_it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "convenio.red.enabled=true", "convenio.propio.nombre=Bodega IT", "convenio.propio.ruc=80011111-1",
        "convenio.bandeja.demora-inicial-ms=3600000", "convenio.vencidos.demora-inicial-ms=3600000"})
@ActiveProfiles({"dev", "user-dev"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.convenio.db2", matches = "jdbc:.*")
class ConvenioFuncionarioIT {

    static {
        graphql.parser.ParserOptions.setDefaultSdlParserOptions(graphql.parser.ParserOptions.getDefaultSdlParserOptions()
                .transform(b -> b.maxTokens(500_000)));
        graphql.parser.ParserOptions.setDefaultParserOptions(graphql.parser.ParserOptions.getDefaultParserOptions()
                .transform(b -> b.maxTokens(500_000)));
        graphql.parser.ParserOptions.setDefaultOperationParserOptions(graphql.parser.ParserOptions.getDefaultOperationParserOptions()
                .transform(b -> b.maxTokens(500_000)));
    }

    static final long PAR_EN_BODEGA = 900002L;   // Farmacia vista desde Bodega
    static final long PAR_EN_FARMACIA = 900001L; // Bodega vista desde Farmacia
    static final long PAR_OTRA_EN_FARMACIA = 900003L; // una tercera empleadora (Don Franco) vista desde Farmacia
    // Documentos de prueba: 7788990xx (no existen en las copias de alpha).

    @LocalServerPort private int puertoBodega;
    @Autowired private JdbcTemplate bJdbc;
    @Autowired private BandejaSalidaService bBandeja;
    @Autowired private EmpresaParService bEmpresas;
    @Autowired private ConvenioConfig bConfig;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PlatformTransactionManager bTx;
    @Autowired private ConvenioTokenService bTokens;
    @Autowired private FuncionarioService bFuncionarios;
    @Autowired private ConvenioFuncionarioEmisor bEmisor;

    private ConfigurableApplicationContext farmacia;
    private int puertoFarmacia;
    private JdbcTemplate fJdbc;
    private ConvenioFuncionarioReceptor fReceptor;
    private Long grupoF;
    private Long grupoAjenoF;

    @BeforeAll
    void levantarFarmacia() {
        String url = System.getProperty("it.convenio.db2");
        farmacia = new SpringApplicationBuilder(FrancoSystemsApplication.class)
                .profiles("dev", "user-dev")
                .initializers(ctx -> ctx.getBeanFactory().registerSingleton("sinClasesDeTest", new ConvenioDeudaIT.SinClasesDeTest()))
                .run("--server.port=0", "--spring.jpa.properties.hibernate.search.backend.directory.root=/estacion/tmp/lucene-farmacia-it",
                        "--spring.datasource.url=" + url, "--spring.flyway.url=" + url,
                        "--convenio.red.enabled=true", "--convenio.propio.nombre=Farmacia IT", "--convenio.propio.ruc=80022222-2",
                        "--convenio.bandeja.demora-inicial-ms=3600000", "--convenio.vencidos.demora-inicial-ms=3600000",
                        "--spring.jmx.enabled=false", "--spring.application.admin.enabled=false");
        puertoFarmacia = ((WebServerApplicationContext) farmacia).getWebServer().getPort();
        fJdbc = farmacia.getBean(JdbcTemplate.class);
        fReceptor = farmacia.getBean(ConvenioFuncionarioReceptor.class);
    }

    @AfterAll
    void bajarFarmacia() {
        if (farmacia != null) farmacia.close();
    }

    @BeforeEach
    void pares() {
        limpiar();
        grupoF = fJdbc.queryForObject("insert into personas.grupo_convenio (nombre, limite_credito, activo) values ('IT FUNCIONARIOS BODEGA', 500000, true) returning id", Long.class);
        grupoAjenoF = fJdbc.queryForObject("insert into personas.grupo_convenio (nombre, limite_credito, activo) values ('IT CONVENIO AJENO', 300000, true) returning id", Long.class);
        bJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo)"
                + " values (?, 'Farmacia IT', '80022222-2', 'https://farmacia.invalid', 'AMBAS', true)", PAR_EN_BODEGA);
        fJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, grupo_convenio_id, limite_credito_alta)"
                + " values (?, 'Bodega IT', '80011111-1', 'https://bodega.invalid', 'AMBAS', true, ?, 400000)", PAR_EN_FARMACIA, grupoF);
        fJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, grupo_convenio_id, limite_credito_alta)"
                + " values (?, 'Don Franco IT', '80033333-3', 'https://donfranco.invalid', 'EMPLEADORA', true, null, 700000)", PAR_OTRA_EN_FARMACIA);
        String claveParaFarmacia = farmacia.getBean(ConvenioTokenService.class).emitir(PAR_EN_FARMACIA, "it");
        String claveParaBodega = bTokens.emitir(PAR_EN_BODEGA, "it");
        System.setProperty("CONVENIO_PAR_" + PAR_EN_BODEGA + "_TOKEN", claveParaFarmacia);
        System.setProperty("CONVENIO_PAR_" + PAR_EN_FARMACIA + "_TOKEN", claveParaBodega);
    }

    @AfterEach
    void limpiar() {
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            j.update("delete from convenio.adhesion where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from convenio.vinculo where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from convenio.cliente_previo where cliente_id in (select c.id from personas.cliente c join personas.persona p on p.id = c.persona_id where (p.documento like '778899%' or p.documento like '778.899.%'))");
            j.update("delete from personas.cliente_grupo_convenio where grupo_convenio_id in (select id from personas.grupo_convenio where nombre like 'IT %')");
            j.update("delete from personas.cliente_grupo_convenio where cliente_id in (select c.id from personas.cliente c join personas.persona p on p.id = c.persona_id where (p.documento like '778899%' or p.documento like '778.899.%'))");
            j.update("delete from convenio.recibido where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from convenio.bandeja_salida where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from convenio.auditoria_llamada where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from convenio.token_tecnico where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from convenio.empresa_par where id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, PAR_OTRA_EN_FARMACIA);
            j.update("delete from personas.grupo_convenio where nombre like 'IT %'");
            j.update("delete from convenio.funcionario_version where funcionario_id in (select f.id from personas.funcionario f join personas.persona p on p.id = f.persona_id where (p.documento like '778899%' or p.documento like '778.899.%'))");
            j.update("delete from personas.funcionario where persona_id in (select id from personas.persona where (documento like '778899%' or documento like '778.899.%'))");
            j.update("delete from personas.cliente where persona_id in (select id from personas.persona where (documento like '778899%' or documento like '778.899.%'))");
            j.update("delete from personas.persona where (documento like '778899%' or documento like '778.899.%')");
        }
    }

    // ---- ayudas ----

    private int bodegaEnvia() {
        RestTemplate rt = new RestTemplate(new SimpleClientHttpRequestFactory());
        rt.getInterceptors().add((req, body, exec) -> exec.execute(new HttpRequestWrapper(req) {
            @Override
            public URI getURI() {
                return URI.create("http://localhost:" + puertoFarmacia + req.getURI().getPath());
            }
        }, body));
        return new ConvenioBandejaScheduler(bConfig, bBandeja, bEmpresas, new ConvenioParCliente(rt, objectMapper, bConfig)).procesar(50);
    }

    private <T> T enBodega(java.util.function.Supplier<T> s) {
        return new TransactionTemplate(bTx).execute(st -> s.get());
    }

    private <T> T enFarmacia(java.util.function.Supplier<T> s) {
        return new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class)).execute(st -> s.get());
    }

    private Long funcionarioBodega(String documento, String nombre) {
        Long pid = bJdbc.queryForObject("insert into personas.persona (nombre, documento) values (?,?) returning id", Long.class, nombre, documento);
        return bJdbc.queryForObject("insert into personas.funcionario (persona_id, activo, fecha_ingreso) values (?, true, now()) returning id", Long.class, pid);
    }

    private Long clienteFarmacia(String documento, String nombre, String tipo, long credito) {
        Long pid = fJdbc.queryForObject("insert into personas.persona (nombre, documento) values (?,?) returning id", Long.class, nombre, documento);
        return fJdbc.queryForObject("insert into personas.cliente (persona_id, credito, tipo, activo) values (?,?,cast(? as personas.tipo_cliente),true) returning id",
                Long.class, pid, credito, tipo);
    }

    private void adherir(Long funcionarioId, String tipo) {
        enBodega(() -> bEmisor.guardarAdhesion(funcionarioId, PAR_EN_BODEGA, tipo, true, "FORM-" + funcionarioId, null));
    }

    private void cambiarActivo(Long funcionarioId, boolean activo) {
        enBodega(() -> {
            Funcionario f = bFuncionarios.findById(funcionarioId).get();
            f.setActivo(activo);
            if (!activo) f.setFechaEgreso(java.time.LocalDateTime.now());
            return bFuncionarios.save(f);
        });
    }

    private Map<String, Object> vinculo(String idRemoto) {
        return fJdbc.queryForMap("select * from convenio.vinculo where empresa_par_id = ? and id_remoto = ?", PAR_EN_FARMACIA, idRemoto);
    }

    private Map<String, Object> cliente(Long id) {
        return fJdbc.queryForMap("select tipo::text as tipo, credito, activo from personas.cliente where id = ?", id);
    }

    private static void credito(long esperado, Map<String, Object> c) {
        assertEquals(0, BigDecimal.valueOf(esperado).compareTo(new BigDecimal(c.get("credito").toString())), "crédito " + c.get("credito"));
    }

    private boolean enGrupo(Long clienteId, Long grupo) {
        return fJdbc.queryForObject("select count(*) from personas.cliente_grupo_convenio where cliente_id = ? and grupo_convenio_id = ?",
                Integer.class, clienteId, grupo) > 0;
    }

    private String recibirEnFarmacia(long par, String tipo, Map<String, Object> payload) throws Exception {
        String json = objectMapper.writeValueAsString(payload);
        return enFarmacia(() -> farmacia.getBean(ConvenioRecepcionService.class).recibir(par, UUID.randomUUID(), tipo, json));
    }

    // ---- 1, 10: alta COMPLETA nueva; sin adhesión no sale nada ----
    @Test
    void altaNuevaCreaConveniadoEnElGrupoYSinAdhesionNoSaleNada() {
        Long f = funcionarioBodega("778899001", "IT JUAN PEREZ");
        cambiarActivo(f, false);
        cambiarActivo(f, true);
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ?", Integer.class, PAR_EN_BODEGA),
                "sin adhesión no viaja nada");
        adherir(f, "COMPLETA");
        assertEquals(1, bodegaEnvia());
        Map<String, Object> v = vinculo(String.valueOf(f));
        assertEquals("ACTIVO", v.get("estado"));
        assertEquals("778899001", v.get("documento_canonico"));
        Long cid = ((Number) v.get("cliente_id")).longValue();
        Map<String, Object> c = cliente(cid);
        assertEquals("CONVENIADO", c.get("tipo"));
        credito(400000, c);
        assertTrue(enGrupo(cid, grupoF));
        // payload mínimo: sin sueldo ni cargo ni contacto
        String payload = bJdbc.queryForObject("select payload::text from convenio.bandeja_salida where empresa_par_id = ? order by id desc limit 1", String.class, PAR_EN_BODEGA);
        assertFalse(payload.contains("sueldo") || payload.contains("cargo") || payload.contains("telefono"), payload);
    }

    // ---- 2: persona existente NORMAL con crédito propio y CI con puntos; alta y baja → recupera su crédito ----
    @Test
    void clienteExistenteConCreditoPropioLoRecuperaEnLaBaja() {
        Long cid = clienteFarmacia("778.899.002", "IT ANA GOMEZ", "NORMAL", 900000);
        Long f = funcionarioBodega("778899002", "IT ANA GOMEZ");
        adherir(f, "COMPLETA");
        assertEquals(1, bodegaEnvia());
        Map<String, Object> v = vinculo(String.valueOf(f));
        assertEquals(cid, ((Number) v.get("cliente_id")).longValue(), "reutiliza el cliente, no duplica");
        credito(900000, cliente(cid)); // el alta nunca baja el crédito
        assertEquals("CONVENIADO", cliente(cid).get("tipo"));
        cambiarActivo(f, false);
        assertEquals(1, bodegaEnvia());
        assertEquals("BAJA", vinculo(String.valueOf(f)).get("estado"));
        Map<String, Object> c = cliente(cid);
        credito(900000, c);
        assertEquals("NORMAL", c.get("tipo"));
        assertFalse(enGrupo(cid, grupoF));
    }

    // ---- 3, 4: relleno, duplicado, par sin grupo, funcionario propio → a revisar sin tocar ----
    @Test
    void casosDudososQuedanARevisarSinTocarClientes() throws Exception {
        Integer clientesAntes = fJdbc.queryForObject("select count(*) from personas.cliente", Integer.class);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("idRemoto", "91001"); p.put("tipoDoc", "CI"); p.put("documento", "123123"); p.put("nombre", "IT RELLENO"); p.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", p);
        assertEquals(Boolean.TRUE, vinculo("91001").get("requiere_revision"));

        clienteFarmacia("778899003", "IT DUP UNO", "NORMAL", 0);
        clienteFarmacia("778.899.003", "IT DUP DOS", "NORMAL", 0);
        p.put("idRemoto", "91002"); p.put("documento", "778899003");
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", p);
        assertEquals("A_REVISAR", vinculo("91002").get("estado"));

        // funcionario propio de Farmacia
        Long pid = fJdbc.queryForObject("insert into personas.persona (nombre, documento) values ('IT PROPIO','778899004') returning id", Long.class);
        Long cProp = fJdbc.queryForObject("insert into personas.cliente (persona_id, credito, tipo, activo) values (?,250000,'FUNCIONARIO',true) returning id", Long.class, pid);
        fJdbc.update("insert into personas.funcionario (persona_id, activo) values (?, true)", pid);
        p.put("idRemoto", "91003"); p.put("documento", "778899004");
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", p);
        assertEquals(Boolean.TRUE, vinculo("91003").get("requiere_revision"));
        assertEquals("FUNCIONARIO", cliente(cProp).get("tipo"));
        credito(250000, cliente(cProp));

        // par sin grupo
        Map<String, Object> q = new LinkedHashMap<>(p);
        q.put("idRemoto", "91004"); q.put("documento", "778899005");
        recibirEnFarmacia(PAR_OTRA_EN_FARMACIA, "FUNC_ALTA", q);
        assertEquals(Boolean.TRUE, fJdbc.queryForObject("select requiere_revision from convenio.vinculo where empresa_par_id = ? and id_remoto = '91004'",
                Boolean.class, PAR_OTRA_EN_FARMACIA));
        assertEquals(clientesAntes + 3, fJdbc.queryForObject("select count(*) from personas.cliente", Integer.class),
                "solo los 3 clientes creados por el test; la red no creó ninguno");
    }

    // ---- 5, 15: egreso por el legajo → baja el mismo día; venta a crédito abierta sigue ahí ----
    @Test
    void egresoDaDeBajaElMismoDiaYConservaLasVentasAbiertas() {
        Long f = funcionarioBodega("778899006", "IT EGRESO");
        adherir(f, "COMPLETA");
        bodegaEnvia();
        Long cid = ((Number) vinculo(String.valueOf(f)).get("cliente_id")).longValue();
        cambiarActivo(f, false);
        assertEquals(1, bodegaEnvia());
        Map<String, Object> v = vinculo(String.valueOf(f));
        assertEquals("BAJA", v.get("estado"));
        assertEquals(java.time.LocalDate.now(), ((java.sql.Timestamp) v.get("fecha_baja")).toLocalDateTime().toLocalDate());
        credito(0, cliente(cid));
        assertEquals(true, cliente(cid).get("activo"), "el cliente no se desactiva: puede tener deuda");
        String pb = bJdbc.queryForObject("select payload::text from convenio.bandeja_salida where tipo = 'FUNC_BAJA' order by id desc limit 1", String.class);
        assertFalse(pb.contains("IT EGRESO") || pb.contains("778899006"), "la baja no lleva nombre ni documento: " + pb);
    }

    // ---- 6: carga inicial de la fase 0 en las dos puntas, sin viajar datos ----
    @Test
    void cargaInicialDejaSinCreditoALosEgresadosYLuegoLaBajaEsAutomatica() {
        Long cEgr = clienteFarmacia("778899010", "IT EGRESADO FASE0", "CONVENIADO", 600000);
        Long cAct = clienteFarmacia("778.899.011", "IT ACTIVO FASE0", "CONVENIADO", 600000);
        Long cPropio = clienteFarmacia("778899012", "IT EGRESADO CON PROPIO", "CONVENIADO", 600000);
        Long fEgr = funcionarioBodega("778899010", "IT EGRESADO FASE0");
        Long fAct = funcionarioBodega("778899011", "IT ACTIVO FASE0");
        Long fPropio = funcionarioBodega("778899012", "IT EGRESADO CON PROPIO");
        bJdbc.update("update personas.funcionario set activo = false where id in (?,?)", fEgr, fPropio);
        List<Map<String, Object>> filas = new ArrayList<>();
        filas.add(fila(cEgr, fEgr, "778899010", "BAJA", null));
        filas.add(fila(cAct, fAct, "778.899.011", "ACTIVO", null));
        filas.add(fila(cPropio, fPropio, "778899012", "BAJA", "200000"));
        filas.add(fila(cAct, 99999L, "9999999", "ACTIVO", null)); // documento que no coincide
        // dry-run: no escribe
        List<Map<String, Object>> prueba = enFarmacia(() -> fReceptor.importar(PAR_EN_FARMACIA, filas, true));
        assertTrue(prueba.get(3).get("resultado").toString().startsWith("ERROR"));
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.vinculo where empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
        Integer enviosAntes = bJdbc.queryForObject("select count(*) from convenio.bandeja_salida", Integer.class);
        enFarmacia(() -> fReceptor.importar(PAR_EN_FARMACIA, filas, false));
        credito(0, cliente(cEgr));
        credito(200000, cliente(cPropio));
        credito(600000, cliente(cAct));
        assertTrue(enGrupo(cAct, grupoF));
        assertFalse(enGrupo(cEgr, grupoF));
        enBodega(() -> bEmisor.importarAdhesionesSoloBaja(PAR_EN_BODEGA, Arrays.asList(fEgr, fAct, fPropio), "FASE0:cruce-08-12", null));
        assertEquals(enviosAntes, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida", Integer.class), "la importación no manda nada");
        // SOLO_BAJA: un alta no sale
        assertEquals(0, enBodega(() -> bEmisor.emitirAltas(fAct, null)));
        // egresa uno de los activos → baja automática
        cambiarActivo(fAct, false);
        assertEquals(1, bodegaEnvia());
        credito(0, cliente(cAct));
        assertEquals("BAJA", vinculo(String.valueOf(fAct)).get("estado"));
    }

    private static Map<String, Object> fila(Long cliente, Long idRemoto, String doc, String estado, String propio) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("clienteId", String.valueOf(cliente)); // como llega por GraphQL (ID = texto)
        m.put("idRemoto", String.valueOf(idRemoto));
        m.put("tipoDoc", "CI");
        m.put("documento", doc);
        m.put("estado", estado);
        if (propio != null) m.put("creditoPropio", propio);
        return m;
    }

    // ---- 6b, 17: conciliación con la consulta de estado; ids sin adhesión no devuelven nada ----
    @Test
    void conciliacionDaDeBajaAlQueEgresoDespuesDelCruceYNoRevelaSinAdhesion() {
        Long cid = clienteFarmacia("778899020", "IT EGRESO TARDIO", "CONVENIADO", 500000);
        Long fid = funcionarioBodega("778899020", "IT EGRESO TARDIO");
        enFarmacia(() -> fReceptor.importar(PAR_EN_FARMACIA, Collections.singletonList(fila(cid, fid, "778899020", "ACTIVO", null)), false));
        enBodega(() -> bEmisor.importarAdhesionesSoloBaja(PAR_EN_BODEGA, Collections.singletonList(fid), "FASE0", null));
        // egresó sin pasar por save (antes de la importación): solo la conciliación lo ve
        bJdbc.update("update personas.funcionario set activo = false, fecha_egreso = now() where id = ?", fid);
        List<Map<String, Object>> est = bEmisor.estadoParaPar(PAR_EN_BODEGA, Arrays.asList(String.valueOf(fid), "123456789"));
        assertEquals("INACTIVO", est.get(0).get("estado"));
        assertEquals("SIN_ADHESION", est.get(1).get("estado"));
        assertNull(est.get(1).get("fechaEgreso"));
        int n = enFarmacia(() -> fReceptor.conciliar(PAR_EN_FARMACIA, est));
        assertEquals(1, n);
        credito(0, cliente(cid));
    }

    // ---- 7: desordenados ----
    @Test
    void bajaQueLlegaAntesQueUnAltaViejaGana() throws Exception {
        Map<String, Object> baja = new LinkedHashMap<>();
        baja.put("idRemoto", "92001"); baja.put("version", 3); baja.put("fechaEgreso", "2026-12-01");
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_BAJA", baja);
        Map<String, Object> alta = new LinkedHashMap<>();
        alta.put("idRemoto", "92001"); alta.put("tipoDoc", "CI"); alta.put("documento", "778899030"); alta.put("nombre", "IT VIEJA"); alta.put("version", 2);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", alta);
        assertEquals("BAJA", vinculo("92001").get("estado"));
        assertEquals(0, fJdbc.queryForObject("select count(*) from personas.persona where documento = '778899030'", Integer.class));
    }

    // ---- 8: corte de red: reintenta y no duplica ----
    @Test
    void corteDeRedReintentaSinDuplicar() {
        Long f = funcionarioBodega("778899040", "IT CORTE");
        adherir(f, "COMPLETA");
        RestTemplate muerto = new RestTemplate(new SimpleClientHttpRequestFactory());
        muerto.getInterceptors().add((req, body, exec) -> exec.execute(new HttpRequestWrapper(req) {
            @Override
            public URI getURI() {
                return URI.create("http://localhost:9/graphql");
            }
        }, body));
        assertEquals(0, new ConvenioBandejaScheduler(bConfig, bBandeja, bEmpresas, new ConvenioParCliente(muerto, objectMapper, bConfig)).procesar(50));
        bJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ?", PAR_EN_BODEGA);
        assertEquals(1, bodegaEnvia());
        // reenvío del mismo uuid (entrega al menos una vez) → DUPLICADO
        Map<String, Object> e = bJdbc.queryForMap("select uuid::text as uuid, tipo, payload::text as payload from convenio.bandeja_salida where empresa_par_id = ?", PAR_EN_BODEGA);
        String r = enFarmacia(() -> farmacia.getBean(ConvenioRecepcionService.class).recibir(PAR_EN_FARMACIA, UUID.fromString(e.get("uuid").toString()),
                e.get("tipo").toString(), e.get("payload").toString()));
        assertEquals(ConvenioRecepcionService.DUPLICADO, r);
        assertEquals(1, fJdbc.queryForObject("select count(*) from personas.persona where documento = '778899040'", Integer.class));
    }

    // ---- 9: reingreso con id nuevo y mismo documento → mismo vínculo; reingreso con el mismo id → ACTIVO ----
    @Test
    void reingresoReactivaElMismoVinculo() throws Exception {
        Map<String, Object> alta = new LinkedHashMap<>();
        alta.put("idRemoto", "93001"); alta.put("tipoDoc", "CI"); alta.put("documento", "778899050"); alta.put("nombre", "IT REINGRESO"); alta.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", alta);
        Long cid = ((Number) vinculo("93001").get("cliente_id")).longValue();
        alta.put("idRemoto", "93002"); alta.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", alta);
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.vinculo where empresa_par_id = ? and documento_canonico = '778899050'", Integer.class, PAR_EN_FARMACIA));
        assertEquals(cid, ((Number) vinculo("93002").get("cliente_id")).longValue());
        Map<String, Object> baja = new LinkedHashMap<>();
        baja.put("idRemoto", "93002"); baja.put("version", 2); baja.put("fechaEgreso", "2026-12-05");
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_BAJA", baja);
        credito(0, cliente(cid));
        alta.put("version", 3);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", alta);
        assertEquals("ACTIVO", vinculo("93002").get("estado"));
        credito(400000, cliente(cid));
    }

    // ---- 11: red apagada: la baja se encola, el alta no; par inactiva: nada ----
    @Test
    void conLaRedApagadaLaBajaSeEncolaYElAltaNo() {
        Long f = funcionarioBodega("778899060", "IT APAGADA");
        adherir(f, "COMPLETA");
        bodegaEnvia();
        ConvenioConfig apagada = new ConvenioConfig(false, farmacia.getEnvironment());
        ConvenioFuncionarioEmisor emisorApagado = new ConvenioFuncionarioEmisor(bJdbc, bBandeja, apagada);
        assertEquals(0, enBodega(() -> emisorApagado.emitirAltas(f, null)));
        assertEquals(1, enBodega(() -> emisorApagado.emitirBajas(f, null)));
        bJdbc.update("update convenio.empresa_par set activo = false where id = ?", PAR_EN_BODEGA);
        assertEquals(0, enBodega(() -> emisorApagado.emitirBajas(f, null)));
        bJdbc.update("update convenio.empresa_par set activo = true where id = ?", PAR_EN_BODEGA);
        // al prender, sale
        assertEquals(1, bodegaEnvia());
        assertEquals("BAJA", vinculo(String.valueOf(f)).get("estado"));
    }

    // ---- 12: concurrencia ----
    @Test
    void concurrenciaNoDuplicaYRespetaLaVersionMayor() throws Exception {
        fJdbc.update("update convenio.empresa_par set grupo_convenio_id = ? where id = ?", grupoAjenoF, PAR_OTRA_EN_FARMACIA);
        ExecutorService ex = Executors.newFixedThreadPool(6);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int k = i;
            fs.add(ex.submit(() -> {
                Map<String, Object> alta = new LinkedHashMap<>();
                // dos pares distintas con el mismo documento (Bodega y Don Franco, con grupo)
                long par = k % 2 == 0 ? PAR_EN_FARMACIA : PAR_OTRA_EN_FARMACIA;
                alta.put("idRemoto", "94" + k); alta.put("tipoDoc", "CI"); alta.put("documento", "778899070");
                alta.put("nombre", "IT CONCURRENTE"); alta.put("version", 1);
                return recibirEnFarmacia(par, "FUNC_ALTA", alta);
            }));
        }
        for (Future<?> f : fs) {
            try {
                f.get(60, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                // un alta puede chocar con el índice único por documento: la par reintenta (no aplicada)
            }
        }
        ex.shutdown();
        assertEquals(1, fJdbc.queryForObject("select count(*) from personas.persona where documento = '778899070'", Integer.class),
                "una sola persona aunque lleguen altas simultáneas desde dos pares");
        assertEquals(1, fJdbc.queryForObject("select count(*) from personas.cliente c join personas.persona p on p.id = c.persona_id where p.documento = '778899070'", Integer.class));
    }

    // ---- 13: dos convenios: la baja de una par mantiene el límite de la otra; 12b: baja A y alta B a la vez ----
    @Test
    void conDosConveniosLaBajaDeUnoMantieneElOtro() throws Exception {
        fJdbc.update("update convenio.empresa_par set grupo_convenio_id = ? where id = ?", grupoAjenoF, PAR_OTRA_EN_FARMACIA);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("idRemoto", "95001"); a.put("tipoDoc", "CI"); a.put("documento", "778899080"); a.put("nombre", "IT DOS CONVENIOS"); a.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", a);
        Long cid = ((Number) vinculo("95001").get("cliente_id")).longValue();
        Map<String, Object> b = new LinkedHashMap<>(a);
        b.put("idRemoto", "96001");
        recibirEnFarmacia(PAR_OTRA_EN_FARMACIA, "FUNC_ALTA", b);
        credito(700000, cliente(cid));
        // a la vez: baja de Bodega y baja + alta de Don Franco
        Map<String, Object> bajaA = new LinkedHashMap<>();
        bajaA.put("idRemoto", "95001"); bajaA.put("version", 2); bajaA.put("fechaEgreso", "2026-12-09");
        Map<String, Object> bajaB = new LinkedHashMap<>(bajaA);
        bajaB.put("idRemoto", "96001");
        Map<String, Object> altaB = new LinkedHashMap<>(b);
        altaB.put("version", 3);
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<String> f1 = ex.submit(() -> recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_BAJA", bajaA));
        Future<String> f2 = ex.submit(() -> {
            recibirEnFarmacia(PAR_OTRA_EN_FARMACIA, "FUNC_BAJA", bajaB);
            return recibirEnFarmacia(PAR_OTRA_EN_FARMACIA, "FUNC_ALTA", altaB);
        });
        f1.get(60, TimeUnit.SECONDS);
        f2.get(60, TimeUnit.SECONDS);
        ex.shutdown();
        Map<String, Object> c = cliente(cid);
        credito(700000, c); // queda solo Don Franco activo
        assertEquals("CONVENIADO", c.get("tipo"));
        assertFalse(enGrupo(cid, grupoF));
        assertTrue(enGrupo(cid, grupoAjenoF));
    }

    // ---- 12c: el receptor toma el lock de fila del cliente (par → cliente): con el cliente trabado por otra
    // transacción, la baja de la par A espera y se aplica recién al liberarlo ----
    @Test
    void elLockDeFilaDelClienteSerializaEventosDeParesDistintas() throws Exception {
        fJdbc.update("update convenio.empresa_par set grupo_convenio_id = ? where id = ?", grupoAjenoF, PAR_OTRA_EN_FARMACIA);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("idRemoto", "95101"); a.put("tipoDoc", "CI"); a.put("documento", "778899085"); a.put("nombre", "IT LOCK CLIENTE"); a.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", a);
        Long cid = ((Number) vinculo("95101").get("cliente_id")).longValue();
        ExecutorService ex = Executors.newFixedThreadPool(1);
        try (java.sql.Connection cn = fJdbc.getDataSource().getConnection()) {
            cn.setAutoCommit(false);
            try (java.sql.PreparedStatement ps = cn.prepareStatement("select id from personas.cliente where id = ? for update")) {
                ps.setLong(1, cid);
                ps.executeQuery();
            }
            Map<String, Object> bajaA = new LinkedHashMap<>();
            bajaA.put("idRemoto", "95101"); bajaA.put("version", 2); bajaA.put("fechaEgreso", "2026-12-09");
            Future<String> f1 = ex.submit(() -> recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_BAJA", bajaA));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> f1.get(3, TimeUnit.SECONDS),
                    "la baja tiene que esperar el lock de fila del cliente");
            assertEquals("ACTIVO", vinculo("95101").get("estado"));
            // mientras espera, la otra transacción le da un alta de la par B al mismo cliente
            try (java.sql.PreparedStatement ps = cn.prepareStatement("update personas.cliente set credito = 123 where id = ?")) {
                ps.setLong(1, cid);
                ps.executeUpdate();
            }
            cn.commit();
            f1.get(60, TimeUnit.SECONDS);
        } finally {
            ex.shutdown();
        }
        assertEquals("BAJA", vinculo("95101").get("estado"));
        credito(0, cliente(cid)); // recalculado después del commit ajeno: no queda el valor intermedio
    }

    // ---- 4: también es funcionario propio de la acreedora → a revisar, sin tocar su tipo ni su crédito ----
    @Test
    void funcionarioPropioQuedaARevisarSinTocarSuCliente() throws Exception {
        Long cid = clienteFarmacia("778899130", "IT PROPIO", "NORMAL", 250000);
        Long pid = fJdbc.queryForObject("select persona_id from personas.cliente where id = ?", Long.class, cid);
        fJdbc.update("insert into personas.funcionario (persona_id, activo, fecha_ingreso) values (?, true, now())", pid);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("idRemoto", "98001"); a.put("tipoDoc", "CI"); a.put("documento", "778899130"); a.put("nombre", "IT PROPIO"); a.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", a);
        Map<String, Object> v = vinculo("98001");
        assertEquals(true, v.get("requiere_revision"));
        assertEquals("También es funcionario propio de esta empresa", v.get("motivo_revision"));
        assertNull(v.get("cliente_id"));
        Map<String, Object> c = cliente(cid);
        assertEquals("NORMAL", c.get("tipo"));
        credito(250000, c);
        assertFalse(enGrupo(cid, grupoF));
    }

    // ---- 3: documento de relleno y par sin grupo → a revisar, sin crear clientes ----
    @Test
    void rellenoYParSinGrupoQuedanARevisar() throws Exception {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("idRemoto", "98101"); a.put("tipoDoc", "CI"); a.put("documento", "0"); a.put("nombre", "IT RELLENO"); a.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", a);
        assertEquals(true, vinculo("98101").get("requiere_revision"));
        assertNull(vinculo("98101").get("cliente_id"));
        fJdbc.update("update convenio.empresa_par set grupo_convenio_id = null where id = ?", PAR_EN_FARMACIA);
        Map<String, Object> b = new LinkedHashMap<>(a);
        b.put("idRemoto", "98102"); b.put("documento", "778899131"); b.put("nombre", "IT SIN GRUPO");
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", b);
        assertEquals("La empresa par no tiene grupo de convenio configurado", vinculo("98102").get("motivo_revision"));
        assertEquals(0, fJdbc.queryForObject("select count(*) from personas.persona where documento = '778899131'", Integer.class));
    }

    // ---- 10: adhesión SOLO_BAJA: el alta no viaja, la baja sí ----
    @Test
    void soloBajaMandaSoloBajas() {
        Long f = funcionarioBodega("778899140", "IT SOLO BAJA");
        adherir(f, "SOLO_BAJA");
        assertEquals(0, enBodega(() -> bEmisor.emitirAltas(f, null)));
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = 'FUNC_ALTA'", Integer.class, PAR_EN_BODEGA));
        cambiarActivo(f, false);
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = 'FUNC_BAJA'", Integer.class, PAR_EN_BODEGA));
    }

    // ---- 14: restaurar uno y todos (cliente que estaba en un grupo manual) ----
    @Test
    void restaurarDevuelveElClienteASuEstadoPrevio() throws Exception {
        Long cid = clienteFarmacia("778899090", "IT RESTAURAR", "VIP", 150000);
        fJdbc.update("insert into personas.cliente_grupo_convenio (cliente_id, grupo_convenio_id, principal) values (?,?,true)", cid, grupoAjenoF);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("idRemoto", "97001"); a.put("tipoDoc", "CI"); a.put("documento", "778899090"); a.put("nombre", "IT RESTAURAR"); a.put("version", 1);
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", a);
        credito(400000, cliente(cid));
        assertEquals("CONVENIADO", cliente(cid).get("tipo"));
        Map<String, Object> n = new LinkedHashMap<>(a);
        n.put("idRemoto", "97002"); n.put("documento", "778899091"); n.put("nombre", "IT CREADO POR LA RED");
        recibirEnFarmacia(PAR_EN_FARMACIA, "FUNC_ALTA", n);
        Long creado = ((Number) vinculo("97002").get("cliente_id")).longValue();
        assertEquals(2, enFarmacia(() -> fReceptor.restaurar(PAR_EN_FARMACIA, null)));
        Map<String, Object> c = cliente(cid);
        assertEquals("VIP", c.get("tipo"));
        credito(150000, c);
        assertTrue(enGrupo(cid, grupoAjenoF));
        assertFalse(enGrupo(cid, grupoF));
        Map<String, Object> cc = cliente(creado);
        credito(0, cc);
        assertEquals(false, cc.get("activo"));
    }

    // ---- 16: retiro de consentimiento: una sola baja, sin datos personales; después nada ----
    @Test
    void retiroDeAdhesionMandaUnaBajaYDespuesNada() {
        Long f = funcionarioBodega("778899100", "IT RETIRO");
        adherir(f, "COMPLETA");
        bodegaEnvia();
        enBodega(() -> bEmisor.guardarAdhesion(f, PAR_EN_BODEGA, "COMPLETA", false, null, null));
        assertEquals(1, bodegaEnvia());
        assertEquals("BAJA", vinculo(String.valueOf(f)).get("estado"));
        cambiarActivo(f, false);
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where estado = 'PENDIENTE' and empresa_par_id = ?", Integer.class, PAR_EN_BODEGA));
    }

    // ---- 15: si encolar falla, el egreso de RRHH vuelve atrás ----
    @Test
    void siEncolarFallaElEgresoNoQueda() {
        Long f = funcionarioBodega("778899110", "IT FALLA");
        adherir(f, "COMPLETA");
        bodegaEnvia();
        bJdbc.execute("alter table convenio.bandeja_salida add constraint it_falla check (tipo <> 'FUNC_BAJA') not valid");
        try {
            assertThrows(RuntimeException.class, () -> cambiarActivo(f, false));
            assertEquals(true, bJdbc.queryForObject("select activo from personas.funcionario where id = ?", Boolean.class, f));
        } finally {
            bJdbc.execute("alter table convenio.bandeja_salida drop constraint it_falla");
        }
    }

    // ---- 18: monitoreo ----
    @Test
    void bajaTrabadaMasDeCuatroHorasDisparaLaAlerta() {
        Long f = funcionarioBodega("778899120", "IT TRABADA");
        adherir(f, "COMPLETA");
        bJdbc.update("update convenio.bandeja_salida set creado_en = now() - interval '5 hours' where empresa_par_id = ?", PAR_EN_BODEGA);
        assertTrue(bEmisor.alertarTrabados() >= 1);
    }
}
