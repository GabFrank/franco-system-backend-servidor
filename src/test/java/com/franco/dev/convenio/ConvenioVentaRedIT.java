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
 * F4 v2 (venta por venta) punta a punta entre DOS instancias del central (#746): Farmacia (segundo contexto,
 * alpha_farmacia_it) es la VENDEDORA y Bodega (contexto del test, alpha_it) la EMPLEADORA. HTTP real por la bandeja.
 *
 * NO corre en CI: -Dit.convenio.db2=jdbc:postgresql://.../alpha_farmacia_it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "convenio.red.enabled=true", "convenio.propio.nombre=Bodega IT", "convenio.propio.ruc=80011111-1",
        "convenio.bandeja.demora-inicial-ms=3600000", "convenio.vencidos.demora-inicial-ms=3600000"})
@ActiveProfiles({"dev", "user-dev"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.convenio.db2", matches = "jdbc:.*")
class ConvenioVentaRedIT {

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
    static final long OTRO_PAR = 900003L; // un tercer par, con su propia clave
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
    @Autowired private VentaRedService bVentas;
    @Autowired private VentaRedDescuentos bDescuentos;
    @Autowired private CierrePeriodoService bCierres;

    private ConfigurableApplicationContext farmacia;
    private int puertoFarmacia;
    private JdbcTemplate fJdbc;
    private VentaRedService fVentas;
    private CierrePeriodoService fCierres;
    private com.franco.dev.service.rrhh.CreditoConvenioService fCredito;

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
        fVentas = farmacia.getBean(VentaRedService.class);
        fCierres = farmacia.getBean(CierrePeriodoService.class);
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
            j.update("delete from rrhh.liquidacion_item where referencia_tipo = 'CONVENIO_RED'");
            for (String t : new String[]{"venta_red_evento", "venta_red_descuento", "venta_red_ajuste"})
                j.update("delete from convenio." + t + " where venta_red_id in (select id from convenio.venta_red where empresa_par_id in (?,?))", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.venta_red where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.cierre_periodo where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.periodo_cerrado where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.limite_empleadora where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.adhesion where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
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
            j.update("delete from convenio.venta_red_descuento_revertido where empresa_par_id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, OTRO_PAR);
            j.update("delete from convenio.empresa_par where id in (?,?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA, OTRO_PAR);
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
        bJdbc.update("insert into convenio.adhesion (funcionario_id, empresa_par_id, tipo, activo, constancia) values (?, ?, 'COMPLETA', true, 'it')", fid, PAR_EN_BODEGA);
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

    private Map<String, Object> ventaRed(JdbcTemplate j, String rol) {
        return j.queryForMap("select *, uuid::text as u from convenio.venta_red where rol = ? and empresa_par_id in (?,?) order by id desc limit 1",
                rol, PAR_EN_BODEGA, PAR_EN_FARMACIA);
    }

    private static void monto(long esperado, Object v) {
        assertEquals(0, BigDecimal.valueOf(esperado).compareTo(new BigDecimal(v.toString())), "monto " + v);
    }

    private int emitir() {
        return enFarmacia(() -> fVentas.emitirPar(PAR_EN_FARMACIA));
    }

    // ---- 1 + 19: venta → VIGENTE en la empleadora; la anterior a inicio_red no viaja (sincronización inicial desde inicio_red) ----
    @Test
    void ventaViajaYQuedaVigente() {
        long[] a = conveniado("778899401", "IT RED ANA");
        venta(a[1], LocalDateTime.of(2026, 10, 31, 23, 0), 40000); // antes de inicio_red
        venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 150000);
        assertEquals(1, emitir());
        assertEquals(0, emitir()); // ya emitida
        Map<String, Object> vf = ventaRed(fJdbc, "VENDEDORA");
        assertEquals("2026-11", vf.get("periodo"));
        assertEquals(1, farmaciaEnvia());
        Map<String, Object> vb = ventaRed(bJdbc, "EMPLEADORA");
        assertEquals(vf.get("u"), vb.get("u"));
        assertEquals("VIGENTE", vb.get("estado"));
        assertEquals(a[0], ((Number) vb.get("funcionario_id")).longValue());
        monto(150000, vb.get("monto"));
    }

    // ---- 2: cancelación → ANULADA en las dos ----
    @Test
    void ventaCanceladaQuedaAnulada() {
        long[] a = conveniado("778899402", "IT RED BETO");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 90000);
        emitir();
        farmaciaEnvia();
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc, SUC);
        assertEquals(1, emitir());
        assertEquals("ANULADA", ventaRed(fJdbc, "VENDEDORA").get("estado"));
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADA", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
    }

    // ---- 3 + 4: reclamo → fuera del descuento; rechazado → vuelve a VIGENTE ----
    @Test
    void reclamoSaleDelDescuentoYVuelveAlRechazarse() {
        long[] a = conveniado("778899403", "IT RED CARLA");
        venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 80000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        enBodega(() -> bVentas.reclamar(u, "NO_RECONOCIDA", "dice que no compró", null));
        assertTrue(bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).isEmpty());
        assertEquals(1, bodegaEnvia());
        assertEquals("EN_RECLAMO", ventaRed(fJdbc, "VENDEDORA").get("estado"));
        enFarmacia(() -> fVentas.rechazarReclamo(u, "ticket firmado por el funcionario", null));
        assertEquals(1, farmaciaEnvia());
        assertEquals("VIGENTE", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
        List<VentaRedDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null);
        assertEquals(1, plan.size());
        monto(80000, plan.get(0).monto);
        assertEquals("COMPRAS EN Farmacia IT - 2026-11", plan.get(0).descripcion);
    }

    // ---- 7 + 12 + 13: descuento repone el crédito; cierre confirmado → deuda única ----
    @Test
    void descuentoReponeCreditoYCierreCreaDeudaUnica() {
        long[] a = conveniado("778899404", "IT RED DANI");
        venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 100000);
        venta(a[1], LocalDateTime.of(2026, 11, 20, 10, 0), 50000);
        emitir();
        assertEquals(2, farmaciaEnvia());
        assertEquals(350000.0, saldoEnFarmacia(a[1]), 0.001); // 500.000 − 150.000 en compras abiertas
        // Tope parcial: entra 120.000 de 150.000, prioridad por fecha.
        List<VentaRedDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-11", new BigDecimal("120000"), "MENSUAL", -1L);
        assertEquals(1, plan.size());
        monto(120000, plan.get(0).monto);
        Map<String, Object> r = new HashMap<>();
        r.put("par_id", PAR_EN_BODEGA);
        r.put("monto", plan.get(0).monto);
        r.put("item_id", null);
        enBodega(() -> {
            bDescuentos.sincronizar("MENSUAL", -1L, a[0], "2026-11", Collections.singletonList(r));
            return null;
        });
        // El borrador no avisa nada: la vendedora no se entera hasta que se paga la liquidación (2026-12-16).
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ?",
                Integer.class, PAR_EN_BODEGA));
        assertEquals(350000.0, saldoEnFarmacia(a[1]), 0.001);
        enBodega(() -> bDescuentos.avisarAprobacion("MENSUAL", -1L));
        assertEquals(java.util.Arrays.asList("DESCUENTO_APLICADO", "DESCUENTO_APLICADO"), bJdbc.queryForList(
                "select tipo from convenio.bandeja_salida where empresa_par_id = ? and estado = 'PENDIENTE' order by id", String.class, PAR_EN_BODEGA));
        bodegaEnvia(); // DESCUENTO_APLICADO x2 (100.000 + 20.000); el conteo de procesar() incluye reintentos
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and estado <> 'ENVIADO'",
                Integer.class, PAR_EN_BODEGA));
        monto(120000, fJdbc.queryForObject("select sum(monto_descontado) from convenio.venta_red_descuento where rol = 'VENDEDORA' and vigente", BigDecimal.class));
        // Liquidación pagada: lo descontado ya se cobró y el crédito vuelve en la vendedora (500.000 − 150.000 + 120.000).
        assertEquals(470000.0, saldoEnFarmacia(a[1]), 0.001);
        // Anexo del recibo: una fila por venta con lo descontado y el remanente (prioridad por fecha).
        List<Map<String, Object>> anexo = bDescuentos.anexo("MENSUAL", -1L);
        assertEquals(2, anexo.size());
        assertEquals("Farmacia IT", anexo.get(0).get("empresa"));
        monto(100000, anexo.get(0).get("monto_descontado"));
        monto(0, anexo.get(0).get("remanente"));
        monto(50000, anexo.get(1).get("monto_venta"));
        monto(20000, anexo.get(1).get("monto_descontado"));
        monto(30000, anexo.get(1).get("remanente"));
        // Cierre del período: la vendedora lo emite, la empleadora confirma, la deuda se crea sola por 150.000.
        BigDecimal total = enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11"));
        monto(150000, total);
        assertEquals(1, farmaciaEnvia());
        assertEquals("CONFIRMADO", bJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'EMPLEADORA' and empresa_par_id = ?", String.class, PAR_EN_BODEGA));
        assertEquals(1, bodegaEnvia()); // CIERRE_CONFIRMADO → deuda propuesta
        assertEquals("CONFIRMADO", fJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'VENDEDORA' and empresa_par_id = ?", String.class, PAR_EN_FARMACIA));
        farmaciaEnvia(); // DEUDA_PROPUESTA → Bodega la confirma sola
        Map<String, Object> db = bJdbc.queryForMap("select * from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", PAR_EN_BODEGA);
        monto(150000, db.get("monto"));
        bodegaEnvia(); // la confirmación de la deuda vuelve a Farmacia
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and estado <> 'ENVIADO'",
                Integer.class, PAR_EN_BODEGA));
        // Anular la liquidación pagada: el crédito vuelve a ocuparse.
        enBodega(() -> bDescuentos.revertir("MENSUAL", -1L, "LIQUIDACION_ANULADA"));
        assertEquals(java.util.Arrays.asList("DESCUENTO_REVERTIDO", "DESCUENTO_REVERTIDO"), bJdbc.queryForList(
                "select tipo from convenio.bandeja_salida where empresa_par_id = ? and estado = 'PENDIENTE' order by id", String.class, PAR_EN_BODEGA));
        bodegaEnvia();
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.venta_red_descuento where rol = 'VENDEDORA' and vigente", Integer.class));
        assertEquals(350000.0, saldoEnFarmacia(a[1]), 0.001);
    }

    /** Crédito disponible del cliente en Farmacia, como lo ve el POS (ClienteResolver.saldo). */
    private double saldoEnFarmacia(long clienteId) {
        return enFarmacia(() -> farmacia.getBean(com.franco.dev.graphql.personas.resolver.ClienteResolver.class).saldo(
                farmacia.getBean(com.franco.dev.service.personas.ClienteService.class).findById(clienteId).get()));
    }

    // ---- 8 + 9: venta en tránsito al cierre → el cierre la trae; venta emitida después del cierre → fuera de término ----
    @Test
    void cierreTraeVentaEnTransitoYLaTardiaVaAlMesSiguiente() {
        long[] a = conveniado("778899405", "IT RED EMA");
        venta(a[1], LocalDateTime.of(2026, 11, 30, 23, 59, 59), 70000);
        emitir(); // queda en la bandeja, sin enviar
        enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11"));
        venta(a[1], LocalDateTime.of(2026, 11, 30, 23, 0), 30000); // replicada tarde
        emitir();
        Map<String, Object> tardia = ventaRed(fJdbc, "VENDEDORA");
        assertEquals("2026-12", tardia.get("periodo"));
        assertEquals(Boolean.TRUE, tardia.get("fuera_termino"));
        // Se entrega solo el cierre primero (simula desorden): la empleadora crea la venta desde el cierre.
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() + interval '1 hour' where tipo = 'VENTA_CONVENIO'");
        farmaciaEnvia();
        assertEquals("CONFIRMADO", bJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'EMPLEADORA'", String.class));
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.venta_red where rol = 'EMPLEADORA' and periodo = '2026-11'", Integer.class));
    }

    // ---- 5: reclamo por monto → la vendedora corrige → vigente con el monto nuevo en las dos ----
    @Test
    void correccionCierraElReclamoConMontoNuevo() {
        long[] a = conveniado("778899406", "IT RED FABI");
        venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 120000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        enBodega(() -> bVentas.reclamar(u, "MONTO", "eran 100.000", null));
        assertEquals(1, bodegaEnvia());
        enFarmacia(() -> fVentas.corregir(u, new BigDecimal("100000"), "ticket con error de carga", null));
        assertEquals(1, farmaciaEnvia());
        Map<String, Object> vb = ventaRed(bJdbc, "EMPLEADORA");
        Map<String, Object> vf = ventaRed(fJdbc, "VENDEDORA");
        assertEquals("VIGENTE", vb.get("estado"));
        assertEquals("VIGENTE", vf.get("estado"));
        monto(100000, vb.get("monto"));
        assertEquals(vf.get("hash_sha256"), vb.get("hash_sha256"));
        assertEquals(vf.get("version"), vb.get("version"));
        monto(100000, bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).get(0).monto);
    }

    // ---- 20: mensajes de otro par (otra clave) no tocan ventas, descuentos, límites ni cierres de este par ----
    @Test
    void mensajesDeOtroParNoTocanLoDeEstePar() throws Exception {
        long[] a = conveniado("778899424", "IT RED OTRO");
        venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 90000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        Long vId = ((Number) ventaRed(fJdbc, "VENDEDORA").get("id")).longValue();
        Long cid = fJdbc.queryForObject("select cliente_id from convenio.vinculo where empresa_par_id = ?", Long.class, PAR_EN_FARMACIA);
        Long proF = fJdbc.queryForObject("select min(id) from personas.proveedor", Long.class);
        Long cliF = fJdbc.queryForObject("select min(id) from personas.cliente where id > 0", Long.class);
        fJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, inicio_red, cliente_id, proveedor_id)"
                + " values (?, 'Otra IT', '80033333-3', 'https://otra.invalid', 'AMBAS', true, date '2026-11-01', ?, ?)", OTRO_PAR, cliF, proF);
        Long proB = bJdbc.queryForObject("select min(id) from personas.proveedor", Long.class);
        Long cliB = bJdbc.queryForObject("select min(id) from personas.cliente where id > 0", Long.class);
        bJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, activo, inicio_red, cliente_id, proveedor_id)"
                + " values (?, 'Otra IT', '80033333-3', 'https://otra.invalid', 'AMBAS', true, date '2026-11-01', ?, ?)", OTRO_PAR, cliB, proB);
        String desc = java.util.UUID.randomUUID().toString();
        fJdbc.update("insert into convenio.venta_red_descuento (uuid, rol, venta_red_id, periodo, monto_descontado, remanente)"
                + " values (cast(? as uuid), 'VENDEDORA', ?, '2026-11', 90000, 0)", desc, vId);
        Double credito = fJdbc.queryForObject("select credito from personas.cliente where id = ?", Double.class, cid);
        // En Farmacia (vendedora), mensajes que llegan con la clave de OTRO par sobre la venta de Bodega.
        String[][] aFarmacia = {
                {"RECLAMO_ABIERTO", "{\"ventaUuid\":\"" + u + "\",\"version\":9,\"vistoDelPar\":1,\"motivo\":\"NO_RECONOCIDA\"}"},
                {"NO_DESCONTAR", "{\"ventaUuid\":\"" + u + "\",\"version\":9,\"vistoDelPar\":1,\"motivo\":\"x\"}"},
                {"DESCUENTO_APLICADO", "{\"descuentoUuid\":\"" + java.util.UUID.randomUUID() + "\",\"ventaUuid\":\"" + u
                        + "\",\"periodo\":\"2026-11\",\"montoDescontado\":\"90000\",\"remanente\":\"0\",\"descontadoAlFuncionario\":true}"},
                {"DESCUENTO_REVERTIDO", "{\"descuentoUuid\":\"" + desc + "\",\"motivo\":\"LIQUIDACION_ANULADA\"}"},
                {"LIMITE_ASIGNADO", "{\"idRemotoFuncionario\":\"" + a[0] + "\",\"limite\":\"9000000\",\"vigenteDesde\":\"2026-11-01\"}"},
        };
        for (String[] m : aFarmacia) {
            com.fasterxml.jackson.databind.JsonNode p = objectMapper.readTree(m[1]);
            try {
                enFarmacia(() -> { fVentas.recibir(OTRO_PAR, java.util.UUID.randomUUID(), m[0], p); return null; });
            } catch (RuntimeException rechazado) {
                // rechazado: también vale; lo que importa es que no cambió nada
            }
        }
        Map<String, Object> vf = ventaRed(fJdbc, "VENDEDORA");
        assertEquals("VIGENTE", vf.get("estado"));
        assertEquals(0, ((Number) vf.get("version_empleadora")).intValue());
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.venta_red_descuento where venta_red_id = ?", Integer.class, vId));
        assertTrue(fJdbc.queryForObject("select vigente from convenio.venta_red_descuento where uuid = cast(? as uuid)", Boolean.class, desc),
                "un DESCUENTO_REVERTIDO de otro par no revierte el descuento de este");
        assertNull(fJdbc.queryForObject("select limite_asignado from convenio.vinculo where empresa_par_id = ?", BigDecimal.class, PAR_EN_FARMACIA));
        assertEquals(credito, fJdbc.queryForObject("select credito from personas.cliente where id = ?", Double.class, cid));
        // En Bodega (empleadora): otro par no puede anular, corregir ni rechazar la venta de Farmacia, ni mandarla como suya.
        String[][] aBodega = {
                {"VENTA_ANULADA", "{\"ventaUuid\":\"" + u + "\",\"version\":9,\"vistoDelPar\":0,\"motivo\":\"x\"}"},
                {"VENTA_CORREGIDA", "{\"ventaUuid\":\"" + u + "\",\"version\":9,\"vistoDelPar\":0,\"montoNuevo\":\"1\",\"motivo\":\"x\"}"},
                {"RECLAMO_RECHAZADO", "{\"ventaUuid\":\"" + u + "\",\"version\":9,\"vistoDelPar\":0,\"evidencia\":\"x\"}"},
        };
        for (String[] m : aBodega) {
            com.fasterxml.jackson.databind.JsonNode p = objectMapper.readTree(m[1]);
            try {
                enBodega(() -> { bVentas.recibir(OTRO_PAR, java.util.UUID.randomUUID(), m[0], p); return null; });
            } catch (RuntimeException rechazado) {
                // idem
            }
        }
        Map<String, Object> vb = ventaRed(bJdbc, "EMPLEADORA");
        assertEquals("VIGENTE", vb.get("estado"));
        monto(90000, vb.get("monto"));
        assertEquals(1, ((Number) vb.get("version")).intValue());
        // VENTA_CONVENIO firmada como Farmacia pero llegada por la clave de otro par: se rechaza por RUC.
        Map<String, Object> venta = new java.util.LinkedHashMap<>();
        venta.put("ventaUuid", java.util.UUID.randomUUID().toString());
        venta.put("version", 1);
        venta.put("rucVendedora", "80022222-2");
        venta.put("rucEmpleadora", "80011111-1");
        venta.put("fecha", "2026-11-10T10:00:00-03:00");
        venta.put("monto", "1000");
        com.fasterxml.jackson.databind.JsonNode pv = objectMapper.valueToTree(venta);
        assertThrows(ConvenioErrorPermanente.class, () -> enBodega(() -> { bVentas.recibir(OTRO_PAR, java.util.UUID.randomUUID(), "VENTA_CONVENIO", pv); return null; }));
        // Respuesta a un cierre de este par con la clave de otro: «cierre desconocido».
        monto(90000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11")));
        String cu = fJdbc.queryForObject("select uuid::text from convenio.cierre_periodo where empresa_par_id = ? and rol = 'VENDEDORA'", String.class, PAR_EN_FARMACIA);
        com.fasterxml.jackson.databind.JsonNode pc = objectMapper.readTree("{\"cierreUuid\":\"" + cu + "\",\"version\":1,\"periodo\":\"2026-11\",\"huella\":\"x\"}");
        assertThrows(ConvenioErrorPermanente.class, () -> enFarmacia(() -> { fCierres.recibir(OTRO_PAR, java.util.UUID.randomUUID(), "CIERRE_CONFIRMADO", pc); return null; }));
        assertEquals("PROPUESTO", fJdbc.queryForObject("select estado from convenio.cierre_periodo where uuid = cast(? as uuid) and rol = 'VENDEDORA'", String.class, cu));
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id in (?, ?)", Integer.class, PAR_EN_FARMACIA, OTRO_PAR));
    }

    // ---- 6: «no descontar» → fuera del descuento al funcionario, la venta sigue en la deuda ----
    @Test
    void noDescontarSaleDelReciboPeroQuedaEnLaDeuda() {
        long[] a = conveniado("778899407", "IT RED GABI");
        venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 60000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        enBodega(() -> bVentas.noDescontar(u, "la empresa asume el consumo", null));
        assertTrue(bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).isEmpty());
        bodegaEnvia();
        assertEquals("NO_DESCONTAR", ventaRed(fJdbc, "VENDEDORA").get("estado"));
        monto(60000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11")));
    }

    // ---- 10: funcionario sin adhesión al recibir → pendiente de vínculo; RRHH la vincula a mano ----
    @Test
    void ventaSinAdhesionQuedaPendienteYSeVincula() {
        long[] a = conveniado("778899408", "IT RED HUGO");
        bJdbc.update("update convenio.adhesion set activo = false where funcionario_id = ?", a[0]);
        venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 45000);
        emitir();
        farmaciaEnvia();
        Map<String, Object> vb = ventaRed(bJdbc, "EMPLEADORA");
        assertEquals("PENDIENTE_VINCULO", vb.get("estado"));
        String u = String.valueOf(vb.get("u"));
        assertThrows(IllegalArgumentException.class, () -> enBodega(() -> bVentas.vincular(u, a[0], null)));
        bJdbc.update("update convenio.adhesion set activo = true where funcionario_id = ?", a[0]);
        enBodega(() -> bVentas.vincular(u, a[0], null));
        assertEquals("VIGENTE", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
        assertEquals(1, bDescuentos.planificar(a[0], "2026-11", new BigDecimal("1000000"), null, null).size());
    }

    // ---- 11: límite por empresa fijado por la empleadora, sin pasar de lo descontable ----
    @Test
    void limiteAsignadoLlegaALaVendedoraYNoPasaDeLoDescontable() {
        long[] a = conveniado("778899409", "IT RED INES");
        assertThrows(IllegalArgumentException.class,
                () -> enBodega(() -> { bVentas.asignarLimite(PAR_EN_BODEGA, a[0], new BigDecimal("300000"), new BigDecimal("250000"), null); return null; }));
        enBodega(() -> { bVentas.asignarLimite(PAR_EN_BODEGA, a[0], new BigDecimal("200000"), new BigDecimal("250000"), null); return null; });
        assertEquals(1, bodegaEnvia());
        monto(200000, fJdbc.queryForObject("select limite_asignado from convenio.vinculo where cliente_id = ?", BigDecimal.class, a[1]));
        assertEquals(200000d, fJdbc.queryForObject("select credito from personas.cliente where id = ?", Double.class, a[1]), 0.001);
    }

    // ---- 14: las dos empresas cambian la misma venta a la vez → las copias tienen que terminar iguales ----
    @Test
    void cambiosCruzadosTerminanIguales() {
        long[] a = conveniado("778899410", "IT RED JUAN");
        venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 90000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        enBodega(() -> bVentas.reclamar(u, "MONTO", "eran 80.000", null));
        enFarmacia(() -> fVentas.corregir(u, new BigDecimal("80000"), "corrección de caja", null));
        bodegaEnvia();
        farmaciaEnvia();
        Map<String, Object> vb = ventaRed(bJdbc, "EMPLEADORA");
        Map<String, Object> vf = ventaRed(fJdbc, "VENDEDORA");
        monto(80000, vb.get("monto"));
        monto(80000, vf.get("monto"));
        // La vendedora corrigió sin ver el reclamo: el reclamo sigue abierto en las dos, con el monto nuevo.
        assertEquals("EN_RECLAMO", vb.get("estado"));
        assertEquals("EN_RECLAMO", vf.get("estado"));
        assertEquals(vf.get("version"), vb.get("version"));
        assertEquals(vf.get("version_empleadora"), vb.get("version_empleadora"));
        assertEquals(vf.get("hash_sha256"), vb.get("hash_sha256"));
        enBodega(() -> bVentas.retirarReclamo(u, null));
        bodegaEnvia();
        assertEquals("VIGENTE", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
        assertEquals("VIGENTE", ventaRed(fJdbc, "VENDEDORA").get("estado"));
    }

    // ---- 4b: reclamo abierto al cierre → queda fuera; al retirarse entra en el período siguiente ----
    @Test
    void reclamoAbiertoAlCierrePasaAlMesSiguiente() {
        long[] a = conveniado("778899412", "IT RED LUIS");
        venta(a[1], LocalDateTime.of(2026, 11, 5, 10, 0), 80000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        venta(a[1], LocalDateTime.of(2026, 11, 6, 10, 0), 50000);
        emitir();
        farmaciaEnvia();
        enBodega(() -> bVentas.reclamar(u, "NO_RECONOCIDA", "lo está revisando", null));
        bodegaEnvia();
        monto(50000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11")));
        farmaciaEnvia();
        assertEquals("CONFIRMADO", bJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'EMPLEADORA' and empresa_par_id = ?",
                String.class, PAR_EN_BODEGA));
        enBodega(() -> bVentas.retirarReclamo(u, null));
        bodegaEnvia();
        List<VentaRedDescuentos.Linea> plan = bDescuentos.planificar(a[0], "2026-12", new BigDecimal("1000000"), null, null);
        assertEquals(1, plan.size());
        monto(130000, plan.get(0).monto); // la de 50.000 no se descontó en noviembre: sigue como remanente
        monto(80000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-12"))); // la deuda de diciembre suma solo la retirada
    }

    // ---- 15: venta ya descontada que se anula → reintegro HABER en la liquidación siguiente, una sola vez ----
    @Test
    void ventaDescontadaAnuladaGeneraReintegro() {
        long[] a = conveniado("778899413", "IT RED MARA");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 8, 10, 0), 100000);
        emitir();
        farmaciaEnvia();
        Map<String, Object> r = new HashMap<>();
        r.put("par_id", PAR_EN_BODEGA);
        r.put("monto", new BigDecimal("100000"));
        r.put("item_id", null);
        enBodega(() -> { bDescuentos.sincronizar("MENSUAL", -11L, a[0], "2026-11", Collections.singletonList(r)); return null; });
        bodegaEnvia();
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc, SUC);
        emitir();
        farmaciaEnvia();
        assertEquals("ANULADA", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
        List<VentaRedDescuentos.Linea> re = bDescuentos.reintegros(a[0], "MENSUAL", -12L);
        assertEquals(1, re.size());
        monto(100000, re.get(0).monto);
        assertEquals("REINTEGRO COMPRAS EN Farmacia IT", re.get(0).descripcion);
        // La liquidación siguiente lo toma: ya no aparece para otra.
        enBodega(() -> { bDescuentos.sincronizar("MENSUAL", -12L, a[0], "2026-12", Collections.emptyList(), true); return null; });
        assertTrue(bDescuentos.reintegros(a[0], "MENSUAL", -13L).isEmpty());
        assertEquals(1, bDescuentos.reintegros(a[0], "MENSUAL", -12L).size());
        // Si esa liquidación se anula, el reintegro vuelve a quedar pendiente.
        enBodega(() -> bDescuentos.revertir("MENSUAL", -12L, "LIQUIDACION_ANULADA"));
        assertEquals(1, bDescuentos.reintegros(a[0], "MENSUAL", -13L).size());
    }

    // ---- 15b: mensajes desordenados (la corrección llega antes que la venta) y duplicados ----
    // ---- La reversión de un descuento llega antes que el descuento: el descuento entra ya revertido ----
    @Test
    void reversionAntesQueElDescuentoNoLoDejaVigente() throws Exception {
        long[] a = conveniado("778899434", "IT RED ORDEN");
        venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 150000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(fJdbc, "VENDEDORA").get("u"));
        Long vId = ((Number) ventaRed(fJdbc, "VENDEDORA").get("id")).longValue();
        double saldo = saldoEnFarmacia(a[1]);
        String desc = java.util.UUID.randomUUID().toString();
        com.fasterxml.jackson.databind.JsonNode rev = objectMapper.readTree(
                "{\"descuentoUuid\":\"" + desc + "\",\"motivo\":\"LIQUIDACION_ANULADA\"}");
        com.fasterxml.jackson.databind.JsonNode apl = objectMapper.readTree("{\"descuentoUuid\":\"" + desc + "\",\"ventaUuid\":\"" + u
                + "\",\"periodo\":\"2026-11\",\"montoDescontado\":\"150000\",\"remanente\":\"0\",\"descontadoAlFuncionario\":true}");
        enFarmacia(() -> { fVentas.recibir(PAR_EN_FARMACIA, java.util.UUID.randomUUID(), VentaRedDescuentos.DESCUENTO_REVERTIDO, rev); return null; });
        enFarmacia(() -> { fVentas.recibir(PAR_EN_FARMACIA, java.util.UUID.randomUUID(), VentaRedDescuentos.DESCUENTO_APLICADO, apl); return null; });
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.venta_red_descuento where venta_red_id = ?", Integer.class, vId));
        assertFalse(fJdbc.queryForObject("select vigente from convenio.venta_red_descuento where uuid = cast(? as uuid)", Boolean.class, desc),
                "el descuento revertido antes de llegar no puede quedar vigente");
        assertEquals(saldo, saldoEnFarmacia(a[1]), 0.001);
        // Orden normal con otro descuento: aplicado y después revertido.
        String desc2 = java.util.UUID.randomUUID().toString();
        com.fasterxml.jackson.databind.JsonNode apl2 = objectMapper.readTree(apl.toString().replace(desc, desc2));
        com.fasterxml.jackson.databind.JsonNode rev2 = objectMapper.readTree(rev.toString().replace(desc, desc2));
        enFarmacia(() -> { fVentas.recibir(PAR_EN_FARMACIA, java.util.UUID.randomUUID(), VentaRedDescuentos.DESCUENTO_APLICADO, apl2); return null; });
        assertTrue(fJdbc.queryForObject("select vigente from convenio.venta_red_descuento where uuid = cast(? as uuid)", Boolean.class, desc2));
        enFarmacia(() -> { fVentas.recibir(PAR_EN_FARMACIA, java.util.UUID.randomUUID(), VentaRedDescuentos.DESCUENTO_REVERTIDO, rev2); return null; });
        assertFalse(fJdbc.queryForObject("select vigente from convenio.venta_red_descuento where uuid = cast(? as uuid)", Boolean.class, desc2));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.venta_red_descuento_revertido where empresa_par_id = ?",
                Integer.class, PAR_EN_FARMACIA), "solo la reversión adelantada deja marca");
    }

    @Test
    void mensajesDesordenadosYDuplicadosNoRompenLaCopia() {
        long[] a = conveniado("778899414", "IT RED NICO");
        venta(a[1], LocalDateTime.of(2026, 11, 9, 10, 0), 90000);
        emitir();
        String u = String.valueOf(ventaRed(fJdbc, "VENDEDORA").get("u"));
        enFarmacia(() -> fVentas.corregir(u, new BigDecimal("85000"), "error de carga en caja", null));
        // La venta queda demorada: sale primero la corrección, que la empleadora rechaza para reintentar.
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() + interval '1 hour' where tipo = 'VENTA_CONVENIO' and empresa_par_id = ?",
                PAR_EN_FARMACIA);
        assertEquals(0, farmaciaEnvia());
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.venta_red where uuid = cast(? as uuid)", Integer.class, u));
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ? and estado <> 'ENVIADO'", PAR_EN_FARMACIA);
        farmaciaEnvia();
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ? and estado <> 'ENVIADO'", PAR_EN_FARMACIA);
        farmaciaEnvia();
        Map<String, Object> vb = ventaRed(bJdbc, "EMPLEADORA");
        monto(85000, vb.get("monto"));
        assertEquals(ventaRed(fJdbc, "VENDEDORA").get("hash_sha256"), vb.get("hash_sha256"));
        int eventos = bJdbc.queryForObject("select count(*) from convenio.venta_red_evento where venta_red_id = ?", Integer.class, vb.get("id"));
        // Duplicado: se reenvía la corrección ya entregada → no cambia nada.
        fJdbc.update("update convenio.bandeja_salida set estado = 'PENDIENTE', proximo_intento = now() where tipo = 'VENTA_CORREGIDA' and empresa_par_id = ?",
                PAR_EN_FARMACIA);
        farmaciaEnvia();
        assertEquals(eventos, bJdbc.queryForObject("select count(*) from convenio.venta_red_evento where venta_red_id = ?", Integer.class, vb.get("id")));
        monto(85000, ventaRed(bJdbc, "EMPLEADORA").get("monto"));
    }

    // ---- 16: red apagada con descuentos encolados → no sale nada; al prender, sale una sola vez ----
    @Test
    void redApagadaRetieneLosDescuentosHastaPrender() {
        long[] a = conveniado("778899415", "IT RED OLGA");
        venta(a[1], LocalDateTime.of(2026, 11, 9, 10, 0), 40000);
        emitir();
        farmaciaEnvia();
        Map<String, Object> r = new HashMap<>();
        r.put("par_id", PAR_EN_BODEGA);
        r.put("monto", new BigDecimal("40000"));
        r.put("item_id", null);
        enBodega(() -> { bDescuentos.sincronizar("MENSUAL", -31L, a[0], "2026-11", Collections.singletonList(r)); return null; });
        enBodega(() -> bDescuentos.avisarAprobacion("MENSUAL", -31L));
        ConvenioConfig apagada = new ConvenioConfig(false, farmacia.getEnvironment());
        RestTemplate rt = new RestTemplate(new SimpleClientHttpRequestFactory());
        new ConvenioBandejaScheduler(apagada, bBandeja, bEmpresas, new ConvenioParCliente(rt, objectMapper, apagada)).ejecutar();
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = 'DESCUENTO_APLICADO'"
                + " and estado = 'PENDIENTE'", Integer.class, PAR_EN_BODEGA));
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.venta_red_descuento where rol = 'VENDEDORA' and vigente", Integer.class));
        bodegaEnvia();
        bodegaEnvia();
        monto(40000, fJdbc.queryForObject("select sum(monto_descontado) from convenio.venta_red_descuento where rol = 'VENDEDORA' and vigente", BigDecimal.class));
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.venta_red_descuento where rol = 'VENDEDORA'", Integer.class));
    }

    // ---- 14: egreso → la liquidación final toma todo lo pendiente (cualquier período) y el reintegro ----
    @Test
    void liquidacionFinalTomaTodoLoPendienteYElReintegro() {
        long[] a = conveniado("778899416", "IT RED PABLO");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 3, 10, 0), 100000);
        emitir();
        farmaciaEnvia();
        Map<String, Object> r = new HashMap<>();
        r.put("par_id", PAR_EN_BODEGA);
        r.put("monto", new BigDecimal("100000"));
        r.put("item_id", null);
        enBodega(() -> { bDescuentos.sincronizar("MENSUAL", -41L, a[0], "2026-11", Collections.singletonList(r)); return null; });
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc, SUC);
        emitir();
        venta(a[1], LocalDateTime.of(2026, 12, 4, 10, 0), 70000); // del mes en curso: en la final entra igual
        emitir();
        farmaciaEnvia();
        List<VentaRedDescuentos.Linea> re = bDescuentos.reintegros(a[0], "FINAL", -42L);
        assertEquals(1, re.size());
        monto(100000, re.get(0).monto);
        List<VentaRedDescuentos.Linea> plan = bDescuentos.planificar(a[0], null, new BigDecimal("1000000"), "FINAL", -42L);
        assertEquals(1, plan.size());
        monto(70000, plan.get(0).monto);
        Map<String, Object> r2 = new HashMap<>();
        r2.put("par_id", PAR_EN_BODEGA);
        r2.put("monto", plan.get(0).monto);
        r2.put("item_id", null);
        enBodega(() -> { bDescuentos.sincronizar("FINAL", -42L, a[0], null, Collections.singletonList(r2), true); return null; });
        assertTrue(bDescuentos.reintegros(a[0], "MENSUAL", -43L).isEmpty());
        assertTrue(bDescuentos.planificar(a[0], null, new BigDecimal("1000000"), "MENSUAL", -43L).isEmpty());
    }

    // ---- 17: empleadora sin liquidación en el sistema (Farmacia) → descuento manual del período, con excepciones ----
    @Test
    void descuentoManualDelPeriodoConExcepciones() {
        long[] a = conveniado("778899417", "IT RED QUIQUE");
        venta(a[1], LocalDateTime.of(2026, 11, 9, 10, 0), 30000);
        venta(a[1], LocalDateTime.of(2026, 11, 10, 10, 0), 20000);
        emitir();
        farmaciaEnvia();
        List<String> uuids = bJdbc.queryForList("select uuid::text from convenio.venta_red where rol = 'EMPLEADORA' and funcionario_id = ? order by fecha",
                String.class, a[0]);
        assertEquals(1, (int) enBodega(() -> bDescuentos.descuentoManual(PAR_EN_BODEGA, "2026-11", Collections.singletonList(uuids.get(1)))));
        bodegaEnvia();
        monto(30000, fJdbc.queryForObject("select sum(monto_descontado) from convenio.venta_red_descuento where rol = 'VENDEDORA' and vigente", BigDecimal.class));
        assertEquals(0, (int) enBodega(() -> bDescuentos.descuentoManual(PAR_EN_BODEGA, "2026-11", Collections.singletonList(uuids.get(1)))));
        // Se anula la venta ya descontada a mano → el reintegro sale en el reporte del período siguiente (planilla manual).
        long vc1 = fJdbc.queryForObject("select venta_credito_id from convenio.venta_red where uuid = cast(? as uuid) and rol = 'VENDEDORA'",
                Long.class, uuids.get(0));
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc1, SUC);
        emitir();
        farmaciaEnvia();
        enBodega(() -> bDescuentos.descuentoManual(PAR_EN_BODEGA, "2026-12", null));
        List<Map<String, Object>> rep = bDescuentos.reportePeriodo(PAR_EN_BODEGA, "2026-12");
        assertEquals(1, rep.size());
        monto(20000, rep.get(0).get("descontado")); // la que había quedado como excepción
        monto(30000, rep.get(0).get("reintegro"));
        monto(-10000, rep.get(0).get("neto"));
        assertTrue(bDescuentos.reportePeriodoExcelBase64(PAR_EN_BODEGA, "2026-12").length() > 100);
        monto(30000, bDescuentos.reportePeriodo(PAR_EN_BODEGA, "2026-11").get(0).get("descontado"));
    }

    // ---- 14b: anulación cruzada con un reclamo → anulada en las dos ----
    @Test
    void anulacionCruzadaConReclamoQuedaAnulada() {
        long[] a = conveniado("778899411", "IT RED KAREN");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 12, 10, 0), 70000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        enBodega(() -> bVentas.reclamar(u, "NO_RECONOCIDA", "no la reconoce", null));
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc, SUC);
        emitir();
        bodegaEnvia();
        farmaciaEnvia();
        assertEquals("ANULADA", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
        assertEquals("ANULADA", ventaRed(fJdbc, "VENDEDORA").get("estado"));
    }

    // ---- 19: sincronización inicial: ventas del mes cargadas antes de prender la red viajan todas en la primera emisión ----
    @Test
    void sincronizacionInicialEmiteTodoDesdeInicioRed() {
        long[] a = conveniado("778899420", "IT RED SINC");
        venta(a[1], LocalDateTime.of(2026, 10, 30, 9, 0), 11000); // antes de inicio_red: no viaja
        for (int d = 1; d <= 6; d++) venta(a[1], LocalDateTime.of(2026, 11, d, 9, 0), 10000L * d);
        assertEquals(6, emitir());
        assertEquals(0, emitir());
        farmaciaEnvia();
        assertEquals(6, bJdbc.queryForObject("select count(*) from convenio.venta_red where rol = 'EMPLEADORA' and empresa_par_id = ? and estado = 'VIGENTE'",
                Integer.class, PAR_EN_BODEGA));
        monto(210000, bJdbc.queryForObject("select sum(monto) from convenio.venta_red where rol = 'EMPLEADORA' and empresa_par_id = ?", BigDecimal.class, PAR_EN_BODEGA));
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.venta_red where rol = 'EMPLEADORA' and empresa_par_id = ? and periodo <> '2026-11'",
                Integer.class, PAR_EN_BODEGA));
    }

    // ---- 10: reclamo que se cruza con el cierre → el cierre se reemite (v2) sin esa venta y la deuda sale una sola vez ----
    @Test
    void reclamoCruzadoConElCierreReemiteV2YUnaSolaDeuda() {
        long[] a = conveniado("778899421", "IT RED CRUCE");
        venta(a[1], LocalDateTime.of(2026, 11, 5, 10, 0), 80000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        venta(a[1], LocalDateTime.of(2026, 11, 6, 10, 0), 50000);
        emitir();
        farmaciaEnvia();
        monto(130000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11"))); // v1 en la bandeja, sin enviar
        enBodega(() -> bVentas.reclamar(u, "NO_RECONOCIDA", "cruzado con el cierre", null)); // reclamo en la bandeja de Bodega
        farmaciaEnvia(); // CIERRE_PERIODO v1 llega con la venta ya en reclamo acá
        bodegaEnvia();   // RECLAMO_ABIERTO + respuesta al v1
        farmaciaEnvia();
        bodegaEnvia();
        // Lo pendiente de reemitir se reemite como hace el scheduler.
        for (Map<String, Object> r : enFarmacia(() -> fCierres.pendientesDeReemitir()))
            enFarmacia(() -> fCierres.cerrar(((Number) r.get("empresa_par_id")).longValue(), String.valueOf(r.get("periodo"))));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        assertEquals("EN_RECLAMO", fJdbc.queryForObject("select estado from convenio.venta_red where uuid = cast(? as uuid) and rol = 'VENDEDORA'", String.class, u));
        List<BigDecimal> deudasF = fJdbc.queryForList("select monto from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO' and estado <> 'ANULADA'",
                BigDecimal.class, PAR_EN_FARMACIA);
        List<BigDecimal> deudasB = bJdbc.queryForList("select monto from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO' and estado <> 'ANULADA'",
                BigDecimal.class, PAR_EN_BODEGA);
        System.out.println("IT_CRUCE deudasF=" + deudasF + " deudasB=" + deudasB + " cierres=" + fJdbc.queryForList(
                "select version, total, estado, reemitir from convenio.cierre_periodo where empresa_par_id = ?", PAR_EN_FARMACIA));
        assertEquals(1, deudasF.size(), "una sola deuda en la vendedora");
        assertEquals(1, deudasB.size(), "una sola deuda en la empleadora");
        assertEquals(0, deudasF.get(0).compareTo(deudasB.get(0)));
        monto(50000, deudasF.get(0)); // la venta en reclamo no entra
    }

    // ---- 13: cambio después del cierre confirmado con deuda → la deuda no se toca; ajuste al cierre siguiente ----
    @Test
    void anulacionDespuesDeLaDeudaVaAjusteAlCierreSiguiente() {
        long[] a = conveniado("778899422", "IT RED POST");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 5, 10, 0), 70000);
        venta(a[1], LocalDateTime.of(2026, 11, 6, 10, 0), 30000);
        emitir();
        farmaciaEnvia();
        monto(100000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11")));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        monto(100000, bJdbc.queryForObject("select monto from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", BigDecimal.class, PAR_EN_BODEGA));
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc, SUC);
        emitir();
        for (int i = 0; i < 2; i++) { farmaciaEnvia(); bodegaEnvia(); }
        assertTrue(enFarmacia(() -> fCierres.pendientesDeReemitir()).isEmpty(), "un cierre confirmado no se reemite");
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", Integer.class, PAR_EN_FARMACIA));
        monto(100000, fJdbc.queryForObject("select monto from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", BigDecimal.class, PAR_EN_FARMACIA));
        // Diciembre: una venta de 40.000 y el ajuste de -70.000 → cierre de -30.000 (queda a favor de la empleadora, sin deuda nueva).
        venta(a[1], LocalDateTime.of(2026, 12, 3, 10, 0), 40000);
        emitir();
        farmaciaEnvia();
        monto(-30000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-12")));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        assertEquals("CONFIRMADO", bJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'EMPLEADORA' and empresa_par_id = ? and periodo = '2026-12'",
                String.class, PAR_EN_BODEGA));
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", Integer.class, PAR_EN_BODEGA));
        // Enero: el saldo de -30.000 se descuenta del cierre siguiente → 50.000 - 30.000 = deuda de 20.000 en las dos.
        venta(a[1], LocalDateTime.of(2027, 1, 4, 10, 0), 50000);
        emitir();
        farmaciaEnvia();
        monto(20000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2027-01")));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        assertEquals("CONFIRMADO", bJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'EMPLEADORA' and empresa_par_id = ? and periodo = '2027-01'",
                String.class, PAR_EN_BODEGA));
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            Long par = j == bJdbc ? PAR_EN_BODEGA : PAR_EN_FARMACIA;
            assertEquals("2027-01", j.queryForObject("select arrastrado_en from convenio.cierre_periodo where empresa_par_id = ? and periodo = '2026-12'", String.class, par));
            monto(-30000, j.queryForObject("select saldo_anterior from convenio.cierre_periodo where empresa_par_id = ? and periodo = '2027-01'", BigDecimal.class, par));
            monto(20000, j.queryForObject("select monto from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO' and concepto like '%2027-01%'", BigDecimal.class, par));
        }
        assertEquals(2, bJdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ? and tipo = 'CONVENIO'", Integer.class, PAR_EN_BODEGA));
        // Febrero sin saldo: el de diciembre ya se usó, no se vuelve a descontar.
        venta(a[1], LocalDateTime.of(2027, 2, 4, 10, 0), 10000);
        emitir();
        farmaciaEnvia();
        monto(10000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2027-02")));
    }

    // ---- 13b: el responsable cancela a mano el saldo negativo antes del cierre siguiente ----
    @Test
    void saldoNegativoCanceladoAManoNoSeArrastra() {
        long[] a = conveniado("778899423", "IT RED SALDO");
        long vc = venta(a[1], LocalDateTime.of(2026, 11, 5, 10, 0), 70000);
        emitir();
        farmaciaEnvia();
        monto(70000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-11")));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        fJdbc.update("update financiero.venta_credito set estado = cast('CANCELADO' as financiero.estado_venta_credito) where id = ? and sucursal_id = ?", vc, SUC);
        emitir();
        for (int i = 0; i < 2; i++) { farmaciaEnvia(); bodegaEnvia(); }
        venta(a[1], LocalDateTime.of(2026, 12, 3, 10, 0), 20000);
        emitir();
        farmaciaEnvia();
        monto(-50000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2026-12")));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        assertThrows(IllegalArgumentException.class, () -> fCierres.cancelarSaldo(PAR_EN_FARMACIA, "2026-11", null), "solo cierres negativos");
        String deuda = fCierres.cancelarSaldo(PAR_EN_FARMACIA, "2026-12", null);
        assertEquals(deuda, fCierres.cancelarSaldo(PAR_EN_FARMACIA, "2026-12", null), "idempotente");
        for (int i = 0; i < 2; i++) { farmaciaEnvia(); bodegaEnvia(); }
        // La deuda a favor de Bodega (empleadora) llegó como propuesta normal, para confirmar.
        Map<String, Object> d = bJdbc.queryForMap("select rol_propio, monto, estado from convenio.deuda_empresa where uuid = cast(? as uuid)", deuda);
        assertEquals("ACREEDORA", d.get("rol_propio"));
        monto(50000, d.get("monto"));
        // Enero: ya no se descuenta el saldo cancelado.
        venta(a[1], LocalDateTime.of(2027, 1, 4, 10, 0), 40000);
        emitir();
        farmaciaEnvia();
        monto(40000, enFarmacia(() -> fCierres.cerrar(PAR_EN_FARMACIA, "2027-01")));
        for (int i = 0; i < 3; i++) { farmaciaEnvia(); bodegaEnvia(); }
        assertEquals("CONFIRMADO", bJdbc.queryForObject("select estado from convenio.cierre_periodo where rol = 'EMPLEADORA' and empresa_par_id = ? and periodo = '2027-01'",
                String.class, PAR_EN_BODEGA));
    }

    // ---- 6: «no descontar» sobre una venta ya descontada se rechaza ----
    @Test
    void noDescontarSobreVentaDescontadaSeRechaza() {
        long[] a = conveniado("778899423", "IT RED NODESC");
        venta(a[1], LocalDateTime.of(2026, 11, 8, 10, 0), 60000);
        emitir();
        farmaciaEnvia();
        String u = String.valueOf(ventaRed(bJdbc, "EMPLEADORA").get("u"));
        Map<String, Object> r = new HashMap<>();
        r.put("par_id", PAR_EN_BODEGA);
        r.put("monto", new BigDecimal("60000"));
        r.put("item_id", null);
        enBodega(() -> { bDescuentos.sincronizar("MENSUAL", -21L, a[0], "2026-11", Collections.singletonList(r)); return null; });
        IllegalArgumentException ex = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> enBodega(() -> bVentas.noDescontar(u, "la empresa lo asume", null)));
        assertEquals("Ya descontada: reclamala", ex.getMessage());
        assertEquals("VIGENTE", ventaRed(bJdbc, "EMPLEADORA").get("estado"));
    }
}
