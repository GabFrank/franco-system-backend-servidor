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
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F2b (movimientos de plata) punta a punta entre DOS instancias del central (#746): «Bodega» es el contexto del test (base alpha_it) y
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
class ConvenioMovimientoIT {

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

    private final Map<String, BigDecimal> saldoOriginal = new HashMap<>();

    @AfterEach
    void limpiar() {
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            j.update("delete from convenio.deuda_movimiento where deuda_id in (select id from convenio.deuda_empresa where empresa_par_id in (?,?))",
                    PAR_EN_BODEGA, PAR_EN_FARMACIA);
            // Cada caso arranca con el saldo original del banco (otras ITs prueban «sin saldo» sobre la misma cuenta).
            BigDecimal original = saldoOriginal.computeIfAbsent(j == bJdbc ? "b" : "f",
                    k -> j.queryForObject("select saldo from financiero.cuenta_bancaria where id = 1", BigDecimal.class));
            j.update("update financiero.cuenta_bancaria set saldo = ? where id = 1", original);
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

    // ------------------------------------------------------------------ F2b: movimientos de plata

    @Autowired private DeudaMovimientoService bMov;
    @Autowired private com.franco.dev.service.financiero.PagoProveedorService bPagos;
    @Autowired private com.franco.dev.repository.personas.UsuarioRepository bUsuarios;

    private DeudaMovimientoService fMov() {
        return farmacia.getBean(DeudaMovimientoService.class);
    }

    private com.franco.dev.domain.personas.Usuario fUsuario() {
        return farmacia.getBean(com.franco.dev.repository.personas.UsuarioRepository.class).findById(1L).orElse(null);
    }

    private BigDecimal banco(JdbcTemplate j) {
        return j.queryForObject("select saldo from financiero.cuenta_bancaria where id = 1", BigDecimal.class);
    }

    private static DeudaMovimientoService.Plata porBanco(String monto) {
        DeudaMovimientoService.Plata p = new DeudaMovimientoService.Plata();
        p.fuente = com.franco.dev.domain.financiero.enums.FuentePago.CUENTA_BANCARIA;
        p.cuentaBancariaId = 1L;
        p.monedaIso = "PYG";
        p.monto = new BigDecimal(monto);
        p.cotizacion = BigDecimal.ONE;
        return p;
    }

    private static List<com.franco.dev.service.financiero.PagoProveedorService.LineaPago> lineaBanco(String monto) {
        com.franco.dev.service.financiero.PagoProveedorService.LineaPago l = new com.franco.dev.service.financiero.PagoProveedorService.LineaPago();
        l.setFuente(com.franco.dev.domain.financiero.enums.FuentePago.CUENTA_BANCARIA);
        l.setCuentaBancariaId(1L);
        l.setMonedaId(1L);
        l.setMonto(new BigDecimal(monto));
        l.setCotizacion(BigDecimal.ONE);
        l.setMontoSolicitud(new BigDecimal(monto));
        return Collections.singletonList(l);
    }

    /** Préstamo en guaraníes: Bodega presta (acreedora), Farmacia debe; aplicado en las dos. */
    private String prestamo(String monto) {
        String uuid = new TransactionTemplate(bTx).execute(s -> bDeudas.proponer(PAR_EN_BODEGA, "ACREEDORA", "PRESTAMO", "PYG",
                new BigDecimal(monto), LocalDate.of(2026, 12, 8), LocalDate.of(2027, 3, 31), 3, null, "Préstamo F2b IT", true, null));
        assertEquals(1, bodegaEnvia());
        fDeudas.confirmar(uuid, null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"), String.valueOf(deuda(bJdbc, uuid).get("error_aplicacion")));
        assertEquals("APLICADO", deuda(fJdbc, uuid).get("estado"), String.valueOf(deuda(fJdbc, uuid).get("error_aplicacion")));
        return uuid;
    }

    private String estadoMov(JdbcTemplate j, String uuid) {
        return j.queryForObject("select estado from convenio.deuda_movimiento where uuid = cast(? as uuid)", String.class, uuid);
    }

    // 1) Desembolso por banco: sale del banco de Bodega, entra al de Farmacia al conciliar; de más, rechazado.
    @Test
    void desembolsoPorBancoYConciliacion() {
        String deuda = prestamo("10000000");
        BigDecimal bAntes = banco(bJdbc), fAntes = banco(fJdbc);
        assertThrows(IllegalArgumentException.class,
                () -> bMov.registrarDesembolso(deuda, UUID.randomUUID().toString(), porBanco("10000001"), null));
        String mov = UUID.randomUUID().toString();
        bMov.registrarDesembolso(deuda, mov, porBanco("10000000"), null);
        assertEquals(0, bAntes.subtract(new BigDecimal("10000000")).compareTo(banco(bJdbc)));
        // El mismo uuid no duplica.
        bMov.registrarDesembolso(deuda, mov, porBanco("10000000"), null);
        assertEquals(0, bAntes.subtract(new BigDecimal("10000000")).compareTo(banco(bJdbc)));
        assertEquals(1, bodegaEnvia());
        assertEquals("INFORMADO", estadoMov(fJdbc, mov));
        fMov().conciliar(mov, porBanco("10000000"), null, null);
        assertEquals(0, fAntes.add(new BigDecimal("10000000")).compareTo(banco(fJdbc)));
        assertEquals(1, farmaciaEnvia());
        assertEquals("CONCILIADO", estadoMov(bJdbc, mov));
        assertEquals("CONCILIADO", estadoMov(fJdbc, mov));
        // Ya salió todo: otro desembolso supera el préstamo.
        assertThrows(IllegalArgumentException.class,
                () -> bMov.registrarDesembolso(deuda, UUID.randomUUID().toString(), porBanco("1"), null));
    }

    // 2) Pago parcial y total con el motor de pagos; de más, rechazado; la acreedora concilia y baja la CxC.
    @Test
    void pagoParcialYTotal() {
        String deuda = prestamo("6000000");
        BigDecimal bAntes = banco(bJdbc), fAntes = banco(fJdbc);
        BigDecimal cxcAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        assertThrows(IllegalArgumentException.class,
                () -> fMov().pagar(deuda, UUID.randomUUID().toString(), lineaBanco("6000001"), fUsuario()));
        String p1 = UUID.randomUUID().toString();
        fMov().pagar(deuda, p1, lineaBanco("2500000"), fUsuario());
        assertEquals(0, fAntes.subtract(new BigDecimal("2500000")).compareTo(banco(fJdbc)));
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p1, porBanco("2500000"), null, null);
        assertEquals(0, bAntes.add(new BigDecimal("2500000")).compareTo(banco(bJdbc)));
        assertEquals(0, cxcAntes.subtract(new BigDecimal("2500000")).compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals(1, bodegaEnvia());
        assertEquals("CONCILIADO", estadoMov(fJdbc, p1));

        String p2 = UUID.randomUUID().toString();
        fMov().pagar(deuda, p2, lineaBanco("3500000"), fUsuario());
        Map<String, Object> sp = fJdbc.queryForMap("select estado, monto_pagado from operaciones.solicitud_pago where id = ?",
                deuda(fJdbc, deuda).get("solicitud_pago_id"));
        assertEquals("CONCLUIDO", sp.get("estado"));
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p2, porBanco("3500000"), null, null);
        assertEquals(0, cxcAntes.subtract(new BigDecimal("6000000")).compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertThrows(IllegalArgumentException.class,
                () -> fMov().pagar(deuda, UUID.randomUUID().toString(), lineaBanco("1"), fUsuario()));
        // El pago de convenio no se anula por la pantalla común de pagos.
        Long pagoId = fJdbc.queryForObject("select pago_id from convenio.deuda_movimiento where uuid = cast(? as uuid)", Long.class, p2);
        assertThrows(RuntimeException.class, () -> farmacia.getBean(com.franco.dev.service.financiero.PagoProveedorService.class)
                .anularPagoCpp(pagoId, "prueba", fUsuario()));
    }

    // 3) Diferencia dentro del tope con motivo: entra lo recibido y la diferencia sale como su propio movimiento.
    @Test
    void diferenciaDentroDelTope() {
        String deuda = prestamo("5000000");
        BigDecimal bAntes = banco(bJdbc);
        BigDecimal cxcAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("5000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        assertThrows(IllegalArgumentException.class, () -> bMov.conciliar(p, porBanco("4990000"), null, null));
        bMov.conciliar(p, porBanco("4990000"), "COMISION_BANCARIA", null);
        assertEquals(0, bAntes.add(new BigDecimal("4990000")).compareTo(banco(bJdbc)));
        Map<String, Object> m = bJdbc.queryForMap("select estado, diferencia from convenio.deuda_movimiento where uuid = cast(? as uuid)", p);
        assertEquals("CONCILIADO", m.get("estado"));
        assertEquals(0, new BigDecimal("10000").compareTo((BigDecimal) m.get("diferencia")));
        // Efecto neto: la deuda baja por lo informado en las dos (CxC en la acreedora, solicitud en la deudora).
        assertEquals(0, cxcAntes.subtract(new BigDecimal("5000000")).compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals("CONCLUIDO", fJdbc.queryForObject("select estado from operaciones.solicitud_pago where id = ?", String.class,
                deuda(fJdbc, deuda).get("solicitud_pago_id")));
        assertEquals(1, bodegaEnvia());
        assertEquals("CONCILIADO", estadoMov(fJdbc, p));
    }

    // 4) Fuera del tope: rechazo → la emisora pide anular → la árbitra anula → la emisora recupera la plata.
    @Test
    void fueraDelTopeRechazoYAnulacion() {
        String deuda = prestamo("5000000");
        BigDecimal bAntes = banco(bJdbc), fAntes = banco(fJdbc);
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("5000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        assertThrows(IllegalArgumentException.class, () -> bMov.conciliar(p, porBanco("4000000"), "COMISION_BANCARIA", null));
        bMov.rechazar(p, "entró 4.000.000", null);
        assertEquals(1, bodegaEnvia());
        assertEquals("DIFERENCIA", estadoMov(fJdbc, p));
        fMov().pedirAnulacion(p, "se rehace", null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADO", estadoMov(bJdbc, p));
        assertEquals(1, bodegaEnvia());
        assertEquals("ANULADO", estadoMov(fJdbc, p));
        assertEquals(0, fAntes.compareTo(banco(fJdbc)), "la deudora recupera la plata");
        assertEquals(0, bAntes.compareTo(banco(bJdbc)), "la acreedora no registra nada");
        Map<String, Object> sp = fJdbc.queryForMap("select estado, coalesce(monto_pagado,0) as pagado from operaciones.solicitud_pago where id = ?",
                deuda(fJdbc, deuda).get("solicitud_pago_id"));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) sp.get("pagado")));
    }

    // 5) Anulación y conciliación al mismo tiempo: gana una sola y la plata de las dos cierra.
    @Test
    void anulacionYConciliacionEnParalelo() throws Exception {
        String deuda = prestamo("3000000");
        BigDecimal total = banco(bJdbc).add(banco(fJdbc));
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("3000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        fMov().pedirAnulacion(p, "se arrepintió", null);
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<?> a = ex.submit(() -> farmaciaEnvia());
        Future<?> c = ex.submit(() -> { try { bMov.conciliar(p, porBanco("3000000"), null, null); } catch (IllegalArgumentException ignorada) { } });
        a.get(60, TimeUnit.SECONDS);
        c.get(60, TimeUnit.SECONDS);
        ex.shutdown();
        for (int i = 0; i < 3; i++) { bodegaEnvia(); farmaciaEnvia(); }
        String eb = estadoMov(bJdbc, p), ef = estadoMov(fJdbc, p);
        assertEquals(eb, ef, "las dos terminan igual");
        assertTrue("ANULADO".equals(eb) || "CONCILIADO".equals(eb), eb);
        assertEquals(0, total.compareTo(banco(bJdbc).add(banco(fJdbc))), "la plata de las dos cierra");
    }

    // 6) Devolución de un pago conciliado: sale de la acreedora, la deuda vuelve a abrirse, la deudora lo concilia.
    @Test
    void devolucionDeUnPagoConciliado() {
        String deuda = prestamo("2000000");
        BigDecimal cxcAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        BigDecimal total = banco(bJdbc).add(banco(fJdbc));
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("2000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p, porBanco("2000000"), null, null);
        assertEquals(1, bodegaEnvia());
        String dev = UUID.randomUUID().toString();
        bMov.registrarDevolucion(p, dev, porBanco("2000000"), "pagó dos veces", null);
        assertEquals(0, cxcAntes.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "la CxC vuelve a abrirse");
        assertThrows(IllegalArgumentException.class,
                () -> bMov.registrarDevolucion(p, UUID.randomUUID().toString(), porBanco("2000000"), "otra vez", null));
        assertEquals(1, bodegaEnvia());
        fMov().conciliar(dev, porBanco("2000000"), null, null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("CONCILIADO", estadoMov(bJdbc, dev));
        assertEquals(0, total.compareTo(banco(bJdbc).add(banco(fJdbc))));
        Map<String, Object> sp = fJdbc.queryForMap("select estado, coalesce(monto_pagado,0) as pagado from operaciones.solicitud_pago where id = ?",
                deuda(fJdbc, deuda).get("solicitud_pago_id"));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) sp.get("pagado")), String.valueOf(sp));
    }

    // 7) Vencidos: un INFORMADO pasado de plazo se reenvía y se avisa una sola vez.
    @Test
    void avisarVencidos() {
        String deuda = prestamo("1000000");
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("1000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        fJdbc.update("update convenio.deuda_movimiento set vence_en = now() - interval '1 hour' where uuid = cast(? as uuid)", p);
        assertEquals(1, fMov().avisarVencidos());
        assertEquals(0, fMov().avisarVencidos());
        assertEquals(1, farmaciaEnvia()); // el reenvío llega y Bodega no lo duplica
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.deuda_movimiento where uuid = cast(? as uuid)", Integer.class, p));
    }

    // 8) Pasar a manual: con la red encendida o con movimientos abiertos, no; apagada y sin abiertos, la solicitud vuelve a COMPRA.
    @Test
    void desvincularConLaRedApagada() {
        String deuda = prestamo("1500000");
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("500000"), fUsuario());
        assertThrows(RuntimeException.class, () -> fDeudas.desvincular(deuda, "pasa a manual", true, false, null));
        assertTrue(fMov().tieneMovimientosAbiertos(((Number) deuda(fJdbc, deuda).get("id")).longValue()));
        assertThrows(RuntimeException.class, () -> fDeudas.desvincular(deuda, "pasa a manual", false, true, null));
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p, porBanco("500000"), null, null);
        assertEquals(1, bodegaEnvia());
        assertFalse(fMov().tieneMovimientosAbiertos(((Number) deuda(fJdbc, deuda).get("id")).longValue()));
        fDeudas.desvincular(deuda, "pasa a manual", false, false, null);
        Map<String, Object> d = deuda(fJdbc, deuda);
        assertNotNull(d.get("manual_desde"));
        assertEquals("COMPRA", fJdbc.queryForObject("select tipo from operaciones.solicitud_pago where id = ?", String.class,
                d.get("solicitud_pago_id")));
        assertThrows(IllegalArgumentException.class,
                () -> fMov().pagar(deuda, UUID.randomUUID().toString(), lineaBanco("1000"), fUsuario()));
    }

    // ------------------------------------------------------------------ casos de la auditoría (plan F2b)

    private int muerto() throws Exception {
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    // 9) Préstamo en USD pagado en guaraníes con cotización: la deuda baja en USD y la CxC en PYG por el CARGO.
    @Test
    void prestamoEnDolaresPagadoEnGuaranies() {
        Long usd = bJdbc.queryForObject("select id from financiero.moneda where coalesce(codigo_iso,'') = 'USD' or denominacion = 'DOLAR' order by id limit 1", Long.class);
        bJdbc.update("insert into financiero.cambio (moneda_id, valor_en_gs, activo, creado_en) values (?, 7000, true, now())", usd);
        Long usdF = fJdbc.queryForObject("select id from financiero.moneda where coalesce(codigo_iso,'') = 'USD' or denominacion = 'DOLAR' order by id limit 1", Long.class);
        fJdbc.update("insert into financiero.cambio (moneda_id, valor_en_gs, activo, creado_en) values (?, 7000, true, now())", usdF);
        String deuda = new TransactionTemplate(bTx).execute(s -> bDeudas.proponer(PAR_EN_BODEGA, "ACREEDORA", "PRESTAMO", "USD",
                new BigDecimal("1000.00"), LocalDate.of(2026, 12, 8), LocalDate.of(2027, 3, 31), 3, null, "Préstamo USD IT", true, null));
        assertEquals(1, bodegaEnvia());
        fDeudas.confirmar(deuda, null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("APLICADO", deuda(bJdbc, deuda).get("estado"), String.valueOf(deuda(bJdbc, deuda).get("error_aplicacion")));
        BigDecimal cxcAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        BigDecimal bAntes = banco(bJdbc), fAntes = banco(fJdbc);

        com.franco.dev.service.financiero.PagoProveedorService.LineaPago l = lineaBanco("7000000").get(0);
        l.setCotizacion(new BigDecimal("0.00014285714")); // PYG → USD, como en el motor (montoSolicitud = monto × cotización)
        l.setMontoSolicitud(new BigDecimal("1000.00"));
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, Collections.singletonList(l), fUsuario());
        assertEquals(0, new BigDecimal("1000.00").compareTo(
                fJdbc.queryForObject("select monto from convenio.deuda_movimiento where uuid = cast(? as uuid)", BigDecimal.class, p)));
        assertEquals(0, fAntes.subtract(new BigDecimal("7000000")).compareTo(banco(fJdbc)), "sale en guaraníes");
        assertEquals("CONCLUIDO", fJdbc.queryForObject("select estado from operaciones.solicitud_pago where id = ?", String.class,
                deuda(fJdbc, deuda).get("solicitud_pago_id")));
        assertEquals(1, farmaciaEnvia());
        DeudaMovimientoService.Plata entra = porBanco("7000000");
        entra.cotizacion = null;
        assertThrows(IllegalArgumentException.class, () -> bMov.conciliar(p, entra, null, null), "sin cotización no se adivina");
        entra.cotizacion = new BigDecimal("0.00014285714"); // PYG → USD
        bMov.conciliar(p, entra, null, null);
        assertEquals(0, bAntes.add(new BigDecimal("7000000")).compareTo(banco(bJdbc)), "entra exacto: " + banco(bJdbc));
        assertEquals(0, cxcAntes.subtract(new BigDecimal("7000000")).compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)),
                "la CxC baja lo del CARGO: " + saldoCliente(bJdbc, PAR_EN_BODEGA));
        assertEquals(1, bodegaEnvia());
        assertEquals("CONCILIADO", estadoMov(fJdbc, p));
    }

    // 10) El mismo pago dos veces con la misma clave: una sola salida de banco, un solo pago y un solo aviso.
    @Test
    void pagoRepetidoConLaMismaClaveNoDuplica() {
        String deuda = prestamo("3000000");
        BigDecimal fAntes = banco(fJdbc);
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("1000000"), fUsuario());
        fMov().pagar(deuda, p, lineaBanco("1000000"), fUsuario());
        assertEquals(0, fAntes.subtract(new BigDecimal("1000000")).compareTo(banco(fJdbc)));
        assertEquals(0, new BigDecimal("1000000").compareTo(fJdbc.queryForObject(
                "select monto_pagado from operaciones.solicitud_pago where id = ?", BigDecimal.class, deuda(fJdbc, deuda).get("solicitud_pago_id"))));
        assertEquals(1, farmaciaEnvia());
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.deuda_movimiento where uuid = cast(? as uuid)", Integer.class, p));
    }

    // 11) Anulación de un desembolso no conciliado: la acreedora recupera su banco (contrasiento) y la deudora no registra nada.
    @Test
    void anulacionDeUnDesembolso() {
        String deuda = prestamo("4000000");
        BigDecimal bAntes = banco(bJdbc), fAntes = banco(fJdbc);
        String mov = UUID.randomUUID().toString();
        bMov.registrarDesembolso(deuda, mov, porBanco("4000000"), null);
        assertEquals(1, bodegaEnvia());
        bMov.pedirAnulacion(mov, "se cargó a la cuenta equivocada", null);
        assertEquals(0, bAntes.subtract(new BigDecimal("4000000")).compareTo(banco(bJdbc)), "no revierte antes de que la otra confirme");
        assertEquals(1, bodegaEnvia());
        assertEquals("ANULADO", estadoMov(fJdbc, mov));
        assertEquals(1, farmaciaEnvia());
        assertEquals("ANULADO", estadoMov(bJdbc, mov));
        assertEquals(0, bAntes.compareTo(banco(bJdbc)));
        assertEquals(0, fAntes.compareTo(banco(fJdbc)));
        // Se puede volver a desembolsar el préstamo completo.
        bMov.registrarDesembolso(deuda, UUID.randomUUID().toString(), porBanco("4000000"), null);
    }

    // 12) Devolución de un desembolso conciliado: la deudora devuelve, la acreedora concilia y el préstamo se puede volver a desembolsar.
    @Test
    void devolucionDeUnDesembolso() {
        String deuda = prestamo("2500000");
        BigDecimal total = banco(bJdbc).add(banco(fJdbc));
        BigDecimal bAntes = banco(bJdbc);
        String mov = UUID.randomUUID().toString();
        bMov.registrarDesembolso(deuda, mov, porBanco("2500000"), null);
        assertEquals(1, bodegaEnvia());
        fMov().conciliar(mov, porBanco("2500000"), null, null);
        assertEquals(1, farmaciaEnvia());
        String dev = UUID.randomUUID().toString();
        fMov().registrarDevolucion(mov, dev, porBanco("2500000"), "no se usó", null);
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(dev, porBanco("2500000"), null, null);
        assertEquals(1, bodegaEnvia());
        assertEquals("CONCILIADO", estadoMov(fJdbc, dev));
        assertEquals(0, bAntes.compareTo(banco(bJdbc)));
        assertEquals(0, total.compareTo(banco(bJdbc).add(banco(fJdbc))));
        bMov.registrarDesembolso(deuda, UUID.randomUUID().toString(), porBanco("2500000"), null);
    }

    // 13) Pago con cheque al día por el motor de pagos.
    @Test
    void pagoConCheque() {
        String deuda = prestamo("1200000");
        Long chequera = fJdbc.queryForObject("select min(id) from financiero.chequera where cuenta_bancaria_id = 1 and estado = 'ACTIVA'", Long.class);
        assertNotNull(chequera, "la base de prueba necesita una chequera activa de la cuenta 1");
        com.franco.dev.service.financiero.PagoProveedorService.LineaPago l = lineaBanco("1200000").get(0);
        l.setFuente(com.franco.dev.domain.financiero.enums.FuentePago.CHEQUE);
        l.setChequeraId(chequera);
        l.setDiferido(false);
        l.setFechaEmision(java.time.LocalDateTime.now());
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, Collections.singletonList(l), fUsuario());
        Long pagoId = fJdbc.queryForObject("select pago_id from convenio.deuda_movimiento where uuid = cast(? as uuid)", Long.class, p);
        assertEquals(1, fJdbc.queryForObject("select count(*) from financiero.pago_solicitud_detalle where pago_id = ? and cheque_id is not null",
                Integer.class, pagoId));
        assertEquals("CONCLUIDO", fJdbc.queryForObject("select estado from operaciones.solicitud_pago where id = ?", String.class,
                deuda(fJdbc, deuda).get("solicitud_pago_id")));
        assertEquals("CHEQUE", fJdbc.queryForObject("select fuente from convenio.deuda_movimiento where uuid = cast(? as uuid)", String.class, p));
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p, porBanco("1200000"), null, null);
        assertEquals("CONCILIADO", estadoMov(bJdbc, p));
    }

    // 14) Corte de red entre el pago y el aviso: queda en la bandeja, se reintenta y llega una sola vez.
    @Test
    void corteDeRedEntrePasos() throws Exception {
        String deuda = prestamo("900000");
        String p = UUID.randomUUID().toString();
        fMov().pagar(deuda, p, lineaBanco("900000"), fUsuario());
        assertEquals(0, scheduler(farmacia, muerto()).procesar(50));
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.deuda_movimiento where uuid = cast(? as uuid)", Integer.class, p));
        assertEquals("INFORMADO", estadoMov(fJdbc, p));
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ?", PAR_EN_FARMACIA);
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p, porBanco("900000"), null, null);
        // La confirmación también se corta: la deudora sigue INFORMADO hasta el reintento.
        assertEquals(0, scheduler(null, muerto()).procesar(50));
        assertEquals("INFORMADO", estadoMov(fJdbc, p));
        bJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ?", PAR_EN_BODEGA);
        assertEquals(1, bodegaEnvia());
        assertEquals("CONCILIADO", estadoMov(fJdbc, p));
        // Reenvío del aviso ya entregado: no duplica.
        fJdbc.update("update convenio.bandeja_salida set estado = 'PENDIENTE', proximo_intento = now() where empresa_par_id = ?", PAR_EN_FARMACIA);
        farmaciaEnvia();
        assertEquals(1, bJdbc.queryForObject("select count(*) from convenio.deuda_movimiento where uuid = cast(? as uuid)", Integer.class, p));
        assertEquals("CONCILIADO", estadoMov(bJdbc, p));
    }

    // 15) SALDO_INICIAL no mueve plata: no tiene desembolso y confirmarlo no toca cajas ni bancos.
    @Test
    void saldoInicialSinMovimientoDeCaja() {
        BigDecimal bAntes = banco(bJdbc), fAntes = banco(fJdbc);
        Integer cajasB = bJdbc.queryForObject("select count(*) from financiero.movimiento_caja_virtual", Integer.class);
        String deuda = new TransactionTemplate(bTx).execute(s -> bDeudas.proponer(PAR_EN_BODEGA, "ACREEDORA", "SALDO_INICIAL", "PYG",
                new BigDecimal("800000"), LocalDate.of(2026, 12, 8), LocalDate.of(2027, 1, 31), null, null, "Saldo IT", true, null));
        assertEquals(1, bodegaEnvia());
        fDeudas.confirmar(deuda, null);
        assertEquals(1, farmaciaEnvia());
        assertThrows(IllegalArgumentException.class,
                () -> bMov.registrarDesembolso(deuda, UUID.randomUUID().toString(), porBanco("800000"), null));
        assertEquals(0, bAntes.compareTo(banco(bJdbc)));
        assertEquals(0, fAntes.compareTo(banco(fJdbc)));
        assertEquals(cajasB, bJdbc.queryForObject("select count(*) from financiero.movimiento_caja_virtual", Integer.class));
        // Sí se paga, como cualquier deuda.
        fMov().pagar(deuda, UUID.randomUUID().toString(), lineaBanco("800000"), fUsuario());
    }
}
