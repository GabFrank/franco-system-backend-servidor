package com.franco.dev.convenio;

import com.franco.dev.domain.personas.Cliente;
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
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F2a punta a punta entre DOS instancias del central (#746): «Bodega» es el contexto del test (base alpha_it) y
 * «Farmacia» un segundo contexto en el mismo proceso (base alpha_farmacia_it, copia de alpha_it), cada una con la
 * otra como empresa par y clave cruzada. HTTP real entre las dos (la URL https de la par se redirige al puerto local).
 *
 * NO corre en CI: -Dit.financiero=true y -Dit.convenio.db2=jdbc:postgresql://.../alpha_farmacia_it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "convenio.red.enabled=true", "convenio.propio.nombre=Bodega IT", "convenio.propio.ruc=80011111-1",
        "convenio.bandeja.demora-inicial-ms=3600000"})
@ActiveProfiles({"dev", "user-dev"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.convenio.db2", matches = "jdbc:.*")
class ConvenioDeudaIT {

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
    static final String RUC_BODEGA = "80011111-1";
    static final String RUC_FARMACIA = "80022222-2";

    @LocalServerPort private int puertoBodega;
    @Autowired private JdbcTemplate bJdbc;
    @Autowired private DeudaEmpresaService bDeudas;
    @Autowired private BandejaSalidaService bBandeja;
    @Autowired private EmpresaParService bEmpresas;
    @Autowired private ConvenioConfig bConfig;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PlatformTransactionManager bTx;
    @Autowired private ConvenioTokenService bTokens;

    private ConfigurableApplicationContext farmacia;
    private int puertoFarmacia;
    private JdbcTemplate fJdbc;
    private DeudaEmpresaService fDeudas;

    @BeforeAll
    void levantarFarmacia() {
        String url = System.getProperty("it.convenio.db2");
        // Como argumentos de línea de comando: ganan sobre las variables de entorno del datasource de Bodega.
        farmacia = new SpringApplicationBuilder(FrancoSystemsApplication.class)
                .profiles("dev", "user-dev")
                // Como @SpringBootTest: que el escaneo no levante clases de los tests (controladores de prueba).
                .initializers(ctx -> ctx.getBeanFactory().registerSingleton("sinClasesDeTest", new SinClasesDeTest()))
                .run("--server.port=0", "--spring.jpa.properties.hibernate.search.backend.directory.root=/estacion/tmp/lucene-farmacia-it", "--spring.datasource.url=" + url, "--spring.flyway.url=" + url,
                        "--convenio.red.enabled=true", "--convenio.propio.nombre=Farmacia IT", "--convenio.propio.ruc=" + RUC_FARMACIA,
                        "--convenio.bandeja.demora-inicial-ms=3600000", "--spring.jmx.enabled=false",
                        "--spring.application.admin.enabled=false");
        puertoFarmacia = ((WebServerApplicationContext) farmacia).getWebServer().getPort();
        fJdbc = farmacia.getBean(JdbcTemplate.class);
        fDeudas = farmacia.getBean(DeudaEmpresaService.class);
    }

    static class SinClasesDeTest extends org.springframework.boot.context.TypeExcludeFilter {
        @Override
        public boolean match(org.springframework.core.type.classreading.MetadataReader r,
                             org.springframework.core.type.classreading.MetadataReaderFactory f) {
            String n = r.getClassMetadata().getClassName();
            return n.matches(".*(Test|IT)(\\$.*)?$");
        }

        @Override
        public boolean equals(Object o) {
            return o != null && o.getClass() == getClass();
        }

        @Override
        public int hashCode() {
            return getClass().hashCode();
        }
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
        bJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, cliente_id, proveedor_id, activo)"
                + " values (?, 'Farmacia IT', ?, 'https://farmacia.invalid', 'AMBAS', ?, ?, true)", PAR_EN_BODEGA, RUC_FARMACIA, cliB, proB);
        fJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, cliente_id, proveedor_id, activo)"
                + " values (?, 'Bodega IT', ?, 'https://bodega.invalid', 'AMBAS', ?, ?, true)", PAR_EN_FARMACIA, RUC_BODEGA, cliF, proF);
        // Cada una emite la clave con la que la otra la llama; la saliente va por propiedad (ids distintos en cada base).
        String claveParaFarmacia = farmacia.getBean(ConvenioTokenService.class).emitir(PAR_EN_FARMACIA, "it");
        String claveParaBodega = bTokens.emitir(PAR_EN_BODEGA, "it");
        System.setProperty("CONVENIO_PAR_" + PAR_EN_BODEGA + "_TOKEN", claveParaFarmacia);   // Bodega → Farmacia
        System.setProperty("CONVENIO_PAR_" + PAR_EN_FARMACIA + "_TOKEN", claveParaBodega);  // Farmacia → Bodega
    }

    @AfterEach
    void limpiar() {
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            j.update("delete from convenio.deuda_evento where deuda_id in (select id from convenio.deuda_empresa where empresa_par_id in (?,?))",
                    PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("update convenio.deuda_empresa set movimiento_cliente_id = null where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.deuda_empresa where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.recibido where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.bandeja_salida where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.auditoria_llamada where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.token_tecnico where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.empresa_par where id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
        }
    }


    /** Scheduler de una instancia, apuntando al puerto de la otra. */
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

    private Map<String, Object> deuda(JdbcTemplate j, String uuid) {
        return j.queryForMap("select * from convenio.deuda_empresa where uuid = cast(? as uuid)", uuid);
    }

    private String proponerEnFarmacia(String rol, String tipo, String iso, String monto) {
        return new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class)).execute(s ->
                fDeudas.proponer(PAR_EN_FARMACIA, rol, tipo, iso, new BigDecimal(monto), LocalDate.of(2026, 12, 8),
                        LocalDate.of(2027, 1, 31), null, null, "Saldo cliente Don Franco Restaurant", true, null));
    }

    private BigDecimal saldoCliente(JdbcTemplate j, long parId) {
        return j.queryForObject("select coalesce(saldo_actual, 0) from personas.cliente where id = "
                + "(select cliente_id from convenio.empresa_par where id = ?)", BigDecimal.class, parId);
    }

    // 1) Saldo inicial en guaraníes: Farmacia acreedora propone, Bodega confirma.
    @Test
    void saldoInicialEnGuaraniesQuedaEnLasDos() {
        BigDecimal saldoAntes = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        Integer cajasAntes = bJdbc.queryForObject("select count(*) from financiero.movimiento_caja_virtual", Integer.class);
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "2086121");
        assertEquals(1, farmaciaEnvia());
        Map<String, Object> enBodega = deuda(bJdbc, uuid);
        assertEquals("PROPUESTO", enBodega.get("estado"));
        assertEquals("DEUDORA", enBodega.get("rol_propio"));
        assertEquals(deuda(fJdbc, uuid).get("hash_sha256"), enBodega.get("hash_sha256"));

        bDeudas.confirmar(uuid, null);
        Map<String, Object> b = deuda(bJdbc, uuid);
        assertEquals("APLICADO", b.get("estado"));
        Map<String, Object> sp = bJdbc.queryForMap("select tipo, estado, monto_total from operaciones.solicitud_pago where id = ?",
                b.get("solicitud_pago_id"));
        assertEquals("CONVENIO", sp.get("tipo"));
        assertEquals("PENDIENTE", sp.get("estado"));
        assertEquals(0, new BigDecimal("2086121").compareTo((BigDecimal) sp.get("monto_total")));

        assertEquals(1, bodegaEnvia());
        Map<String, Object> f = deuda(fJdbc, uuid);
        assertEquals("APLICADO", f.get("estado"));
        Map<String, Object> mov = fJdbc.queryForMap("select tipo, monto, saldo_anterior, saldo_posterior from financiero.movimiento_cliente where id = ?",
                f.get("movimiento_cliente_id"));
        assertEquals("CARGO", mov.get("tipo"));
        assertEquals(0, new BigDecimal("2086121").compareTo((BigDecimal) mov.get("monto")));
        assertEquals(0, saldoAntes.compareTo((BigDecimal) mov.get("saldo_anterior")));
        assertEquals(0, saldoAntes.add(new BigDecimal("2086121")).compareTo((BigDecimal) mov.get("saldo_posterior")));
        assertEquals(cajasAntes, bJdbc.queryForObject("select count(*) from financiero.movimiento_caja_virtual", Integer.class));
        // Saldo entre empresas desde los documentos, con signo opuesto en cada una.
        assertEquals(0, new BigDecimal("2086121").compareTo((BigDecimal) fDeudas.saldo(PAR_EN_FARMACIA).get(0).get("saldo")));
        assertEquals(0, new BigDecimal("-2086121").compareTo((BigDecimal) bDeudas.saldo(PAR_EN_BODEGA).get(0).get("saldo")));
        // La solicitud de convenio no se toca por las pantallas de pago.
        com.franco.dev.service.operaciones.SolicitudPagoService sps = (com.franco.dev.service.operaciones.SolicitudPagoService)
                org.springframework.test.util.AopTestUtils.getTargetObject(bDeudasSolicitudes());
        Long spId = ((Number) b.get("solicitud_pago_id")).longValue();
        assertThrows(IllegalStateException.class, () -> sps.eliminarSolicitud(spId));
        assertThrows(IllegalStateException.class, () -> sps.actualizarEstado(spId,
                com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado.SOLICITADO));
    }

    // F2 pendiente (auditoría): el CARGO de convenio en la cuenta del cliente-empresa no le baja el crédito
    // disponible. El desktop y la PWA deciden la venta a crédito con Cliente.saldo y limiteCreditoEfectivo.
    @Test
    void elCargoDeConvenioNoFrenaVentasPorLimiteDeCredito() {
        Long cli = fJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_FARMACIA);
        Float creditoPrevio = fJdbc.queryForObject("select credito from personas.cliente where id = ?", Float.class, cli);
        fJdbc.update("update personas.cliente set credito = 1000000 where id = ?", cli);
        try {
            com.franco.dev.graphql.personas.resolver.ClienteResolver resolver =
                    farmacia.getBean(com.franco.dev.graphql.personas.resolver.ClienteResolver.class);
            com.franco.dev.repository.personas.ClienteRepository clientes =
                    farmacia.getBean(com.franco.dev.repository.personas.ClienteRepository.class);
            Double saldoAntes = resolver.saldo(clientes.findById(cli).get());
            Double limiteAntes = resolver.limiteCreditoEfectivo(clientes.findById(cli).get());
            assertEquals(1000000d, limiteAntes, 0.001);

            // Más que el límite entero: si el cargo contara, dejaría el crédito en negativo.
            String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "5000000");
            assertEquals(1, farmaciaEnvia());
            bDeudas.confirmar(uuid, null);
            assertEquals(1, bodegaEnvia());
            Map<String, Object> f = deuda(fJdbc, uuid);
            assertEquals("APLICADO", f.get("estado"));
            assertNotNull(f.get("movimiento_cliente_id"));

            Cliente despues = clientes.findById(cli).get();
            assertEquals(saldoAntes, resolver.saldo(despues), 0.001);
            assertEquals(limiteAntes, resolver.limiteCreditoEfectivo(despues), 0.001);
        } finally {
            fJdbc.update("update personas.cliente set credito = ? where id = ?", creditoPrevio, cli);
        }
    }

    @Autowired private com.franco.dev.service.operaciones.SolicitudPagoService solicitudPagoService;

    private Object bDeudasSolicitudes() {
        return solicitudPagoService;
    }

    // 2) Préstamo en USD: Bodega acreedora (CARGO en PYG con cotización), Farmacia deudora (solicitud en USD).
    @Test
    void prestamoEnDolaresConCotizacion() {
        Long usd = bJdbc.queryForObject("select id from financiero.moneda where coalesce(codigo_iso,'') = 'USD' or denominacion = 'DOLAR' order by id limit 1", Long.class);
        bJdbc.update("insert into financiero.cambio (moneda_id, valor_en_gs, activo, creado_en) values (?, 7350.5, true, now())", usd);
        String uuid = new TransactionTemplate(bTx).execute(s -> bDeudas.proponer(PAR_EN_BODEGA, "ACREEDORA", "PRESTAMO", "USD",
                new BigDecimal("1500.00"), LocalDate.of(2026, 12, 8), LocalDate.of(2027, 3, 31), 3, null, "Préstamo de prueba", true, null));
        assertEquals(1, bodegaEnvia());
        fDeudas.confirmar(uuid, null);
        Map<String, Object> f = deuda(fJdbc, uuid);
        assertEquals("APLICADO", f.get("estado"), String.valueOf(f.get("error_aplicacion")));
        Map<String, Object> sp = fJdbc.queryForMap("select s.tipo, s.monto_total, s.observaciones, m.denominacion from operaciones.solicitud_pago s"
                + " join financiero.moneda m on m.id = s.moneda_id where s.id = ?", f.get("solicitud_pago_id"));
        assertEquals("PRESTAMO", sp.get("tipo"));
        assertEquals(0, new BigDecimal("1500.00").compareTo((BigDecimal) sp.get("monto_total")));
        assertEquals("DOLAR", sp.get("denominacion"));
        assertTrue(String.valueOf(sp.get("observaciones")).contains("no se calculan"));
        assertEquals(1, farmaciaEnvia());
        Map<String, Object> b = deuda(bJdbc, uuid);
        assertEquals("APLICADO", b.get("estado"), String.valueOf(b.get("error_aplicacion")));
        BigDecimal cargo = bJdbc.queryForObject("select monto from financiero.movimiento_cliente where id = ?", BigDecimal.class,
                b.get("movimiento_cliente_id"));
        assertEquals(0, new BigDecimal("11025750").compareTo(cargo)); // 1500 × 7350,5 = 11.025.750
        assertEquals(0, new BigDecimal("7350.5").compareTo((BigDecimal) b.get("cotizacion_aplicada")));
    }

    // 3) Par caída: la confirmación se reintenta y se aplica una sola vez. 4) Reenvío: sin duplicados.
    @Test
    void conLaParCaidaSeAplicaUnaSolaVez() throws Exception {
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "100000");
        assertEquals(1, farmaciaEnvia());
        bDeudas.confirmar(uuid, null);
        int muerto;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            muerto = s.getLocalPort();
        }
        assertEquals(0, scheduler(null, muerto).procesar(50));
        assertEquals("PROPUESTO", deuda(fJdbc, uuid).get("estado"));
        bJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ?", PAR_EN_BODEGA);
        assertEquals(1, bodegaEnvia());
        assertEquals("APLICADO", deuda(fJdbc, uuid).get("estado"));
        // Se reenvía la misma confirmación (como si se hubiera caído antes de marcarla enviada).
        bJdbc.update("update convenio.bandeja_salida set estado = 'PENDIENTE', proximo_intento = now() where empresa_par_id = ?", PAR_EN_BODEGA);
        assertEquals(1, bodegaEnvia());
        assertEquals(1, fJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where descripcion like ?",
                Integer.class, "%" + uuid + "%"));
        assertEquals(1, bJdbc.queryForObject("select count(*) from operaciones.solicitud_pago where observaciones like ?",
                Integer.class, "%" + uuid + "%"));
    }

    // 4b) Mismo uuid con otros datos: rechazo permanente (la bandeja de Farmacia pasa a ERROR sin reintentos).
    @Test
    void mismoUuidConOtrosDatosSeRechaza() {
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "50000");
        assertEquals(1, farmaciaEnvia());
        fJdbc.update("update convenio.deuda_empresa set monto = 60000 where uuid = cast(? as uuid)", uuid);
        Map<String, Object> d = deuda(fJdbc, uuid);
        String hashFalso = DeudaHash.calcular(uuid, "SALDO_INICIAL", RUC_FARMACIA, RUC_BODEGA, "PYG", new BigDecimal("60000"),
                LocalDate.of(2026, 12, 8), LocalDate.of(2027, 1, 31), null, null, "Saldo cliente Don Franco Restaurant");
        fJdbc.update("update convenio.deuda_empresa set hash_sha256 = ? where uuid = cast(? as uuid)", hashFalso, uuid);
        new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class)).execute(s ->
                farmacia.getBean(BandejaSalidaService.class).encolar(PAR_EN_FARMACIA, DeudaEmpresaService.DEUDA_PROPUESTA,
                        DeudaEmpresaService.payload(fJdbc.queryForMap("select * from convenio.deuda_empresa where uuid = cast(? as uuid)", uuid))));
        assertEquals(0, farmaciaEnvia());
        assertEquals("ERROR", fJdbc.queryForObject("select estado from convenio.bandeja_salida where empresa_par_id = ? order by id desc limit 1",
                String.class, PAR_EN_FARMACIA));
        assertEquals(0, new BigDecimal("50000").compareTo((BigDecimal) deuda(bJdbc, uuid).get("monto")));
        assertNotNull(d);
    }

    // 5) Confirmación doble en paralelo: una sola aplicación.
    @Test
    void confirmacionDobleEnParalelo() throws Exception {
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "70000");
        assertEquals(1, farmaciaEnvia());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch largada = new CountDownLatch(1);
        Callable<Boolean> confirmar = () -> {
            largada.await();
            try {
                bDeudas.confirmar(uuid, null);
                return true;
            } catch (IllegalArgumentException e) {
                return false;
            }
        };
        Future<Boolean> a = pool.submit(confirmar);
        Future<Boolean> b = pool.submit(confirmar);
        largada.countDown();
        int ok = (a.get(30, TimeUnit.SECONDS) ? 1 : 0) + (b.get(30, TimeUnit.SECONDS) ? 1 : 0);
        pool.shutdown();
        assertEquals(1, ok);
        assertEquals(1, bJdbc.queryForObject("select count(*) from operaciones.solicitud_pago where observaciones like ?",
                Integer.class, "%" + uuid + "%"));
    }

    // 6) Mensajes cruzados: la proponente pide anular mientras la árbitra confirma → las dos APLICADO.
    @Test
    void anulacionCruzadaConConfirmacionTerminaIgualEnLasDos() {
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "80000");
        assertEquals(1, farmaciaEnvia());
        bDeudas.confirmar(uuid, null);                       // Bodega confirma (todavía no le llegó a Farmacia)
        fDeudas.pedirAnulacion(uuid, "me equivoqué", null);  // Farmacia pide anular
        farmaciaEnvia();                                     // le llega a Bodega: ya confirmada → reenvía CONFIRMADA
        bodegaEnvia();
        bodegaEnvia();
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"));
        assertEquals("APLICADO", deuda(fJdbc, uuid).get("estado"));
    }

    // 6b) Anulación antes de confirmar → ANULADO en las dos, sin movimientos. Rechazo → RECHAZADO en las dos.
    @Test
    void anulacionYRechazoAntesDeConfirmar() {
        String a = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "90000");
        String r = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "91000");
        assertEquals(2, farmaciaEnvia());
        fDeudas.pedirAnulacion(a, "error de carga", null);
        assertEquals("ANULACION_PENDIENTE", deuda(fJdbc, a).get("estado"));
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADO", deuda(bJdbc, a).get("estado"));
        bDeudas.rechazar(r, "no corresponde", null);
        assertEquals(2, bodegaEnvia());
        assertEquals("ANULADO", deuda(fJdbc, a).get("estado"));
        assertEquals("RECHAZADO", deuda(fJdbc, r).get("estado"));
        assertNull(deuda(fJdbc, a).get("movimiento_cliente_id"));
        assertNull(deuda(bJdbc, r).get("solicitud_pago_id"));
    }

    // 6c) Una confirmación que llega antes que la propuesta se reintenta (no se pierde).
    @Test
    void mensajeAdelantadoSeReintenta() {
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "92000");
        // Farmacia pide anular antes de que salga la propuesta; la bandeja manda primero el pedido (simulado).
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() + interval '1 hour' where tipo = 'DEUDA_PROPUESTA' and empresa_par_id = ?", PAR_EN_FARMACIA);
        fDeudas.pedirAnulacion(uuid, "x", null);
        assertEquals(0, farmaciaEnvia());
        assertEquals("PENDIENTE", fJdbc.queryForObject("select estado from convenio.bandeja_salida where tipo = 'DEUDA_ANULACION_PEDIDA' and empresa_par_id = ?",
                String.class, PAR_EN_FARMACIA));
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ? and tipo = 'DEUDA_PROPUESTA'", PAR_EN_FARMACIA);
        assertEquals(1, farmaciaEnvia());
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ?", PAR_EN_FARMACIA);
        assertEquals(1, farmaciaEnvia());
        bodegaEnvia();
        assertEquals("ANULADO", deuda(bJdbc, uuid).get("estado"));
        assertEquals("ANULADO", deuda(fJdbc, uuid).get("estado"));
    }

    // 8) Sin proveedor: queda CONFIRMADO con error; se carga y se aplica.
    @Test
    void sinProveedorQuedaConfirmadoYSeAplicaDespues() {
        Long prov = bJdbc.queryForObject("select proveedor_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_BODEGA);
        bJdbc.update("update convenio.empresa_par set proveedor_id = null where id = ?", PAR_EN_BODEGA);
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "93000");
        assertEquals(1, farmaciaEnvia());
        bDeudas.confirmar(uuid, null);
        Map<String, Object> d = deuda(bJdbc, uuid);
        assertEquals("CONFIRMADO", d.get("estado"));
        assertTrue(String.valueOf(d.get("error_aplicacion")).contains("proveedor"));
        bJdbc.update("update convenio.empresa_par set proveedor_id = ? where id = ?", prov, PAR_EN_BODEGA);
        bDeudas.aplicar(uuid, null);
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"));
    }

    // 7) Falla en medio de aplicar: no queda nada; el reintento aplica una vez.
    @Test
    void fallaEnMedioDeAplicarNoDejaNada() {
        String uuid = proponerEnFarmacia("DEUDORA", "SALDO_INICIAL", "PYG", "94000"); // Bodega acreedora: CARGO
        assertEquals(1, farmaciaEnvia());
        Long cli = bJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_BODEGA);
        // Un cliente inexistente hace fallar registrar() después de pasar a CONFIRMADO dentro de la transacción.
        bJdbc.update("update convenio.empresa_par set cliente_id = -999 where id = ?", PAR_EN_BODEGA);
        assertThrows(RuntimeException.class, () -> bDeudas.confirmar(uuid, null));
        Map<String, Object> d = deuda(bJdbc, uuid);
        assertEquals("PROPUESTO", d.get("estado"));
        assertNull(d.get("movimiento_cliente_id"));
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = 'DEUDA_CONFIRMADA'",
                Integer.class, PAR_EN_BODEGA));
        bJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", cli, PAR_EN_BODEGA);
        bDeudas.confirmar(uuid, null);
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"));
        assertEquals(1, bJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where descripcion like ?",
                Integer.class, "%" + uuid + "%"));
    }

    // 9) Propuesta duplicada sin forzar → aviso.
    @Test
    void propuestaDuplicadaPideForzar() {
        proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", "95000");
        assertThrows(IllegalArgumentException.class, () -> new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class))
                .execute(s -> fDeudas.proponer(PAR_EN_FARMACIA, "ACREEDORA", "SALDO_INICIAL", "PYG", new BigDecimal("95000"),
                        null, null, null, null, "otra", false, null)));
    }

    // Emisor: una deuda con RUC ajeno se rechaza de forma permanente.
    @Test
    void deudaConRucAjenoSeRechaza() {
        Map<String, Object> p = new LinkedHashMap<>();
        String uuid = UUID.randomUUID().toString();
        String hash = DeudaHash.calcular(uuid, "PRESTAMO", "80099999-9", RUC_BODEGA, "PYG", new BigDecimal("1000"),
                LocalDate.of(2026, 12, 8), null, null, null, "x");
        p.put("uuid", uuid); p.put("tipo", "PRESTAMO"); p.put("rucAcreedora", "80099999-9"); p.put("rucDeudora", RUC_BODEGA);
        p.put("monedaIso", "PYG"); p.put("monto", "1000"); p.put("fechaDocumento", "2026-12-08"); p.put("concepto", "x"); p.put("hash", hash);
        new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class)).execute(s ->
                farmacia.getBean(BandejaSalidaService.class).encolar(PAR_EN_FARMACIA, DeudaEmpresaService.DEUDA_PROPUESTA, p));
        assertEquals(0, farmaciaEnvia());
        assertEquals("ERROR", fJdbc.queryForObject("select estado from convenio.bandeja_salida where empresa_par_id = ? order by id desc limit 1",
                String.class, PAR_EN_FARMACIA));
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.deuda_empresa where uuid = cast(? as uuid)", Integer.class, uuid));
    }

    // F2b) Salida de un DESCUADRE: la proponente pide la reversión y la árbitra deshace lo que aplicó.
    /** Bodega confirma y aplica, pero a Farmacia le llega «otra cosa»: se simula dejándola en DESCUADRE. */
    private String descuadreConBodegaAplicada(String rolFarmacia) {
        String uuid = proponerEnFarmacia(rolFarmacia, "SALDO_INICIAL", "PYG", "150000");
        assertEquals(1, farmaciaEnvia());
        bDeudas.confirmar(uuid, null);
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"));
        bJdbc.update("delete from convenio.bandeja_salida where empresa_par_id = ?", PAR_EN_BODEGA);
        fJdbc.update("update convenio.deuda_empresa set estado = 'DESCUADRE' where uuid = cast(? as uuid)", uuid);
        return uuid;
    }

    @Test
    void descuadreConSolicitudSinPagosSeRevierteEnLasDos() {
        String uuid = descuadreConBodegaAplicada("ACREEDORA");
        Long spId = ((Number) deuda(bJdbc, uuid).get("solicitud_pago_id")).longValue();
        assertThrows(IllegalArgumentException.class, () -> fDeudas.resolverDescuadre(uuid, " ", null));
        fDeudas.resolverDescuadre(uuid, "montos distintos", null);
        assertEquals("DESCUADRE", deuda(fJdbc, uuid).get("estado"), "la proponente no cambia hasta que la otra revierta");
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADO", deuda(bJdbc, uuid).get("estado"));
        assertEquals("CANCELADO", bJdbc.queryForObject("select cast(estado as text) from operaciones.solicitud_pago where id = ?",
                String.class, spId));
        assertEquals(1, bodegaEnvia());
        assertEquals("ANULADO", deuda(fJdbc, uuid).get("estado"));
        // Repetir el pedido no hace nada nuevo: la árbitra solo vuelve a confirmar la anulación.
        assertThrows(IllegalArgumentException.class, () -> fDeudas.resolverDescuadre(uuid, "otra vez", null));
    }

    @Test
    void descuadreConCargoSeRevierteConAjusteNegativo() {
        BigDecimal saldoAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        String uuid = descuadreConBodegaAplicada("DEUDORA");
        assertEquals(0, saldoAntes.add(new BigDecimal("150000")).compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        fDeudas.resolverDescuadre(uuid, "montos distintos", null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADO", deuda(bJdbc, uuid).get("estado"));
        assertEquals(0, saldoAntes.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "el ajuste deja el saldo como antes");
        assertEquals("AJUSTE_NEGATIVO", bJdbc.queryForObject("select tipo from financiero.movimiento_cliente where cliente_id ="
                + " (select cliente_id from convenio.empresa_par where id = ?) order by id desc limit 1", String.class, PAR_EN_BODEGA));
        assertEquals(1, bodegaEnvia());
        assertEquals("ANULADO", deuda(fJdbc, uuid).get("estado"));
    }

    @Test
    void descuadreConPagosNoSeRevierte() {
        String uuid = descuadreConBodegaAplicada("ACREEDORA");
        bJdbc.update("update operaciones.solicitud_pago set monto_pagado = 1 where id = ?", deuda(bJdbc, uuid).get("solicitud_pago_id"));
        fDeudas.resolverDescuadre(uuid, "montos distintos", null);
        farmaciaEnvia();
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"));
        assertEquals("ERROR", fJdbc.queryForObject("select estado from convenio.bandeja_salida where empresa_par_id = ? order by id desc limit 1",
                String.class, PAR_EN_FARMACIA));
        assertEquals("DESCUADRE", deuda(fJdbc, uuid).get("estado"));
    }
}
