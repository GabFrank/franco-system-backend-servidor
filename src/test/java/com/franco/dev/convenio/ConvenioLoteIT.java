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

    // ---- A4 / 16: al aplicar se revalida cada ítem; la cuota cobrada en POS entre propuesta y confirmación sale y se re-propone ----
    @Test
    void alAplicarRevalidaYReproponeSinElItemCobrado() {
        long[] a = conveniado("778899417", "IT LOTE KARINA");
        long cobrada = venta(a[1], LocalDateTime.of(2026, 11, 5, 9, 0), 40000);
        venta(a[1], LocalDateTime.of(2026, 11, 6, 9, 0), 25000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        monto(65000, lote(fJdbc, uuid).get("total"));
        farmaciaEnvia();
        fJdbc.update("update financiero.venta_credito_cuota set monto_cobrado = valor where venta_credito_id = ? and sucursal_id = ?", cobrada, SUC);
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        Map<String, Object> l = lote(fJdbc, uuid);
        assertEquals("PROPUESTO", l.get("estado"), "no aplica: re-propone");
        assertEquals(2, ((Number) l.get("version")).intValue());
        monto(25000, l.get("total"));
        assertNull(l.get("deuda_uuid"));
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
        farmaciaEnvia();
        Map<String, Object> lb = lote(bJdbc, uuid);
        assertEquals(2, ((Number) lb.get("version")).intValue());
        assertEquals(String.valueOf(l.get("hash_sha256")), String.valueOf(lb.get("hash_sha256")));
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        monto(25000, fJdbc.queryForObject("select monto from convenio.deuda_empresa where uuid = ?", BigDecimal.class, lote(fJdbc, uuid).get("deuda_uuid")));
    }

    // ---- 18: cobro en POS de una cuota que ya estaba en un lote APLICADO → AJUSTE negativo una sola vez en el lote siguiente ----
    @Test
    void cobroPosDespuesDeAplicarGeneraAjusteUnaVez() {
        fJdbc.update("update convenio.empresa_par set dia_corte = 5 where id = ?", PAR_EN_FARMACIA);
        long[] a = conveniado("778899418", "IT LOTE LUIS");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 3, 11, 0), 90000);
        String l1 = cicloCompleto("2026-11");
        Long cobro = fJdbc.queryForObject("select min(id) from operaciones.cobro", Long.class);
        assertNotNull(cobro, "la copia tiene cobros");
        fJdbc.update("update financiero.venta_credito_cuota set cobro_id = ? where venta_credito_id = ? and sucursal_id = ?", cobro, vc, SUC);
        venta(a[1], LocalDateTime.of(2026, 11, 20, 11, 0), 120000);
        String l2 = cicloCompleto("2026-12");
        monto(30000, lote(fJdbc, l2).get("total"));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.lote_item i join convenio.lote l on l.id = i.lote_id"
                + " where l.uuid = cast(? as uuid) and i.tipo = 'AJUSTE'", Integer.class, l2));
        // Aplicado el lote con el ajuste, el siguiente ya no lo repite.
        assertEquals("APLICADO", lote(fJdbc, l2).get("estado"));
        assertTrue(enFarmacia(() -> fCierres.ajustesPendientes(PAR_EN_FARMACIA, null)).isEmpty(), "el ajuste no se repite");
        assertNotEquals(l1, l2);
    }

    // ---- 10 (c/d/f/g): ítem en liquidación final → rechazada; con la liquidación anulada antes → se acepta ----
    @Test
    void anulacionSegunLiquidacionFinalYLiquidacionAnulada() {
        long[] a = conveniado("778899419", "IT LOTE MARTA");
        venta(a[1], LocalDateTime.of(2026, 11, 14, 11, 0), 60000);
        String uuid = cicloCompleto("2026-11");
        Long item = bJdbc.queryForObject("select i.id from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where l.uuid = cast(? as uuid)", Long.class, uuid);
        List<Long> finales = bJdbc.queryForList("select id from rrhh.liquidacion_final where estado <> 'ANULADA' order by id limit 1", Long.class);
        org.junit.jupiter.api.Assumptions.assumeFalse(finales.isEmpty(), "la copia no tiene liquidaciones finales");
        bJdbc.update("insert into rrhh.liquidacion_final_item (liquidacion_final_id, concepto, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                + " values (?, 'MANUAL', 'IT', 60000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", finales.get(0), item);
        enFarmacia(() -> fCierres.pedirAnulacion(uuid, "prueba con liquidación final", null));
        farmaciaEnvia();
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"), "en liquidación final (cualquier estado no anulado) → rechazada");
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        bJdbc.update("delete from rrhh.liquidacion_final_item where referencia_tipo = 'CONVENIO_RED_ITEM' and referencia_id = ?", item);
        // Ítem en una liquidación mensual que primero se anula (orden d): ya no bloquea.
        Long liq = bJdbc.queryForObject("select id from rrhh.liquidacion_sueldo where estado <> 'ANULADA' order by id limit 1", Long.class);
        String previo = bJdbc.queryForObject("select estado::text from rrhh.liquidacion_sueldo where id = ?", String.class, liq);
        bJdbc.update("insert into rrhh.liquidacion_item (liquidacion_id, codigo, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                + " values (?, 'CONVENIO_RED', 'IT', 60000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", liq, item);
        try {
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = 'ANULADA' where id = ?", liq);
            enFarmacia(() -> fCierres.pedirAnulacion(uuid, "liquidación ya anulada", null));
            farmaciaEnvia();
            assertEquals("ANULADO", lote(bJdbc, uuid).get("estado"));
            bodegaEnvia();
            assertEquals("ANULADO", lote(fJdbc, uuid).get("estado"));
        } finally {
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = ? where id = ?", previo, liq);
        }
    }

    // ---- A7 / 3: control de réplica por sucursal: atrasada → rechaza; forzar exige motivo y queda auditado ----
    @Test
    void controlDeReplicaRechazaAtrasadaYForzadoQuedaAuditado() {
        LocalDateTime corte = LocalDateTime.of(2026, 12, 1, 0, 0);
        List<Map<String, Object>> subs = new java.util.ArrayList<>();
        JdbcTemplate stub = new JdbcTemplate(bJdbc.getDataSource()) {
            @Override
            public List<Map<String, Object>> queryForList(String sql) {
                return sql.contains("pg_stat_subscription") ? subs : super.queryForList(sql);
            }
        };
        CierreConvenioService s = new CierreConvenioService(stub, null, null, bConfig, "80011111-1", null);
        assertNull(s.controlReplica(PAR_EN_BODEGA, corte.minusMonths(1), corte, false, null, null), "sin réplica visible no bloquea");
        Map<String, Object> aldia = new java.util.HashMap<>();
        aldia.put("subname", "suc_1");
        aldia.put("latest_end_time", Timestamp.valueOf(corte.plusMinutes(6)));
        Map<String, Object> atrasada = new java.util.HashMap<>();
        atrasada.put("subname", "suc_7");
        atrasada.put("latest_end_time", Timestamp.valueOf(corte.plusMinutes(4)));
        subs.add(aldia);
        assertNull(s.controlReplica(PAR_EN_BODEGA, corte.minusMonths(1), corte, false, null, null));
        subs.add(atrasada);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> s.controlReplica(PAR_EN_BODEGA, corte.minusMonths(1), corte, false, null, null));
        assertTrue(e.getMessage().contains("suc_7") && !e.getMessage().contains("suc_1"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> s.controlReplica(PAR_EN_BODEGA, corte.minusMonths(1), corte, true, " ", 5L));
        assertEquals("sucursal 7 sin enlace", s.controlReplica(PAR_EN_BODEGA, corte.minusMonths(1), corte, true, "sucursal 7 sin enlace", 5L));
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.auditoria_llamada where empresa_par_id = ? and operacion = 'convenioLoteProponer.forzarReplica'"
                + " and error like 'usuario 5: sucursal 7 sin enlace [suc_7]%'", Integer.class, PAR_EN_BODEGA));
    }

    // ---- 10 (e2): la deuda del lote tiene una compensación aplicada → la anulación se rechaza en la acreedora ----
    @Test
    void anulacionConCompensacionAplicadaSeRechaza() {
        long[] a = conveniado("778899420", "IT LOTE NORA");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 16, 11, 0), 70000);
        String uuid = cicloCompleto("2026-11");
        Long deuda = fJdbc.queryForObject("select id from convenio.deuda_empresa where uuid = cast(? as uuid)", Long.class,
                String.valueOf(lote(fJdbc, uuid).get("deuda_uuid")));
        Long comp = fJdbc.queryForObject("insert into convenio.compensacion (uuid, empresa_par_id, rol_propio, moneda_iso, monto, estado, hash_sha256, aplicado_en)"
                + " values (gen_random_uuid(), ?, 'PROPONENTE', 'PYG', 70000, 'APLICADO', repeat('0', 64), now()) returning id", Long.class, PAR_EN_FARMACIA);
        fJdbc.update("insert into convenio.compensacion_item (compensacion_id, deuda_id, monto, reserva_activa, aplicado_en) values (?,?,70000,false,now())", comp, deuda);
        try {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> enFarmacia(() -> fCierres.pedirAnulacion(uuid, "prueba con compensación", null)));
            assertTrue(e.getMessage().contains("compensación"), e.getMessage());
            assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
            assertEquals(0, farmaciaEnvia(), "no sale ningún pedido de anulación");
            assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
            assertEquals("FINALIZADO", estadoVenta(vc));
        } finally {
            fJdbc.update("delete from convenio.compensacion_item where compensacion_id = ?", comp);
            fJdbc.update("delete from convenio.compensacion where id = ?", comp);
        }
    }

    // ---- 10 (f/g): ítem en una liquidación mensual BORRADOR o APROBADA (sin pagar) → la empleadora rechaza la anulación ----
    @Test
    void anulacionConItemEnLiquidacionBorradorOAprobadaSeRechaza() {
        long[] a = conveniado("778899421", "IT LOTE OSCAR");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 17, 11, 0), 35000);
        String uuid = cicloCompleto("2026-11");
        Long item = bJdbc.queryForObject("select i.id from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where l.uuid = cast(? as uuid)", Long.class, uuid);
        Long liq = bJdbc.queryForObject("select id from rrhh.liquidacion_sueldo where estado <> 'ANULADA' order by id limit 1", Long.class);
        String previo = bJdbc.queryForObject("select estado::text from rrhh.liquidacion_sueldo where id = ?", String.class, liq);
        try {
            for (String estado : Arrays.asList("BORRADOR", "APROBADA")) {
                bJdbc.update("update rrhh.liquidacion_sueldo set estado = ? where id = ?", estado, liq);
                bJdbc.update("insert into rrhh.liquidacion_item (liquidacion_id, codigo, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                        + " values (?, 'CONVENIO_RED', 'IT', 35000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", liq, item);
                enFarmacia(() -> fCierres.pedirAnulacion(uuid, "prueba con liquidación " + estado, null));
                farmaciaEnvia();
                assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"), estado + " → rechazada");
                bodegaEnvia();
                assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"), estado + " → la acreedora vuelve a APLICADO");
                assertEquals("FINALIZADO", estadoVenta(vc));
                bJdbc.update("delete from rrhh.liquidacion_item where referencia_tipo = 'CONVENIO_RED_ITEM' and referencia_id = ?", item);
            }
        } finally {
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = ? where id = ?", previo, liq);
        }
    }

    // ---- 10 (h): pedir anulación y pagar la liquidación con el ítem a la vez (2 hilos) → gana uno, nunca ambos ----
    @Test
    void anulacionContraPagoDeLiquidacionGanaElPago() throws Exception {
        carreraAnulacionContraPago("778899422", "IT LOTE PEDRO", true);
    }

    @Test
    void anulacionContraPagoDeLiquidacionGanaLaAnulacion() throws Exception {
        carreraAnulacionContraPago("778899423", "IT LOTE QUIRINO", false);
    }

    private void carreraAnulacionContraPago(String doc, String nombre, boolean pagoPrimero) throws Exception {
        long[] a = conveniado(doc, nombre);
        venta(a[1], LocalDateTime.of(2026, 11, 18, 11, 0), 48000);
        String uuid = cicloCompleto("2026-11");
        Long item = bJdbc.queryForObject("select i.id from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where l.uuid = cast(? as uuid)", Long.class, uuid);
        Long liq = bJdbc.queryForObject("select id from rrhh.liquidacion_sueldo where estado <> 'ANULADA' order by id limit 1", Long.class);
        String previo = bJdbc.queryForObject("select estado::text from rrhh.liquidacion_sueldo where id = ?", String.class, liq);
        bJdbc.update("update rrhh.liquidacion_sueldo set estado = 'APROBADA' where id = ?", liq);
        enFarmacia(() -> fCierres.pedirAnulacion(uuid, "carrera con el pago", null));
        ExecutorService ex = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            // Hilo «pagar»: agrega el ítem a la liquidación, toma los lotes (B1), la paga y retiene la transacción 2 s.
            Future<Boolean> pago = ex.submit(() -> {
                go.await();
                if (!pagoPrimero) Thread.sleep(1500);
                try {
                    enBodega(() -> {
                        bJdbc.update("insert into rrhh.liquidacion_item (liquidacion_id, codigo, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                                + " values (?, 'CONVENIO_RED', 'IT', 48000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", liq, item);
                        bDescuentos.exigirLotesAplicados("liquidacion_item", "liquidacion_id", liq);
                        bJdbc.update("update rrhh.liquidacion_sueldo set estado = 'PAGADA' where id = ?", liq);
                        try { Thread.sleep(2000); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                        return null;
                    });
                    return true;
                } catch (IllegalStateException e) {
                    return false;
                }
            });
            // Hilo «anular»: la empleadora recibe el pedido de anulación.
            Future<Integer> anula = ex.submit(() -> {
                go.await();
                if (pagoPrimero) Thread.sleep(500);
                return farmaciaEnvia();
            });
            go.countDown();
            boolean pagada = pago.get(60, TimeUnit.SECONDS);
            anula.get(60, TimeUnit.SECONDS);
            bodegaEnvia();
            String enBodega = String.valueOf(lote(bJdbc, uuid).get("estado"));
            String estadoLiq = bJdbc.queryForObject("select estado::text from rrhh.liquidacion_sueldo where id = ?", String.class, liq);
            assertFalse(pagada && "ANULADO".equals(enBodega), "nunca ambos: liquidación pagada con un lote anulado");
            assertTrue(pagada || "ANULADO".equals(enBodega), "gana uno de los dos");
            assertEquals(pagoPrimero, pagada, "el que toma el lote primero gana");
            assertEquals(pagada ? "PAGADA" : "APROBADA", estadoLiq);
            assertEquals(pagada ? "APLICADO" : "ANULADO", enBodega);
            assertEquals(enBodega, lote(fJdbc, uuid).get("estado"), "las dos puntas iguales");
        } finally {
            ex.shutdownNow();
            bJdbc.update("delete from rrhh.liquidacion_item where referencia_tipo = 'CONVENIO_RED_ITEM' and referencia_id = ?", item);
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = ? where id = ?", previo, liq);
        }
    }

    // ---- A7: conteo por sucursal guardado; venta que llega tarde por réplica → VENTAS_TARDIAS y entra en el lote siguiente ----
    @Test
    void ventasTardiasSeDetectanYEntranEnElLoteSiguiente() {
        fJdbc.update("update convenio.empresa_par set dia_corte = 5 where id = ?", PAR_EN_FARMACIA);
        long[] a = conveniado("778899424", "IT LOTE RITA");
        venta(a[1], LocalDateTime.of(2026, 11, 3, 10, 0), 50000);
        String l1 = cicloCompleto("2026-11");
        assertEquals("{\"" + SUC + "\": 1}", fJdbc.queryForObject("select conteo_ventas_por_sucursal::text from convenio.lote where uuid = cast(? as uuid)", String.class, l1));
        ConvenioLoteConciliador conc = new ConvenioLoteConciliador(farmacia.getBean(ConvenioConfig.class), farmacia.getBean(EmpresaParService.class), null, fJdbc);
        assertTrue(conc.ventasTardias(PAR_EN_FARMACIA).isEmpty(), "sin ventas tardías");
        // Llega por réplica una venta del 04/11 (antes del corte del 06/11), después de aplicado el lote.
        venta(a[1], LocalDateTime.of(2026, 11, 4, 18, 0), 22000);
        List<Map<String, Object>> t = conc.ventasTardias(PAR_EN_FARMACIA);
        assertEquals(1, t.size());
        assertEquals(String.valueOf(SUC), t.get(0).get("sucursal"));
        assertEquals(1L, t.get(0).get("antes"));
        assertEquals(2L, t.get(0).get("ahora"));
        monto(50000, lote(fJdbc, l1).get("total"));
        String l2 = cicloCompleto("2026-12");
        monto(22000, lote(fJdbc, l2).get("total"));
        assertTrue(conc.ventasTardias(PAR_EN_FARMACIA).isEmpty(), "ya entró en el lote 2: no se vuelve a avisar");
    }

    // ---- 6: descuento parcial en una liquidación pagada → remanente reducido; anular esa liquidación → remanente restaurado ----
    @Test
    void descuentoParcialYLiquidacionAnuladaRestauraRemanente() {
        long[] a = conveniado("778899425", "IT LOTE SARA");
        venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 100000);
        String uuid = cicloCompleto("2026-11");
        Long item = bJdbc.queryForObject("select i.id from convenio.lote_item i join convenio.lote l on l.id = i.lote_id where l.uuid = cast(? as uuid)", Long.class, uuid);
        List<ConvenioLoteDescuentos.Linea> parcial = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("30000"), null, null);
        assertEquals(1, parcial.size());
        monto(30000, parcial.get(0).monto);
        assertTrue(parcial.get(0).parcial, "neto insuficiente → parcial");
        Long liq = bJdbc.queryForObject("select id from rrhh.liquidacion_sueldo where estado <> 'ANULADA' order by id limit 1", Long.class);
        String previo = bJdbc.queryForObject("select estado::text from rrhh.liquidacion_sueldo where id = ?", String.class, liq);
        try {
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = 'PAGADA' where id = ?", liq);
            bJdbc.update("insert into rrhh.liquidacion_item (liquidacion_id, codigo, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                    + " values (?, 'CONVENIO_RED', 'IT', 30000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", liq, item);
            // Mes siguiente: solo queda el resto (70.000), aunque haya neto de sobra.
            monto(70000, bDescuentos.planificar(a[0], "2026-12", new BigDecimal("1000000"), null, null).stream()
                    .map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
            // Anular la liquidación pagada → vuelve el remanente completo (nunca negativo ni duplicado).
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = 'ANULADA' where id = ?", liq);
            monto(100000, bDescuentos.planificar(a[0], "2026-12", new BigDecimal("1000000"), null, null).stream()
                    .map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
            // Con todo descontado, el remanente queda en 0 (no negativo).
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = 'PAGADA' where id = ?", liq);
            bJdbc.update("update rrhh.liquidacion_item set monto = 100000 where referencia_tipo = 'CONVENIO_RED_ITEM' and referencia_id = ?", item);
            assertTrue(bDescuentos.planificar(a[0], "2026-12", new BigDecimal("1000000"), null, null).isEmpty());
        } finally {
            bJdbc.update("delete from rrhh.liquidacion_item where referencia_tipo = 'CONVENIO_RED_ITEM' and referencia_id = ?", item);
            bJdbc.update("update rrhh.liquidacion_sueldo set estado = ? where id = ?", previo, liq);
        }
    }

    // ---- 7: egreso → lote EGRESO aplicado → la liquidación final lo descuenta; lo que ya está en la final no se repite en la mensual ----
    @Test
    void egresoSeDescuentaEnLiquidacionFinal() {
        long[] a = conveniado("778899426", "IT LOTE TOMAS");
        venta(a[1], LocalDateTime.of(2026, 11, 8, 9, 0), 45000);
        fJdbc.update("update convenio.vinculo set estado = 'BAJA', fecha_baja = ? where empresa_par_id = ? and id_remoto = ?",
                Timestamp.valueOf(LocalDateTime.of(2026, 11, 9, 10, 0)), PAR_EN_FARMACIA, String.valueOf(a[0]));
        String uuid = enFarmacia(() -> fCierres.proponerEgreso(PAR_EN_FARMACIA, String.valueOf(a[0]), null));
        farmaciaEnvia();
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        farmaciaEnvia();
        bodegaEnvia();
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        List<ConvenioLoteDescuentos.Linea> fin = bDescuentos.planificar(a[0], null, new BigDecimal("1000000"), null, null);
        monto(45000, fin.stream().map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
        List<Long> finales = bJdbc.queryForList("select id from rrhh.liquidacion_final where estado <> 'ANULADA' order by id limit 1", Long.class);
        org.junit.jupiter.api.Assumptions.assumeFalse(finales.isEmpty(), "la copia no tiene liquidaciones finales");
        try {
            bJdbc.update("insert into rrhh.liquidacion_final_item (liquidacion_final_id, concepto, descripcion, monto, tipo, referencia_id, referencia_tipo, manual, editado)"
                    + " values (?, 'MANUAL', 'IT', 45000, 'DESCUENTO', ?, 'CONVENIO_RED_ITEM', false, false)", finales.get(0), fin.get(0).loteItemId);
            assertTrue(bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).isEmpty(), "ya en la final: la mensual no lo repite");
            // Rearmar la misma final (excluyéndola) vuelve a ofrecer el ítem: no se pierde.
            monto(45000, bDescuentos.planificar(a[0], null, new BigDecimal("1000000"), null, finales.get(0)).stream()
                    .map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add));
        } finally {
            bJdbc.update("delete from rrhh.liquidacion_final_item where referencia_tipo = 'CONVENIO_RED_ITEM' and referencia_id = ?", fin.get(0).loteItemId);
        }
    }

    // ---- 16 (plan): venta CANCELADA con el lote CONFIRMADO → no aplica, v2 sin el ítem y reconfirmación ----
    @Test
    void ventaCanceladaConLoteConfirmadoReproponeSinElItem() {
        long[] a = conveniado("778899427", "IT LOTE ULISES");
        long cancelada = venta(a[1], LocalDateTime.of(2026, 11, 7, 9, 0), 33000);
        venta(a[1], LocalDateTime.of(2026, 11, 8, 9, 0), 17000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        farmaciaEnvia();
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", cancelada, SUC);
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        Map<String, Object> l = lote(fJdbc, uuid);
        assertEquals("PROPUESTO", l.get("estado"));
        assertEquals(2, ((Number) l.get("version")).intValue());
        monto(17000, l.get("total"));
        assertNull(l.get("deuda_uuid"));
        farmaciaEnvia();
        enBodega(() -> bCierres.confirmar(uuid, null));
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        assertEquals("CANCELADO", estadoVenta(cancelada));
    }

    /** Corte de red: la bandeja de {@code j} reintenta ya (sin esperar el backoff). */
    private void reintentarYa(JdbcTemplate j, Long par) {
        j.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ? and estado = 'PENDIENTE'", par);
    }

    // ---- 9: corte de red al enviar LOTE_CONFIRMADO y LOTE_APLICADO → reintenta, sin duplicar deuda ni descuentos ----
    @Test
    void corteDeRedAlConfirmarYAplicarReintentaSinDuplicar() {
        long[] a = conveniado("778899430", "IT LOTE RED");
        venta(a[1], LocalDateTime.of(2026, 11, 14, 10, 0), 120000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        assertEquals(1, farmaciaEnvia());
        enBodega(() -> bCierres.confirmar(uuid, null));
        // Sin red: LOTE_CONFIRMADO no sale y queda PENDIENTE con un intento.
        assertEquals(0, scheduler(null, 1).procesar(50));
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = ? and estado = 'PENDIENTE' and intentos = 1",
                Integer.class, PAR_EN_BODEGA, CierreConvenioService.LOTE_CONFIRMADO));
        assertEquals("PROPUESTO", lote(fJdbc, uuid).get("estado"));
        assertEquals("CONFIRMADO", lote(bJdbc, uuid).get("estado"));
        reintentarYa(bJdbc, PAR_EN_BODEGA);
        assertEquals(1, bodegaEnvia());
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        // Sin red en la vuelta: DEUDA_PROPUESTA y LOTE_APLICADO quedan pendientes.
        assertEquals(0, scheduler(farmacia, 1).procesar(50));
        reintentarYa(fJdbc, PAR_EN_FARMACIA);
        assertEquals(2, farmaciaEnvia());
        bodegaEnvia();
        // Se reenvía todo lo ya entregado (como si la respuesta se hubiera perdido): se ignora por uuid.
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc))
            j.update("update convenio.bandeja_salida set estado = 'PENDIENTE', proximo_intento = now() where empresa_par_id in (?,?) and estado = 'ENVIADO'",
                    PAR_EN_BODEGA, PAR_EN_FARMACIA);
        farmaciaEnvia();
        bodegaEnvia();
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            Long par = j == bJdbc ? PAR_EN_BODEGA : PAR_EN_FARMACIA;
            assertEquals(1, j.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", Integer.class, par));
            assertEquals(1, j.queryForObject("select count(*) from convenio.lote where empresa_par_id = ?", Integer.class, par));
        }
        monto(120000, bJdbc.queryForObject("select monto from convenio.deuda_empresa where empresa_par_id = ?", BigDecimal.class, PAR_EN_BODEGA));
        List<ConvenioLoteDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null);
        assertEquals(1, plan.size());
        monto(120000, plan.get(0).monto);
    }

    // ---- 11: par con liquida_en_sistema = false → el lote se aplica pero no genera descuentos en la liquidación ----
    @Test
    void parQueNoLiquidaEnSistemaNoGeneraDescuentos() {
        long[] a = conveniado("778899431", "IT LOTE MANUAL");
        venta(a[1], LocalDateTime.of(2026, 11, 15, 10, 0), 60000);
        enBodega(() -> applicationContextBodega().getBean(CierreConfigService.class)
                .configurar(PAR_EN_BODEGA, null, false, null, "planilla manual por ahora", 5L));
        String uuid = cicloCompleto("2026-11");
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
        assertTrue(bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).isEmpty());
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.auditoria_llamada where empresa_par_id = ? and operacion = 'convenioEmpresaParCierre'"
                + " and error like 'usuario 5: %liquida=false%planilla manual por ahora'", Integer.class, PAR_EN_BODEGA));
        // Al volver a liquidar en el sistema, el lote ya aplicado entra en la liquidación.
        enBodega(() -> applicationContextBodega().getBean(CierreConfigService.class)
                .configurar(PAR_EN_BODEGA, null, true, null, "pasa a liquidar en el sistema", 5L));
        assertEquals(1, bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).size());
    }

    // ---- 12 (b): con la red apagada después de aplicar, la liquidación sigue descontando; no se propone otro lote ----
    @Test
    void redApagadaDespuesDeAplicarSigueDescontando() {
        long[] a = conveniado("778899432", "IT LOTE APAGADA");
        venta(a[1], LocalDateTime.of(2026, 11, 16, 10, 0), 50000);
        cicloCompleto("2026-11");
        venta(a[1], LocalDateTime.of(2026, 12, 3, 10, 0), 20000);
        ConvenioConfig apagada = new ConvenioConfig(false, new org.springframework.mock.env.MockEnvironment());
        CierreConvenioService fApagada = new CierreConvenioService(fJdbc, null, null, apagada, "80022222-2", null);
        assertThrows(IllegalStateException.class, () -> enFarmacia(() -> fApagada.proponer(PAR_EN_FARMACIA, "2026-12", false, null, null)));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.lote where empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
        // Los descuentos de lo ya aplicado no dependen de la red: la deuda existe y la empleadora la recupera.
        List<ConvenioLoteDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null);
        assertEquals(1, plan.size());
        monto(50000, plan.get(0).monto);
    }

    // ---- 14 ampliada (B2): con un lote existente, inicio_red no se mueve hacia atrás; hacia adelante sí y queda auditado ----
    @Test
    void inicioDeRedNoRetrocedeConLotes() {
        long[] a = conveniado("778899433", "IT LOTE INICIO");
        long previa = venta(a[1], LocalDateTime.of(2026, 10, 20, 10, 0), 33000);
        venta(a[1], LocalDateTime.of(2026, 11, 20, 10, 0), 44000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        monto(44000, lote(fJdbc, uuid).get("total"));
        CierreConfigService fConfig = farmacia.getBean(CierreConfigService.class);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> fConfig.configurar(PAR_EN_FARMACIA, null, null, java.time.LocalDate.of(2026, 10, 1), "traer octubre", 5L));
        assertTrue(e.getMessage().contains("hacia adelante"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> fConfig.configurar(PAR_EN_FARMACIA, null, null, java.time.LocalDate.of(2026, 12, 1), " ", 5L));
        assertEquals(java.sql.Date.valueOf("2026-11-01"), fJdbc.queryForObject("select inicio_red from convenio.empresa_par where id = ?", java.sql.Date.class, PAR_EN_FARMACIA));
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.lote_item where venta_credito_id = ? and vigente", Integer.class, previa));
        assertEquals(1, fConfig.configurar(PAR_EN_FARMACIA, null, null, java.time.LocalDate.of(2026, 12, 1), "arranque corrido por la fase 0", 5L));
        assertEquals(java.sql.Date.valueOf("2026-12-01"), fJdbc.queryForObject("select inicio_red from convenio.empresa_par where id = ?", java.sql.Date.class, PAR_EN_FARMACIA));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.auditoria_llamada where empresa_par_id = ? and operacion = 'convenioEmpresaParCierre'"
                + " and error like '%inicio_red=2026-11-01→2026-12-01%arranque corrido por la fase 0'", Integer.class, PAR_EN_FARMACIA));
    }

    @Autowired private org.springframework.context.ApplicationContext bCtx;

    private org.springframework.context.ApplicationContext applicationContextBodega() {
        return bCtx;
    }

    // ---- 12 (c, B5): red apagada con el lote CONFIRMADO → queda congelado; al prender se aplica en las dos sin duplicar ----
    @Test
    void redApagadaConLoteConfirmadoSeAplicaAlPrender() {
        long[] a = conveniado("778899434", "IT LOTE CONGELADO");
        venta(a[1], LocalDateTime.of(2026, 11, 18, 10, 0), 90000);
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        farmaciaEnvia();
        enBodega(() -> bCierres.confirmar(uuid, null));
        ConvenioConfig fConfig = farmacia.getBean(ConvenioConfig.class);
        org.springframework.test.util.ReflectionTestUtils.setField(fConfig, "habilitada", false);
        try {
            for (int i = 0; i < 3; i++) {
                reintentarYa(bJdbc, PAR_EN_BODEGA);
                assertEquals(0, bodegaEnvia());
            }
            assertEquals(0, farmaciaEnvia());
            assertEquals("CONFIRMADO", lote(bJdbc, uuid).get("estado"));
            assertEquals("PROPUESTO", lote(fJdbc, uuid).get("estado"));
            assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
            assertEquals("ABIERTO", fJdbc.queryForObject("select estado::text from financiero.venta_credito where cliente_id = ?", String.class, a[1]));
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(fConfig, "habilitada", true);
        }
        reintentarYa(bJdbc, PAR_EN_BODEGA);
        assertEquals(1, bodegaEnvia());
        farmaciaEnvia();
        bodegaEnvia();
        assertEquals("APLICADO", lote(fJdbc, uuid).get("estado"));
        assertEquals("APLICADO", lote(bJdbc, uuid).get("estado"));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ?", Integer.class, PAR_EN_FARMACIA));
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ?", Integer.class, PAR_EN_BODEGA));
        assertEquals(1, bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).size());
    }

    // ---- rendimiento: proponer con un mes de ventas (400 vinculados × 15 ventas = 6.000 cuotas), objetivo < 30 s ----
    @Test
    void rendimientoProponerUnMesDeVentas() {
        int n = 400, porCabeza = 15;
        bJdbc.update("insert into personas.persona (nombre, documento) select 'IT PERF ' || g, '7788994' || lpad(g::text, 4, '0') from generate_series(1, ?) g", n);
        bJdbc.update("insert into personas.funcionario (persona_id, activo, fecha_ingreso) select id, true, now() from personas.persona where documento like '7788994____'");
        fJdbc.update("insert into personas.persona (nombre, documento) select 'IT PERF ' || g, '7788994' || lpad(g::text, 4, '0') from generate_series(1, ?) g", n);
        fJdbc.update("insert into personas.cliente (persona_id, credito, tipo, activo) select id, 5000000, cast('CONVENIADO' as personas.tipo_cliente), true"
                + " from personas.persona where documento like '7788994____'");
        Map<String, Long> fids = new HashMap<>();
        for (Map<String, Object> r : bJdbc.queryForList("select f.id, p.documento from personas.funcionario f join personas.persona p on p.id = f.persona_id where p.documento like '7788994____'"))
            fids.put((String) r.get("documento"), ((Number) r.get("id")).longValue());
        for (Map<String, Object> r : fJdbc.queryForList("select c.id, p.documento, p.nombre from personas.cliente c join personas.persona p on p.id = c.persona_id where p.documento like '7788994____'"))
            fJdbc.update("insert into convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico, id_remoto, cliente_id, estado, version, nombre_remoto)"
                    + " values (?, 'CI', ?, ?, ?, 'ACTIVO', 1, ?)", PAR_EN_FARMACIA, r.get("documento"), String.valueOf(fids.get((String) r.get("documento"))), r.get("id"), r.get("nombre"));
        Long base = fJdbc.queryForObject("select coalesce(max(id), 0) from financiero.venta_credito where sucursal_id = ?", Long.class, SUC);
        Long baseCuota = fJdbc.queryForObject("select coalesce(max(id), 0) from financiero.venta_credito_cuota where sucursal_id = ?", Long.class, SUC);
        fJdbc.update("insert into financiero.venta_credito (id, sucursal_id, cliente_id, cantidad_cuotas, valor_total, saldo_total, estado, creado_en)"
                + " select ? + row_number() over (), ?, c.id, 1, 10000 + k * 1000, 10000 + k * 1000, cast('ABIERTO' as financiero.estado_venta_credito),"
                + "        timestamp '2026-11-01 08:00' + (k * interval '1 day') + (c.id % 600) * interval '1 minute'"
                + " from personas.cliente c join personas.persona p on p.id = c.persona_id cross join generate_series(1, ?) k where p.documento like '7788994____'",
                base, SUC, porCabeza);
        fJdbc.update("insert into financiero.venta_credito_cuota (id, venta_credito_id, sucursal_id, valor, activo, vencimiento, creado_en)"
                + " select ? + row_number() over (order by v.id), v.id, v.sucursal_id, v.valor_total, true, v.creado_en + interval '30 days', v.creado_en"
                + " from financiero.venta_credito v where v.sucursal_id = ? and v.id > ?", baseCuota, SUC, base);
        long t0 = System.nanoTime();
        String uuid = enFarmacia(() -> fCierres.proponer(PAR_EN_FARMACIA, "2026-11", false, null, null));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("CONVENIO_PERF proponer " + (n * porCabeza) + " cuotas: " + ms + " ms");
        assertEquals(n * porCabeza, fJdbc.queryForObject("select count(*) from convenio.lote_item where lote_id = ?", Integer.class, lote(fJdbc, uuid).get("id")));
        long t1 = System.nanoTime();
        assertEquals(1, farmaciaEnvia());
        long msEnvio = (System.nanoTime() - t1) / 1_000_000;
        System.out.println("CONVENIO_PERF envío y recepción del lote: " + msEnvio + " ms");
        assertEquals("PROPUESTO", lote(bJdbc, uuid).get("estado"));
        assertTrue(ms < 30_000, "proponer tardó " + ms + " ms");
    }
}
