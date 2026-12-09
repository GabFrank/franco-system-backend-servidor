package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.franco.dev.FrancoSystemsApplication;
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
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F4 punta a punta entre DOS instancias del central (#746): Farmacia (segundo contexto, alpha_farmacia_it) es la
 * ACREEDORA (vendió a crédito) y Bodega (contexto del test, alpha_it) la EMPLEADORA. HTTP real por la bandeja.
 *
 * NO corre en CI: -Dit.convenio.db2=jdbc:postgresql://.../alpha_farmacia_it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "convenio.red.enabled=true", "convenio.propio.nombre=Bodega IT", "convenio.propio.ruc=80011111-1",
        "convenio.bandeja.demora-inicial-ms=3600000", "convenio.vencidos.demora-inicial-ms=3600000"})
@ActiveProfiles({"dev", "user-dev"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.convenio.db2", matches = "jdbc:.*")
class ConvenioLoteIT {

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
    static final long SUC = 1L; // ids explícitos (max+1): la secuencia de la copia va atrás de los datos replicados
    // Documentos de prueba: 7788994xx.

    @LocalServerPort private int puertoBodega;
    @Autowired private JdbcTemplate bJdbc;
    @Autowired private BandejaSalidaService bBandeja;
    @Autowired private EmpresaParService bEmpresas;
    @Autowired private ConvenioConfig bConfig;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PlatformTransactionManager bTx;
    @Autowired private ConvenioTokenService bTokens;
    @Autowired private CierreConvenioService bCierres;
    @Autowired private ConvenioLoteDescuentos bDescuentos;

    private ConfigurableApplicationContext farmacia;
    private int puertoFarmacia;
    private JdbcTemplate fJdbc;
    private CierreConvenioService fCierres;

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
        fCierres = farmacia.getBean(CierreConvenioService.class);
    }

    @AfterAll
    void bajarFarmacia() {
        if (farmacia != null) farmacia.close();
    }

    @BeforeEach
    void pares() {
        limpiar();
        Long cliB = bJdbc.queryForObject("select min(id) from personas.cliente where id > 0", Long.class);
        Long proB = bJdbc.queryForObject("select min(id) from personas.proveedor", Long.class);
        Long cliF = fJdbc.queryForObject("select min(id) from personas.cliente where id > 0", Long.class);
        Long proF = fJdbc.queryForObject("select min(id) from personas.proveedor", Long.class);
        bJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, inicio_red, cliente_id, proveedor_id)"
                + " values (?, 'Farmacia IT', '80022222-2', 'https://farmacia.invalid', 'AMBAS', true, date '2026-11-01', ?, ?)", PAR_EN_BODEGA, cliB, proB);
        fJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, inicio_red, cliente_id, proveedor_id)"
                + " values (?, 'Bodega IT', '80011111-1', 'https://bodega.invalid', 'AMBAS', true, date '2026-11-01', ?, ?)", PAR_EN_FARMACIA, cliF, proF);
        String claveParaFarmacia = farmacia.getBean(ConvenioTokenService.class).emitir(PAR_EN_FARMACIA, "it");
        String claveParaBodega = bTokens.emitir(PAR_EN_BODEGA, "it");
        System.setProperty("CONVENIO_PAR_" + PAR_EN_BODEGA + "_TOKEN", claveParaFarmacia);
        System.setProperty("CONVENIO_PAR_" + PAR_EN_FARMACIA + "_TOKEN", claveParaBodega);
    }

    @AfterEach
    void limpiar() {
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            j.update("delete from rrhh.liquidacion_item where referencia_tipo = 'CONVENIO_RED_ITEM'");
            j.update("delete from convenio.lote_item where lote_id in (select id from convenio.lote where empresa_par_id in (?,?))", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.lote_evento where lote_id in (select id from convenio.lote where empresa_par_id in (?,?))", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.lote where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.deuda_evento where deuda_id in (select id from convenio.deuda_empresa where empresa_par_id in (?,?))", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("update convenio.deuda_empresa set movimiento_cliente_id = null where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.deuda_empresa where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from financiero.venta_credito_cuota where venta_credito_id in (select vc.id from financiero.venta_credito vc join personas.cliente c on c.id = vc.cliente_id join personas.persona p on p.id = c.persona_id where p.documento like '7788994%')");
            j.update("delete from financiero.venta_credito where cliente_id in (select c.id from personas.cliente c join personas.persona p on p.id = c.persona_id where p.documento like '7788994%')");
            j.update("delete from convenio.vinculo where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.recibido where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.bandeja_salida where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.auditoria_llamada where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.token_tecnico where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.empresa_par where id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from personas.funcionario where persona_id in (select id from personas.persona where documento like '7788994%')");
            j.update("delete from personas.cliente where persona_id in (select id from personas.persona where documento like '7788994%')");
            j.update("delete from personas.persona where documento like '7788994%'");
        }
    }

    // ---- ayudas ----

    private ConvenioBandejaScheduler scheduler(ConfigurableApplicationContext ctx, int puertoDestino) {
        RestTemplate rt = new RestTemplate(new SimpleClientHttpRequestFactory());
        rt.getInterceptors().add((req, body, exec) -> exec.execute(new HttpRequestWrapper(req) {
            @Override
            public URI getURI() {
                return URI.create("http://localhost:" + puertoDestino + req.getURI().getPath());
            }
        }, body));
        ConvenioConfig cfg = ctx == null ? bConfig : ctx.getBean(ConvenioConfig.class);
        BandejaSalidaService bandeja = ctx == null ? bBandeja : ctx.getBean(BandejaSalidaService.class);
        EmpresaParService empresas = ctx == null ? bEmpresas : ctx.getBean(EmpresaParService.class);
        return new ConvenioBandejaScheduler(cfg, bandeja, empresas, new ConvenioParCliente(rt, objectMapper, cfg));
    }

    private int bodegaEnvia() {
        return scheduler(null, puertoFarmacia).procesar(50);
    }

    private int farmaciaEnvia() {
        return scheduler(farmacia, puertoBodega).procesar(50);
    }

    private <T> T enBodega(java.util.function.Supplier<T> s) {
        return new TransactionTemplate(bTx).execute(st -> s.get());
    }

    private <T> T enFarmacia(java.util.function.Supplier<T> s) {
        return new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class)).execute(st -> s.get());
    }

    /** Funcionario en Bodega y su cliente vinculado en Farmacia (como lo deja la F3). Devuelve [funcionarioId, clienteId]. */
    private long[] conveniado(String documento, String nombre) {
        Long pid = bJdbc.queryForObject("insert into personas.persona (nombre, documento) values (?,?) returning id", Long.class, nombre, documento);
        Long fid = bJdbc.queryForObject("insert into personas.funcionario (persona_id, activo, fecha_ingreso) values (?, true, now()) returning id", Long.class, pid);
        Long fpid = fJdbc.queryForObject("insert into personas.persona (nombre, documento) values (?,?) returning id", Long.class, nombre, documento);
        Long cid = fJdbc.queryForObject("insert into personas.cliente (persona_id, credito, tipo, activo) values (?,500000,cast('CONVENIADO' as personas.tipo_cliente),true) returning id",
                Long.class, fpid);
        fJdbc.update("insert into convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico, id_remoto, cliente_id, estado, version, nombre_remoto)"
                + " values (?, 'CI', ?, ?, ?, 'ACTIVO', 1, ?)", PAR_EN_FARMACIA, documento, String.valueOf(fid), cid, nombre);
        return new long[]{fid, cid};
    }

    /** Venta a crédito en Farmacia con una cuota. Devuelve el id de la venta_credito. */
    private long venta(long clienteId, LocalDateTime creadoEn, long valor) {
        Long vc = fJdbc.queryForObject("insert into financiero.venta_credito (id, sucursal_id, cliente_id, cantidad_cuotas, valor_total, saldo_total, estado, creado_en)"
                + " values ((select coalesce(max(id), 0) + 1 from financiero.venta_credito where sucursal_id = ?),?,?,1,?,?,cast('ABIERTO' as financiero.estado_venta_credito),?) returning id",
                Long.class, SUC, SUC, clienteId, valor, valor, Timestamp.valueOf(creadoEn));
        fJdbc.update("insert into financiero.venta_credito_cuota (id, venta_credito_id, sucursal_id, valor, activo, vencimiento, creado_en)"
                + " values ((select coalesce(max(id), 0) + 1 from financiero.venta_credito_cuota where sucursal_id = ?),?,?,?,true,?,?)",
                SUC, vc, SUC, valor, Timestamp.valueOf(creadoEn.plusDays(30)), Timestamp.valueOf(creadoEn));
        return vc;
    }

    private Map<String, Object> lote(JdbcTemplate j, String uuid) {
        return j.queryForMap("select *, uuid::text as u from convenio.lote where uuid = cast(? as uuid)", uuid);
    }

    private static void monto(long esperado, Object v) {
        assertEquals(0, BigDecimal.valueOf(esperado).compareTo(new BigDecimal(v.toString())), "monto " + v);
    }

    private String estadoVenta(long vc) {
        return fJdbc.queryForObject("select estado::text from financiero.venta_credito where id = ? and sucursal_id = ?", String.class, vc, SUC);
    }

    // ---- 1 (+A3, 14): cierre completo con corte exclusivo e inicio de la red ----
    @Test
    void cierreMensualCompletoConCorteExclusivo() {
        long[] a = conveniado("778899401", "IT LOTE ANA");
        long dentro = venta(a[1], LocalDateTime.of(2026, 11, 30, 23, 59, 59, 999_000_000), 150000);
        long borde = venta(a[1], LocalDateTime.of(2026, 12, 1, 0, 0, 0), 70000);
        long antes = venta(a[1], LocalDateTime.of(2026, 10, 31, 23, 0, 0), 40000); // antes de inicio_red: circuito manual
        long medio = venta(a[1], LocalDateTime.of(2026, 11, 1, 0, 0, 0), 25000);

        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        assertNotNull(uuid);
        Map<String, Object> l = lote(fJdbc, uuid);
        monto(175000, l.get("total"));
        assertEquals(Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 0, 0)), l.get("corte"));
        assertEquals(1, farmaciaEnvia());
        Map<String, Object> lb = lote(bJdbc, uuid);
        assertEquals("PROPUESTO", lb.get("estado"));
        assertEquals(String.valueOf(l.get("hash_sha256")), String.valueOf(lb.get("hash_sha256")));
        assertEquals(2, bJdbc.queryForObject("select count(*) from convenio.lote_item where lote_id = ? and funcionario_id = ?", Integer.class, lb.get("id"), a[0]));

        enBodega(() -> bCierres.confirmar(uuid, null));
        assertEquals(1, bodegaEnvia()); // LOTE_CONFIRMADO → Farmacia aplica y encola deuda + LOTE_APLICADO
        l = lote(fJdbc, uuid);
        assertEquals("APLICADO", l.get("estado"));
        assertNotNull(l.get("deuda_uuid"));
        assertEquals("FINALIZADO", estadoVenta(dentro));
        assertEquals("FINALIZADO", estadoVenta(medio));
        assertEquals("ABIERTO", estadoVenta(borde));
        assertEquals("ABIERTO", estadoVenta(antes));
        assertEquals(2, farmaciaEnvia()); // DEUDA_PROPUESTA (Bodega la confirma sola) + LOTE_APLICADO
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
        Map<String, Object> db = bJdbc.queryForMap("select * from convenio.deuda_empresa where uuid = ?", l.get("deuda_uuid"));
        assertEquals("CONVENIO", db.get("tipo"));
        assertEquals("DEUDORA", db.get("rol_propio"));
        monto(175000, db.get("monto"));
        assertTrue(Arrays.asList("CONFIRMADO", "APLICADO").contains(db.get("estado")), String.valueOf(db.get("estado")));
        assertEquals(1, bodegaEnvia()); // DEUDA_CONFIRMADA
        Map<String, Object> df = fJdbc.queryForMap("select * from convenio.deuda_empresa where uuid = ?", l.get("deuda_uuid"));
        assertTrue(Arrays.asList("CONFIRMADO", "APLICADO").contains(df.get("estado")), String.valueOf(df.get("estado")));

        // Empleadora: descuento del lote en la liquidación (con neto suficiente).
        List<ConvenioLoteDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null);
        assertEquals(2, plan.size());
        monto(175000, plan.stream().map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
        // Tope: con 160.000 disponibles entra parcial y el resto queda para el mes siguiente.
        List<ConvenioLoteDescuentos.Linea> parcial = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("160000"), null, null);
        monto(160000, parcial.stream().map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertTrue(parcial.get(parcial.size() - 1).parcial);

        // Idempotente: proponer otra vez el mismo período devuelve el mismo lote.
        assertEquals(uuid, enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null)));
    }

    // ---- 2: proponer en paralelo → un solo lote ----
    @Test
    void proponerEnParaleloCreaUnSoloLote() throws Exception {
        long[] a = conveniado("778899402", "IT LOTE BETO");
        venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 90000);
        ExecutorService ex = Executors.newFixedThreadPool(8);
        List<Future<String>> fs = new ArrayList<>();
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < 8; i++)
            fs.add(ex.submit(() -> {
                go.await();
                return enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
            }));
        go.countDown();
        Set<String> uuids = new HashSet<>();
        for (Future<String> f : fs) uuids.add(f.get(60, TimeUnit.SECONDS));
        ex.shutdown();
        assertEquals(1, uuids.size());
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.lote where empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where l.empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
    }

    // ---- 5: observación de RRHH → v2 con otro hash; confirmar con el hash viejo se ignora ----
    @Test
    void observacionReproponeYConfirmacionViejaSeIgnora() throws Exception {
        long[] a = conveniado("778899403", "IT LOTE CARLA");
        venta(a[1], LocalDateTime.of(2026, 11, 5, 9, 0), 30000);
        long otra = venta(a[1], LocalDateTime.of(2026, 11, 6, 9, 0), 45000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        farmaciaEnvia();
        String hashV1 = String.valueOf(lote(bJdbc, uuid).get("hash_sha256")).trim();
        String itemOtra = bJdbc.queryForObject("select item_uuid::text from convenio.lote_item where lote_id = ? and venta_credito_id = ?",
                String.class, lote(bJdbc, uuid).get("id"), otra);
        enBodega(() -> bCierres.observarItem(uuid, itemOtra, "no reconoce la compra", null));
        enBodega(() -> bCierres.confirmar(uuid, null));
        assertEquals("OBSERVADO", lote(bJdbc, uuid).get("estado"));
        bodegaEnvia();
        assertEquals("OBSERVADO", lote(fJdbc, uuid).get("estado"));
        enFarmacia(() -> fCierres.retirarItem(uuid, itemOtra, "se revisa con el cliente", null));
        Map<String, Object> lf = lote(fJdbc, uuid);
        assertEquals(2, ((Number) lf.get("version")).intValue());
        monto(30000, lf.get("total"));
        assertNotEquals(hashV1, String.valueOf(lf.get("hash_sha256")).trim());
        // Confirmación tardía de la v1: se ignora y no aplica.
        Map<String, Object> viejo = new LinkedHashMap<>();
        viejo.put("uuid", uuid);
        viejo.put("version", 1);
        viejo.put("hash", hashV1);
        String json = objectMapper.writeValueAsString(viejo);
        enFarmacia(() -> farmacia.getBean(ConvenioRecepcionService.class).recibir(PAR_EN_FARMACIA, UUID.randomUUID(), CierreConvenioService.LOTE_CONFIRMADO, json));
        assertEquals("PROPUESTO", lote(fJdbc, uuid).get("estado"));
        farmaciaEnvia();
        Map<String, Object> lb = lote(bJdbc, uuid);
        assertEquals(2, ((Number) lb.get("version")).intValue());
        assertEquals("PROPUESTO", lb.get("estado"));
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        // El ítem retirado quedó libre para el período siguiente.
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.lote_item where venta_credito_id = ? and vigente", Integer.class, otra));
    }

    // ---- 3: réplica atrasada sin forzar → rechazo; forzar exige motivo y queda auditado (sin suscripciones: pasa) ----
    @Test
    void sinInicioDeRedNoSeCierra() {
        fJdbc.update("update convenio.empresa_par set inicio_red = null where id = ?", PAR_EN_FARMACIA);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null)));
        assertTrue(e.getMessage().contains("inicio_red"), e.getMessage());
    }

    /** Propone, confirma y aplica en las dos (deuda incluida). Devuelve el uuid del lote. */
    private String cicloCompleto(String periodo) {
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, periodo, false, null, null));
        farmaciaEnvia();
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        farmaciaEnvia();
        bodegaEnvia();
        return uuid;
    }

    private String deudaEstado(JdbcTemplate j, Object deudaUuid) {
        return j.queryForObject("select estado from convenio.deuda_empresa where uuid = cast(? as uuid)", String.class, String.valueOf(deudaUuid));
    }

    // ---- 10 (a): anulación sin descuentos ni pagos → anulada en las dos, ventas al estado previo, deuda anulada, cuotas libres ----
    @Test
    void anulacionSinDescuentosRevierteTodo() {
        long[] a = conveniado("778899410", "IT LOTE DIEGO");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 12, 11, 0), 80000);
        String uuid = cicloCompleto("2026-11");
        Object deuda = lote(fJdbc, uuid).get("deuda_uuid");
        assertEquals("FINALIZADO", estadoVenta(vc));
        enFarmacia(() -> fCierres.pedirAnulacion(uuid, "lote cargado con el corte equivocado", null));
        assertEquals("ANULACION_PEDIDA", lote(fJdbc, uuid).get("estado"));
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADO", lote(bJdbc, uuid).get("estado"));
        assertEquals("ANULADO", deudaEstado(bJdbc, deuda));
        assertEquals("CANCELADO", bJdbc.queryForObject("select sp.estado::text from operaciones.solicitud_pago sp join convenio.deuda_empresa d"
                + " on d.solicitud_pago_id = sp.id where d.uuid = cast(? as uuid)", String.class, String.valueOf(deuda)));
        assertEquals(1, bodegaEnvia());
        assertEquals("ANULADO", lote(fJdbc, uuid).get("estado"));
        assertEquals("ANULADO", deudaEstado(fJdbc, deuda));
        assertEquals("ABIERTO", estadoVenta(vc));
        assertEquals(0, bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).size(), "nada para descontar");
        // La cuota vuelve a estar libre: un lote nuevo del mismo período la toma.
        String otro = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        assertNotEquals(uuid, otro);
        monto(80000, lote(fJdbc, otro).get("total"));
    }

    // ---- 10 (b/f): un ítem en una liquidación no anulada → la empleadora rechaza; nada se reabre ----
    @Test
    void anulacionConItemEnLiquidacionSeRechaza() {
        long[] a = conveniado("778899411", "IT LOTE ELSA");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 14, 11, 0), 60000);
        String uuid = cicloCompleto("2026-11");
        Long liq = bJdbc.queryForObject("select id from rrhh.liquidacion_sueldo where estado <> 'ANULADA' order by id limit 1", Long.class);
        Long item = bJdbc.queryForObject("select i.id from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where l.uuid = cast(? as uuid)", Long.class, uuid);
        bJdbc.update("insert into rrhh.liquidacion_item (liquidacion_id, codigo, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                + " values (?, 'CONVENIO_RED', 'IT', 60000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", liq, item);
        enFarmacia(() -> fCierres.pedirAnulacion(uuid, "prueba de rechazo", null));
        farmaciaEnvia();
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
        assertEquals(1, bodegaEnvia());
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"), "vuelve a APLICADO");
        assertEquals("FINALIZADO", estadoVenta(vc));
        assertTrue(fJdbc.queryForObject("select count(*) from convenio.lote_evento e join convenio.lote l on l.id = e.lote_id where l.uuid = cast(? as uuid)"
                + " and e.detalle like 'anulación rechazada%'", Integer.class, uuid) > 0);
        // Pagar o aprobar una liquidación con ítems de un lote en anulación falla (B1).
        bJdbc.update("update convenio.lote set estado = 'ANULACION_PEDIDA' where uuid = cast(? as uuid)", uuid);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> enBodega(() -> { bDescuentos.exigirLotesAplicados("liquidacion_item", "liquidacion_id", liq); return null; }));
        assertTrue(e.getMessage().contains("rearmá"));
        bJdbc.update("update convenio.lote set estado = 'APLICADO' where uuid = cast(? as uuid)", uuid);
    }

    // ---- 10 (e): la deuda ya tiene pagos en la empleadora → rechazada ----
    @Test
    void anulacionConDeudaPagadaSeRechaza() {
        long[] a = conveniado("778899412", "IT LOTE FABIO");
        venta(a[1], LocalDateTime.of(2026, 11, 15, 11, 0), 55000);
        String uuid = cicloCompleto("2026-11");
        bJdbc.update("update operaciones.solicitud_pago set monto_pagado = 1000 where id = (select solicitud_pago_id from convenio.deuda_empresa"
                + " where uuid = cast(? as uuid))", String.valueOf(lote(bJdbc, uuid).get("deuda_uuid")));
        enFarmacia(() -> fCierres.pedirAnulacion(uuid, "prueba con pago", null));
        farmaciaEnvia();
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
    }

    // ---- 4 / 15: venta cancelada después de aplicar → AJUSTE negativo; total ≤ 0 → sin deuda, arrastre ----
    @Test
    void ventaCanceladaGeneraAjusteYArrastre() {
        fJdbc.update("update convenio.empresa_par set dia_corte = 5 where id = ?", PAR_EN_FARMACIA);
        long[] a = conveniado("778899413", "IT LOTE GINA");
        long vc1 = venta(a[1], LocalDateTime.of(2026, 11, 3, 11, 0), 100000);
        String l1 = cicloCompleto("2026-11");
        monto(100000, lote(fJdbc, l1).get("total"));
        fJdbc.update("update financiero.venta_credito set estado = 'CANCELADO' where id = ? and sucursal_id = ?", vc1, SUC);
        venta(a[1], LocalDateTime.of(2026, 11, 20, 11, 0), 30000);
        String l2 = cicloCompleto("2026-12");
        Map<String, Object> f2 = lote(fJdbc, l2);
        monto(-70000, f2.get("total"));
        assertEquals("APLICADO", f2.get("estado"));
        assertNull(f2.get("deuda_uuid"), "total negativo: sin deuda");
        monto(-70000, f2.get("arrastre"));
        assertEquals("APLICADO", lote(bJdbc, l2).get("estado"));
        // Empleadora: el ajuste anula el pendiente del ítem cancelado; solo se descuenta la venta nueva.
        List<ConvenioLoteDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-12", new BigDecimal("1000000"), null, null);
        assertEquals(1, plan.size());
        monto(30000, plan.get(0).monto);
        assertFalse(plan.get(0).reintegro);
    }

    // ---- 7 / 19: egreso a mitad de mes → lote EGRESO con corte al día siguiente; la venta posterior queda afuera ----
    @Test
    void egresoAMitadDeMesYVentasPosteriores() {
        long[] a = conveniado("778899414", "IT LOTE HUGO");
        venta(a[1], LocalDateTime.of(2026, 11, 19, 9, 0), 40000);
        venta(a[1], LocalDateTime.of(2026, 11, 20, 15, 0), 20000);
        long despues = venta(a[1], LocalDateTime.of(2026, 11, 21, 8, 0), 15000);
        fJdbc.update("update convenio.vinculo set estado = 'BAJA', fecha_baja = ? where empresa_par_id = ? and id_remoto = ?",
                Timestamp.valueOf(LocalDateTime.of(2026, 11, 20, 10, 0)), PAR_EN_FARMACIA, String.valueOf(a[0]));
        assertEquals(1, enFarmacia(() -> fCierres.egresosPendientes()).size());
        String uuid = enFarmacia(() -> fCierres.proponerEgreso(PAR_EN_FARMACIA, String.valueOf(a[0]), null));
        Map<String, Object> l = lote(fJdbc, uuid);
        assertEquals("EGRESO", l.get("tipo"));
        assertEquals(Timestamp.valueOf(LocalDateTime.of(2026, 11, 21, 0, 0)), l.get("corte"));
        monto(60000, l.get("total"));
        assertEquals(0, enFarmacia(() -> fCierres.egresosPendientes()).size());
        List<Map<String, Object>> post = fCierres.ventasPosterioresALaBaja(PAR_EN_FARMACIA);
        assertEquals(1, post.size());
        assertEquals(despues, ((Number) post.get(0).get("venta_credito_id")).longValue());
        // El cierre mensual no repite lo del egreso ni toma la venta posterior.
        assertNull(enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null)));
        farmaciaEnvia();
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        farmaciaEnvia();
        // Finiquito: toma todo el remanente (sin período).
        monto(60000, bDescuentos.planificar(a[0], null, new BigDecimal("1000000"), null, null).stream()
                .map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    // ---- 8 / 17: cuota cobrada en POS antes del corte no entra; la planilla propia no toma una cuota que está en un lote ----
    @Test
    void cuotaCobradaEnPosNoEntraYPlanillaPropiaNoTomaCuotaEnLote() {
        long[] a = conveniado("778899415", "IT LOTE IRMA");
        long pos = venta(a[1], LocalDateTime.of(2026, 11, 8, 9, 0), 50000);
        long lote = venta(a[1], LocalDateTime.of(2026, 11, 9, 9, 0), 35000);
        fJdbc.update("update financiero.venta_credito_cuota set monto_cobrado = valor where venta_credito_id = ? and sucursal_id = ?", pos, SUC);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        monto(35000, lote(fJdbc, uuid).get("total"));
        com.franco.dev.service.rrhh.CreditoConvenioService cc = farmacia.getBean(com.franco.dev.service.rrhh.CreditoConvenioService.class);
        com.franco.dev.service.financiero.VentaCreditoService vcs = farmacia.getBean(com.franco.dev.service.financiero.VentaCreditoService.class);
        Long cuota = fJdbc.queryForObject("select id from financiero.venta_credito_cuota where venta_credito_id = ? and sucursal_id = ?", Long.class, lote, SUC);
        BigDecimal rem = enFarmacia(() -> cc.remanenteCuota(vcs.cuota(cuota, SUC), null, null));
        assertEquals(0, rem.signum(), "la cuota en un lote vigente no le queda a la planilla propia");
    }

    // ---- conciliación diaria entre pares: sin diferencias no avisa; un descuadre se detecta y no se corrige ----
    @Test
    void conciliacionDiariaDetectaDescuadres() {
        long[] a = conveniado("778899416", "IT LOTE JUAN");
        venta(a[1], LocalDateTime.of(2026, 11, 10, 9, 0), 45000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        farmaciaEnvia();
        assertEquals("PROPUESTO", lote(bJdbc, uuid).get("estado"));
        RestTemplate rt = new RestTemplate(new SimpleClientHttpRequestFactory());
        rt.getInterceptors().add((req, body, exec) -> exec.execute(new HttpRequestWrapper(req) {
            @Override
            public URI getURI() {
                return URI.create("http://localhost:" + puertoFarmacia + req.getURI().getPath());
            }
        }, body));
        ConvenioLoteConciliador conc = new ConvenioLoteConciliador(bConfig, bEmpresas, new ConvenioParCliente(rt, objectMapper, bConfig), bJdbc);
        // Recién tocado: se saltea (puede haber un mensaje en vuelo).
        assertTrue(conc.conciliar(PAR_EN_BODEGA).isEmpty());
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc))
            j.update("update convenio.lote set actualizado_en = now() - interval '2 hours' where uuid = cast(? as uuid)", uuid);
        assertTrue(conc.conciliar(PAR_EN_BODEGA).isEmpty(), "iguales en las dos puntas");
        // Descuadre: en Farmacia el lote quedó en otra versión y con otro total.
        fJdbc.update("update convenio.lote set version = version + 1, total = total + 1 where uuid = cast(? as uuid)", uuid);
        List<Map<String, Object>> d = conc.conciliar(PAR_EN_BODEGA);
        assertEquals(Arrays.asList("version", "total"), d.stream().map(x -> x.get("campo")).collect(java.util.stream.Collectors.toList()));
        assertEquals("PROPUESTO", lote(bJdbc, uuid).get("estado"), "la conciliación no corrige nada");
        // Lote que la par no tiene.
        bJdbc.update("update convenio.lote set uuid = gen_random_uuid() where uuid = cast(? as uuid)", uuid);
        assertEquals("existe", conc.conciliar(PAR_EN_BODEGA).get(0).get("campo"));
    }

    // ---- red apagada: el cierre, la conciliación y las alertas no hacen nada ----
    @Test
    void conRedApagadaNoCierraNiConcilia() {
        ConvenioConfig apagada = new ConvenioConfig(false, new org.springframework.mock.env.MockEnvironment());
        ConvenioLoteConciliador conc = new ConvenioLoteConciliador(apagada, bEmpresas, new ConvenioParCliente(new RestTemplate(), objectMapper, apagada), bJdbc);
        assertEquals(0, conc.conciliarTodas());
        assertTrue(conc.conciliar(PAR_EN_BODEGA).isEmpty());
    }
}
