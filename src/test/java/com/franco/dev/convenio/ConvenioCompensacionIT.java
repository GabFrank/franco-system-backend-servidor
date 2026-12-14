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
 * F2c (compensación de saldos cruzados) punta a punta entre DOS instancias del central (#746): «Bodega» es el contexto del test (base alpha_it) y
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
class ConvenioCompensacionIT {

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
        levantarFarmacia(true);
    }

    /** Levanta (o relevanta) la instancia «Farmacia» con la red encendida o apagada. */
    private void levantarFarmacia(boolean red) {
        String url = System.getProperty("it.convenio.db2");
        // Como argumentos de línea de comando: ganan sobre las variables de entorno del datasource de Bodega.
        farmacia = new SpringApplicationBuilder(FrancoSystemsApplication.class)
                .profiles("dev", "user-dev")
                // Como @SpringBootTest: que el escaneo no levante clases de los tests (controladores de prueba).
                .initializers(ctx -> ctx.getBeanFactory().registerSingleton("sinClasesDeTest", new SinClasesDeTest()))
                .run("--server.port=0", "--spring.jpa.properties.hibernate.search.backend.directory.root=/estacion/tmp/lucene-farmacia-it", "--spring.datasource.url=" + url, "--spring.flyway.url=" + url,
                        "--convenio.red.enabled=" + red, "--convenio.propio.nombre=Farmacia IT", "--convenio.propio.ruc=" + RUC_FARMACIA,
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
            j.update("delete from convenio.compensacion_evento where compensacion_id in (select id from convenio.compensacion where empresa_par_id in (?,?))",
                    PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.compensacion_item where compensacion_id in (select id from convenio.compensacion where empresa_par_id in (?,?))",
                    PAR_EN_BODEGA, PAR_EN_FARMACIA);
            j.update("delete from convenio.compensacion where empresa_par_id in (?,?)", PAR_EN_BODEGA, PAR_EN_FARMACIA);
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

    // ------------------------------------------------------------------ F2c

    @Autowired private CompensacionService bComp;

    private CompensacionService fComp() {
        return farmacia.getBean(CompensacionService.class);
    }

    /** Préstamo en Gs: Bodega presta (acreedora), Farmacia debe; aplicado en las dos. */
    private String bodegaLePresta(String monto) {
        String uuid = new TransactionTemplate(bTx).execute(s -> bDeudas.proponer(PAR_EN_BODEGA, "ACREEDORA", "PRESTAMO", "PYG",
                new BigDecimal(monto), LocalDate.of(2026, 10, 1), LocalDate.of(2027, 3, 31), null, null, "Préstamo F2c IT", true, null));
        assertEquals(1, bodegaEnvia());
        fDeudas.confirmar(uuid, null);
        assertEquals(1, farmaciaEnvia());
        aplicadaEnLasDos(uuid);
        return uuid;
    }

    /** Saldo inicial en Gs: Bodega le debe a Farmacia; aplicado en las dos. */
    private String bodegaLeDebe(String monto) {
        String uuid = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "PYG", monto);
        assertEquals(1, farmaciaEnvia());
        bDeudas.confirmar(uuid, null);
        assertEquals(1, bodegaEnvia());
        aplicadaEnLasDos(uuid);
        return uuid;
    }

    private void aplicadaEnLasDos(String uuid) {
        assertEquals("APLICADO", deuda(bJdbc, uuid).get("estado"), String.valueOf(deuda(bJdbc, uuid).get("error_aplicacion")));
        assertEquals("APLICADO", deuda(fJdbc, uuid).get("estado"), String.valueOf(deuda(fJdbc, uuid).get("error_aplicacion")));
    }

    /** Entrega todo lo pendiente en las dos direcciones. */
    private void entregarTodo() {
        for (int i = 0; i < 10; i++) if (bodegaEnvia() + farmaciaEnvia() == 0) return;
    }

    private String estadoComp(JdbcTemplate j, String uuid) {
        List<String> l = j.queryForList("select estado from convenio.compensacion where uuid = cast(? as uuid)", String.class, uuid);
        return l.isEmpty() ? null : l.get(0);
    }

    private Map<String, Object> sp(JdbcTemplate j, String deudaUuid) {
        return j.queryForMap("select estado::text as estado, coalesce(monto_pagado, 0) as pagado from operaciones.solicitud_pago where id = ?",
                deuda(j, deudaUuid).get("solicitud_pago_id"));
    }

    private static void igual(String esperado, Object real) {
        assertEquals(0, new BigDecimal(esperado).compareTo((BigDecimal) real), "esperado " + esperado + " y es " + real);
    }

    private static List<CompensacionService.Item> items(String... pares) {
        List<CompensacionService.Item> r = new ArrayList<>();
        for (int i = 0; i < pares.length; i += 2) r.add(new CompensacionService.Item(pares[i], new BigDecimal(pares[i + 1])));
        return r;
    }

    /** Bodega propone compensar 4M: el préstamo que le dio a Farmacia (6M) contra lo que le debe (4M). */
    private String[] escenario() {
        String prestamo = bodegaLePresta("6000000");
        String saldo = bodegaLeDebe("4000000");
        return new String[]{prestamo, saldo};
    }

    // 1) sugerir: el menor de los dos totales, de cada lado.
    @Test
    void sugerirElMaximo() {
        String[] e = escenario();
        List<CompensacionService.Item> s = bComp.sugerir(PAR_EN_BODEGA, "PYG");
        assertEquals(2, s.size());
        for (CompensacionService.Item it : s) igual("4000000", it.monto);
        assertTrue(s.stream().anyMatch(x -> x.deuda.equals(e[0])) && s.stream().anyMatch(x -> x.deuda.equals(e[1])));
    }

    // 2) Camino feliz en Gs: las dos APLICADO, cuentas y solicitudes iguales en las dos, sin caja ni banco.
    @Test
    void caminoFeliz() {
        String[] e = escenario();
        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        BigDecimal bBanco = banco(bJdbc), fBanco = banco(fJdbc);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "4000000", e[1], "4000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        assertEquals("PROPUESTO", estadoComp(fJdbc, uuid));
        fComp().confirmar(uuid, null);
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        assertEquals(1, farmaciaEnvia());
        assertEquals("APLICADO", estadoComp(bJdbc, uuid), String.valueOf(bComp.buscar(uuid).get("error_aplicacion")));
        // Bodega: su CxC con Farmacia baja 4M (el préstamo queda en 2M) y su deuda con Farmacia queda pagada.
        assertEquals(0, bCxc.subtract(new BigDecimal("4000000")).compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals("CONCLUIDO", sp(bJdbc, e[1]).get("estado"));
        // Farmacia: su CxC con Bodega queda en cero por ese saldo y el préstamo, parcial con 4M pagados.
        assertEquals(0, fCxc.subtract(new BigDecimal("4000000")).compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)));
        assertEquals("PARCIAL", sp(fJdbc, e[0]).get("estado"));
        igual("4000000", sp(fJdbc, e[0]).get("pagado"));
        // Sin caja ni banco.
        assertEquals(0, bBanco.compareTo(banco(bJdbc)));
        assertEquals(0, fBanco.compareTo(banco(fJdbc)));
        // Saldo abierto igual en las dos y reservas liberadas.
        igual("2000000", bMov.saldoAbierto(deuda(bJdbc, e[0])));
        igual("2000000", fMov().saldoAbierto(deuda(fJdbc, e[0])));
        igual("0", bMov.saldoAbierto(deuda(bJdbc, e[1])));
        assertEquals(0, (int) bJdbc.queryForObject("select count(*) from convenio.compensacion_item where reserva_activa", Integer.class));
    }

    // 3) Con la compensación en curso no se paga, ni se concilia, ni se pasa a manual; al rechazar, se libera.
    @Test
    void reservaYRechazo() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "4000000", e[1], "4000000"), null).get("uuid"));
        assertThrows(IllegalArgumentException.class, () -> bMov.pagar(e[1], UUID.randomUUID().toString(), lineaBanco("1000"), null));
        assertEquals(1, bodegaEnvia());
        assertThrows(IllegalArgumentException.class, () -> fMov().pagar(e[0], UUID.randomUUID().toString(), lineaBanco("1000"), fUsuario()));
        // Otra compensación sobre las mismas deudas no entra.
        assertThrows(IllegalArgumentException.class,
                () -> bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000", e[1], "1000"), null));
        fComp().rechazar(uuid, "no coincide con nuestro cierre", null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("RECHAZADO", estadoComp(bJdbc, uuid));
        assertEquals("RECHAZADO", estadoComp(fJdbc, uuid));
        String pago = UUID.randomUUID().toString();
        fMov().pagar(e[0], pago, lineaBanco("1000"), fUsuario()); // ya libre
    }

    // 4) La árbitra con un pago propio sin conciliar: la propuesta se rechaza sola.
    @Test
    void movimientoAbiertoEnLaArbitra() {
        String[] e = escenario();
        fMov().pagar(e[0], UUID.randomUUID().toString(), lineaBanco("1000"), fUsuario()); // INFORMADO en Farmacia, no enviado
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "4000000", e[1], "4000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        assertEquals("RECHAZADO", estadoComp(fJdbc, uuid));
        entregarTodo();
        assertEquals("RECHAZADO", estadoComp(bJdbc, uuid));
    }

    // 5) Retiro: antes de confirmar queda RETIRADO en las dos; si la árbitra ya confirmó, las dos quedan APLICADO.
    @Test
    void retiro() {
        String[] e = escenario();
        String a = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        bComp.retirar(a, "me equivoqué", null);
        entregarTodo();
        assertEquals("RETIRADO", estadoComp(bJdbc, a));
        assertEquals("RETIRADO", estadoComp(fJdbc, a));

        String b = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(b, null);           // la confirmación queda en la bandeja de Farmacia
        bComp.retirar(b, "tarde", null);      // y el retiro cruza en vuelo
        entregarTodo();
        assertEquals("APLICADO", estadoComp(fJdbc, b));
        assertEquals("APLICADO", estadoComp(bJdbc, b));
    }

    // 6) Anular una compensación aplicada: cada una revierte lo suyo y todo vuelve al guaraní.
    @Test
    void anulacionDeAplicada() {
        String[] e = escenario();
        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        Map<String, Object> bSp = sp(bJdbc, e[1]), fSp = sp(fJdbc, e[0]);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "4000000", e[1], "4000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        entregarTodo();
        bComp.pedirAnulacion(uuid, "cierre mal tomado", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals(0, fCxc.compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)));
        assertEquals(bSp.get("estado"), sp(bJdbc, e[1]).get("estado"));
        igual(String.valueOf(bSp.get("pagado")), sp(bJdbc, e[1]).get("pagado"));
        assertEquals(fSp.get("estado"), sp(fJdbc, e[0]).get("estado"));
        igual(String.valueOf(fSp.get("pagado")), sp(fJdbc, e[0]).get("pagado"));
        igual("6000000", fMov().saldoAbierto(deuda(fJdbc, e[0])));
        // Signo: la reversión en la acreedora es AJUSTE_POSITIVO (sube la deuda del cliente).
        assertEquals(1, (int) bJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where tipo = 'AJUSTE_POSITIVO'"
                + " and descripcion like ?", Integer.class, "Reversión compensación convenio · comp " + uuid + "%"));
    }

    // 7) Anulación cruzada: decide la árbitra; las dos ANULADO y una sola reversión por base.
    @Test
    void anulacionCruzada() {
        String[] e = escenario();
        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "4000000", e[1], "4000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        entregarTodo();
        bComp.pedirAnulacion(uuid, "desde Bodega", null);
        fComp().pedirAnulacion(uuid, "desde Farmacia", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals(0, fCxc.compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)));
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc))
            assertEquals(1, (int) j.queryForObject("select count(*) from financiero.movimiento_cliente where tipo = 'AJUSTE_POSITIVO'"
                    + " and descripcion like ?", Integer.class, "Reversión compensación convenio · comp " + uuid + "%"));
    }

    // 8) Una base no puede aplicar (falta el cliente de la par): queda CONFIRMADO con el error y el acuerdo no se pierde;
    //    a) se carga el dato y se reintenta; b) se anula desde la que no aplicó y esa no asienta nada.
    @Test
    void aplicacionFallidaEnUnaBase() {
        String[] e = escenario();
        Long cliente = bJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_BODEGA);
        bJdbc.update("update convenio.empresa_par set cliente_id = null where id = ?", PAR_EN_BODEGA);
        String a = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(a, null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("APLICADO", estadoComp(fJdbc, a));
        assertEquals("CONFIRMADO", estadoComp(bJdbc, a));
        assertNotNull(bComp.buscar(a).get("error_aplicacion"));
        bJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", cliente, PAR_EN_BODEGA);
        bComp.aplicar(a, null);
        assertEquals("APLICADO", estadoComp(bJdbc, a));

        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA);
        Map<String, Object> bSp = sp(bJdbc, e[1]);
        bJdbc.update("update convenio.empresa_par set cliente_id = null where id = ?", PAR_EN_BODEGA);
        String b = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(b, null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("CONFIRMADO", estadoComp(bJdbc, b));
        bComp.pedirAnulacion(b, "no se pudo aplicar", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, b));
        assertEquals("ANULADO", estadoComp(fJdbc, b));
        bJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", cliente, PAR_EN_BODEGA);
        assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        igual(String.valueOf(bSp.get("pagado")), sp(bJdbc, e[1]).get("pagado"));
        assertEquals(0, (int) bJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where descripcion like ?",
                Integer.class, "%comp " + b + "%"));
    }

    // 9) Retiro de una propuesta que la árbitra nunca guardó (hash inválido): lápida y las dos liberan.
    @Test
    void retiroDeDesconocida() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        bJdbc.update("update convenio.bandeja_salida set payload = jsonb_set(payload, '{hash}', to_jsonb(repeat('0', 64)))"
                + " where tipo = 'COMP_PROPUESTA'");
        bodegaEnvia(); // error permanente en Farmacia: no se guarda nada
        assertNull(estadoComp(fJdbc, uuid));
        bComp.retirar(uuid, "no la recibieron", null);
        entregarTodo();
        assertEquals("RETIRADO", estadoComp(bJdbc, uuid));
        assertEquals("RETIRADO", estadoComp(fJdbc, uuid));
        assertEquals(0, (int) bJdbc.queryForObject("select count(*) from convenio.compensacion_item where reserva_activa", Integer.class));
    }

    // 10) Concurrencia: proponer y pagar la misma deuda a la vez; nunca quedan las dos.
    @Test
    void proponerContraPagar() throws Exception {
        String[] e = escenario();
        ExecutorService ex = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final int k = i;
            fs.add(ex.submit(() -> {
                try {
                    if (k % 2 == 0) bComp.proponer(PAR_EN_BODEGA, items(e[0], "100000", e[1], "100000"), null);
                    else bMov.pagar(e[1], UUID.randomUUID().toString(), lineaBanco("100000"), bUsuarios.findById(1L).orElse(null));
                    return true;
                } catch (RuntimeException err) {
                    return false;
                }
            }));
        }
        for (Future<Boolean> f : fs) f.get(60, TimeUnit.SECONDS);
        ex.shutdown();
        int comps = bJdbc.queryForObject("select count(*) from convenio.compensacion where estado = 'PROPUESTO'", Integer.class);
        int pagos = bJdbc.queryForObject("select count(*) from convenio.deuda_movimiento m join convenio.deuda_empresa d on d.id = m.deuda_id"
                + " where d.uuid = cast(? as uuid) and m.estado = 'INFORMADO'", Integer.class, e[1]);
        assertTrue(comps <= 1, "a lo sumo una compensación en curso");
        assertFalse(comps == 1 && pagos > 0, "no puede haber una compensación en curso y un pago abierto sobre la misma deuda");
    }

    // 11) Con reserva no se pasa a manual; con compensación aplicada tampoco (primero se anula).
    @Test
    void desvincularConCompensacion() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertThrows(IllegalArgumentException.class, () -> bDeudas.desvincular(e[1], "manual", false, false, null));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        assertThrows(IllegalArgumentException.class, () -> bDeudas.desvincular(e[1], "manual", false, false, null));
    }

    // 12) Pedido de anulación que llega antes que la confirmación (reordenado): se reintenta, no se descarta.
    @Test
    void anulacionAntesDeLaConfirmacionSeReintenta() throws Exception {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        com.fasterxml.jackson.databind.JsonNode p = objectMapper.readTree("{\"uuid\":\"" + uuid + "\",\"motivo\":\"x\"}");
        assertThrows(IllegalStateException.class, () -> new TransactionTemplate(bTx).executeWithoutResult(st ->
                bComp.recibir(PAR_EN_BODEGA, UUID.randomUUID(), CompensacionService.COMP_ANULACION_PEDIDA, p)));
        assertEquals("PROPUESTO", estadoComp(bJdbc, uuid));
    }

    // 13) Transiciones fuera de orden: confirmación duplicada sobre APLICADO no reaplica; confirmación sobre RECHAZADO → DESCUADRE con reserva.
    @Test
    void confirmacionDuplicadaYSobreRechazada() throws Exception {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        fComp().confirmar(uuid, null);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        BigDecimal cliente = saldoCliente(bJdbc, PAR_EN_BODEGA);
        com.fasterxml.jackson.databind.JsonNode p = objectMapper.readTree("{\"uuid\":\"" + uuid + "\"}");
        new TransactionTemplate(bTx).executeWithoutResult(st ->
                bComp.recibir(PAR_EN_BODEGA, UUID.randomUUID(), CompensacionService.COMP_CONFIRMADA, p));
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        assertEquals(0, cliente.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "la confirmación duplicada no vuelve a aplicar");

        String uuid2 = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "500000", e[1], "500000"), null).get("uuid"));
        entregarTodo();
        fComp().rechazar(uuid2, "no", null);
        entregarTodo();
        assertEquals("RECHAZADO", estadoComp(bJdbc, uuid2));
        com.fasterxml.jackson.databind.JsonNode p2 = objectMapper.readTree("{\"uuid\":\"" + uuid2 + "\"}");
        new TransactionTemplate(bTx).executeWithoutResult(st ->
                bComp.recibir(PAR_EN_BODEGA, UUID.randomUUID(), CompensacionService.COMP_CONFIRMADA, p2));
        assertEquals("DESCUADRE", estadoComp(bJdbc, uuid2));
        assertThrows(RuntimeException.class, () -> bComp.proponer(PAR_EN_BODEGA, items(e[0], "100000", e[1], "100000"), null),
                "con un DESCUADRE las deudas quedan reservadas");
    }

    // 14) La otra empresa ya pasó una deuda a manual: rechaza la anulación y la compensación vuelve a APLICADO en las dos (no se revierte nada).
    @Test
    void anulacionRechazadaPorDeudaManual() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        fComp().confirmar(uuid, null);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        BigDecimal cliente = saldoCliente(bJdbc, PAR_EN_BODEGA);
        fJdbc.update("update convenio.deuda_empresa set manual_desde = now() where uuid = cast(? as uuid)", e[1]);
        bComp.pedirAnulacion(uuid, "cargada de más", null);
        assertEquals("ANULACION_PENDIENTE", estadoComp(bJdbc, uuid));
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        assertEquals(0, cliente.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "no se revirtió nada");
    }

    // 15) DESCUADRE forzado sobre una APLICADO (llega una anulación que nadie pidió) y salida por anulación acordada: las dos revierten.
    @Test
    void descuadreForzadoSeResuelveAnulando() throws Exception {
        String[] e = escenario();
        BigDecimal clienteAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        fComp().confirmar(uuid, null);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        com.fasterxml.jackson.databind.JsonNode p = objectMapper.readTree("{\"uuid\":\"" + uuid + "\",\"motivo\":\"x\"}");
        new TransactionTemplate(bTx).executeWithoutResult(st ->
                bComp.recibir(PAR_EN_BODEGA, UUID.randomUUID(), CompensacionService.COMP_ANULADA, p));
        assertEquals("DESCUADRE", estadoComp(bJdbc, uuid));
        bComp.pedirAnulacion(uuid, "resolver descuadre", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals(0, clienteAntes.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "la cuenta del cliente vuelve a como estaba");
    }

    // 16) Falla inesperada al escribir el 2.º ítem (después de asentar el 1.º): no queda nada a medias; CONFIRMADO con error y se reintenta.
    @Test
    void fallaEnSegundoItemNoDejaNadaAMedias() {
        String[] e = escenario();
        BigDecimal clienteAntes = saldoCliente(bJdbc, PAR_EN_BODEGA);
        Long spId = ((Number) deuda(bJdbc, e[1]).get("solicitud_pago_id")).longValue();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        bJdbc.execute("create or replace function convenio.it_falla_sp() returns trigger language plpgsql as $$ begin"
                + " if new.id = " + spId + " then raise exception 'falla inyectada IT'; end if; return new; end $$");
        bJdbc.execute("create trigger it_falla_sp before update on operaciones.solicitud_pago for each row execute function convenio.it_falla_sp()");
        try {
            fComp().confirmar(uuid, null);
            entregarTodo();
            assertEquals("CONFIRMADO", estadoComp(bJdbc, uuid));
            assertNotNull(bJdbc.queryForObject("select error_aplicacion from convenio.compensacion where uuid = cast(? as uuid)", String.class, uuid));
            assertEquals(0, clienteAntes.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "el 1.er ítem no quedó asentado");
            assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                    + " where c.uuid = cast(? as uuid) and (i.movimiento_cliente_id is not null or i.aplicado_en is not null)", Integer.class, uuid));
        } finally {
            bJdbc.execute("drop trigger if exists it_falla_sp on operaciones.solicitud_pago");
            bJdbc.execute("drop function if exists convenio.it_falla_sp()");
        }
        bComp.aplicar(uuid, null);
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        igual("1000000", sp(bJdbc, e[1]).get("pagado"));
    }

    // ------------------------------------------------------------------ pruebas del plan 3/13, 15, 17-20, 22 (auditoría de etapa 3)

    private com.fasterxml.jackson.databind.JsonNode json(String uuid) throws Exception {
        return objectMapper.readTree("{\"uuid\":\"" + uuid + "\",\"motivo\":\"it\"}");
    }

    private void bRecibe(String tipo, com.fasterxml.jackson.databind.JsonNode p) {
        new TransactionTemplate(bTx).executeWithoutResult(st -> bComp.recibir(PAR_EN_BODEGA, UUID.randomUUID(), tipo, p));
    }

    private void fRecibe(String tipo, com.fasterxml.jackson.databind.JsonNode p) {
        new TransactionTemplate(farmacia.getBean(PlatformTransactionManager.class)).executeWithoutResult(st ->
                fComp().recibir(PAR_EN_FARMACIA, UUID.randomUUID(), tipo, p));
    }

    private int pendientesEn(JdbcTemplate j, long par, String tipo) {
        return j.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and tipo = ? and estado = 'PENDIENTE'",
                Integer.class, par, tipo);
    }

    private String aplicadaEnLasDosComp(String[] e, String m0, String m1) {
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], m0, e[1], m1), null).get("uuid"));
        entregarTodo();
        fComp().confirmar(uuid, null);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        return uuid;
    }

    // Plan 3 y 13 (USD): cuenta del cliente en Gs, cotización con decimales. Dos compensaciones parciales cancelan el préstamo:
    // la 2.ª usa el «resto exacto» y la CxC de esa deuda queda en cero justo; la anulación de la 2.ª la sube por el mismo importe.
    @Test
    void dolaresConRestoExacto() {
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc)) {
            Long usd = j.queryForObject("select id from financiero.moneda where coalesce(codigo_iso,'') = 'USD' or denominacion = 'DOLAR' order by id limit 1", Long.class);
            j.update("insert into financiero.cambio (moneda_id, valor_en_gs, activo, creado_en) values (?, 7333.37, true, now())", usd);
        }
        BigDecimal cxc0 = saldoCliente(bJdbc, PAR_EN_BODEGA);
        String prestamo = new TransactionTemplate(bTx).execute(s -> bDeudas.proponer(PAR_EN_BODEGA, "ACREEDORA", "PRESTAMO", "USD",
                new BigDecimal("600.01"), LocalDate.of(2026, 10, 1), LocalDate.of(2027, 3, 31), null, null, "Préstamo USD F2c IT", true, null));
        assertEquals(1, bodegaEnvia());
        fDeudas.confirmar(prestamo, null);
        assertEquals(1, farmaciaEnvia());
        aplicadaEnLasDos(prestamo);
        BigDecimal cargo = saldoCliente(bJdbc, PAR_EN_BODEGA).subtract(cxc0);
        assertTrue(cargo.signum() > 0, "el préstamo asentó un CARGO en Gs: " + cargo);
        String saldo = proponerEnFarmacia("ACREEDORA", "SALDO_INICIAL", "USD", "1000.00");
        assertEquals(1, farmaciaEnvia());
        bDeudas.confirmar(saldo, null);
        assertEquals(1, bodegaEnvia());
        aplicadaEnLasDos(saldo);
        String[] e = {prestamo, saldo};

        aplicadaEnLasDosComp(e, "300.01", "300.01");
        BigDecimal cxcMedio = saldoCliente(bJdbc, PAR_EN_BODEGA);
        String u2 = aplicadaEnLasDosComp(e, "300.00", "300.00");
        assertEquals(0, cxc0.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)),
                "CxC del préstamo en cero exacto: antes " + cxc0 + ", ahora " + saldoCliente(bJdbc, PAR_EN_BODEGA) + ", cargo " + cargo);
        BigDecimal asentado2 = bJdbc.queryForObject("select sum(i.monto_gs_asentado) from convenio.compensacion_item i join convenio.compensacion c"
                + " on c.id = i.compensacion_id where c.uuid = cast(? as uuid)", BigDecimal.class, u2);
        assertEquals(0, cxcMedio.subtract(cxc0).compareTo(asentado2), "el 2.º ítem asentó el resto exacto");
        // Lado deudor (Bodega debe 1000 USD): la SP quedó con 600.01 pagado.
        igual("600.01", sp(bJdbc, saldo).get("pagado"));

        bComp.pedirAnulacion(u2, "prueba USD", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, u2));
        assertEquals("ANULADO", estadoComp(fJdbc, u2));
        assertEquals(0, cxcMedio.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "la reversión sube la CxC por el mismo importe asentado");
        igual("300.01", sp(bJdbc, saldo).get("pagado"));
        assertEquals("PARCIAL", sp(bJdbc, saldo).get("estado"));
    }

    // Plan 20: DEUDA_REVERSION_PEDIDA sobre una deuda reservada o con compensación aplicada → error permanente, no se revierte nada.
    @Test
    void reversionDeDeudaConCompensacionSeRechaza() throws Exception {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        com.fasterxml.jackson.databind.JsonNode p = json(e[0]);
        assertThrows(ConvenioErrorPermanente.class, () -> new TransactionTemplate(bTx).executeWithoutResult(st ->
                bDeudas.recibir(PAR_EN_BODEGA, UUID.randomUUID(), DeudaEmpresaService.DEUDA_REVERSION_PEDIDA, p)), "con reserva");
        entregarTodo();
        fComp().confirmar(uuid, null);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid));
        BigDecimal cxc = saldoCliente(bJdbc, PAR_EN_BODEGA);
        assertThrows(ConvenioErrorPermanente.class, () -> new TransactionTemplate(bTx).executeWithoutResult(st ->
                bDeudas.recibir(PAR_EN_BODEGA, UUID.randomUUID(), DeudaEmpresaService.DEUDA_REVERSION_PEDIDA, p)), "con compensación aplicada");
        assertEquals("APLICADO", deuda(bJdbc, e[0]).get("estado"));
        assertEquals(0, cxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
    }

    // Plan 15: anulación vs pago sobre la misma deuda, 8 hilos: o se anula o se paga; nunca saldo negativo ni doble reversión.
    @Test
    void concurrenciaAnulacionVsPago() throws Exception {
        String[] e = escenario();
        String uuid = aplicadaEnLasDosComp(e, "1000000", "1000000");
        BigDecimal cxcAntesComp = saldoCliente(bJdbc, PAR_EN_BODEGA).add(new BigDecimal("1000000"));
        com.franco.dev.domain.personas.Usuario u = bUsuarios.findById(1L).orElse(null);
        ExecutorService ex = Executors.newFixedThreadPool(8);
        CountDownLatch largada = new CountDownLatch(1);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final boolean anula = i % 2 == 0;
            fs.add(ex.submit(() -> {
                largada.await();
                try {
                    if (anula) bComp.pedirAnulacion(uuid, "concurrencia", null);
                    else bMov.pagar(e[1], UUID.randomUUID().toString(), lineaBanco("3000000"), u);
                    return true;
                } catch (RuntimeException err) {
                    return false;
                }
            }));
        }
        largada.countDown();
        int ok = 0;
        for (Future<Boolean> f : fs) if (f.get(60, TimeUnit.SECONDS)) ok++;
        ex.shutdown();
        int pagos = bJdbc.queryForObject("select count(*) from convenio.deuda_movimiento where deuda_id = ?", Integer.class, deuda(bJdbc, e[1]).get("id"));
        String est = estadoComp(bJdbc, uuid);
        assertTrue(ok >= 1, "algo tiene que pasar");
        assertFalse("ANULACION_PENDIENTE".equals(est) && pagos > 0, "no puede haber anulación pendiente y un pago a la vez");
        assertTrue(pagos <= 1, "un solo pago (el resto ve la deuda sin saldo o reservada): " + pagos);
        entregarTodo();
        int revertidos = bJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.revertido_en is not null", Integer.class, uuid);
        BigDecimal pagado = (BigDecimal) sp(bJdbc, e[1]).get("pagado");
        assertTrue(pagado.signum() >= 0 && pagado.compareTo(new BigDecimal("4000000")) <= 0, "SP en rango: " + pagado);
        if (pagos == 0) {
            assertEquals("ANULADO", estadoComp(bJdbc, uuid));
            assertEquals("ANULADO", estadoComp(fJdbc, uuid));
            assertEquals(2, revertidos, "una sola reversión por ítem");
            assertEquals(0, cxcAntesComp.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
            igual("0", pagado);
        } else {
            assertEquals("APLICADO", estadoComp(bJdbc, uuid));
            assertEquals(0, revertidos);
        }
    }

    // Plan 17, 18 y 22: cada mensaje en cada estado de la tabla 4.7, duplicados y reordenados.
    @Test
    void tablaDeTransiciones() throws Exception {
        String[] e = escenario();
        // Propuesta repetida con el mismo hash → reenvía la respuesta actual; con otro hash → error permanente.
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "500000", e[1], "500000"), null).get("uuid"));
        com.fasterxml.jackson.databind.JsonNode prop = objectMapper.readTree(bJdbc.queryForObject("select payload::text from convenio.bandeja_salida"
                + " where empresa_par_id = ? and tipo = ? order by id desc limit 1", String.class, PAR_EN_BODEGA, CompensacionService.COMP_PROPUESTA));
        entregarTodo();
        assertEquals("PROPUESTO", estadoComp(fJdbc, uuid));
        fRecibe(CompensacionService.COMP_PROPUESTA, prop);
        assertEquals("PROPUESTO", estadoComp(fJdbc, uuid));
        com.fasterxml.jackson.databind.node.ObjectNode otro = ((com.fasterxml.jackson.databind.node.ObjectNode) prop.deepCopy()).put("hash", "0".repeat(64));
        assertThrows(ConvenioErrorPermanente.class, () -> fRecibe(CompensacionService.COMP_PROPUESTA, otro));
        // Mensaje de un uuid desconocido (no propuesta ni retiro) → reintentar.
        assertThrows(IllegalStateException.class, () -> bRecibe(CompensacionService.COMP_CONFIRMADA, json(UUID.randomUUID().toString())));
        // Rechazo/retiro/rechazo de anulación/anulada duplicados en PROPUESTO de la proponente.
        bRecibe(CompensacionService.COMP_ANULACION_RECHAZADA, json(uuid));
        assertEquals("PROPUESTO", estadoComp(bJdbc, uuid));
        // Confirmación (y su duplicado) → APLICADO una sola vez.
        fComp().confirmar(uuid, null);
        entregarTodo();
        BigDecimal cxc = saldoCliente(bJdbc, PAR_EN_BODEGA);
        for (String t : Arrays.asList(CompensacionService.COMP_CONFIRMADA, CompensacionService.COMP_RECHAZADA,
                CompensacionService.COMP_RETIRADA, CompensacionService.COMP_ANULACION_RECHAZADA)) {
            bRecibe(t, json(uuid));
            assertEquals("APLICADO", estadoComp(bJdbc, uuid), t + " en APLICADO no cambia nada");
        }
        assertEquals(0, cxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        // Propuesta repetida en la árbitra ya APLICADO → reenvía la confirmación, sin reaplicar.
        int antes = pendientesEn(fJdbc, PAR_EN_FARMACIA, CompensacionService.COMP_CONFIRMADA);
        fRecibe(CompensacionService.COMP_PROPUESTA, prop);
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        assertEquals(antes + 1, pendientesEn(fJdbc, PAR_EN_FARMACIA, CompensacionService.COMP_CONFIRMADA), "reenvía la respuesta actual");
        entregarTodo();
        // Anulación; después: pedido de anulación repetido en ANULADO → reenvía COMP_ANULADA; COMP_ANULADA repetida → se ignora.
        bComp.pedirAnulacion(uuid, "it", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        BigDecimal cxcAnulado = saldoCliente(bJdbc, PAR_EN_BODEGA);
        fRecibe(CompensacionService.COMP_ANULACION_PEDIDA, json(uuid));
        assertEquals(1, pendientesEn(fJdbc, PAR_EN_FARMACIA, CompensacionService.COMP_ANULADA));
        entregarTodo();
        bRecibe(CompensacionService.COMP_ANULADA, json(uuid));
        bRecibe(CompensacionService.COMP_CONFIRMADA, json(uuid));
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals(0, cxcAnulado.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "sin doble reversión");
        // Pedido de anulación sobre RECHAZADO/RETIRADO → imposible: error permanente.
        String rech = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "100000", e[1], "100000"), null).get("uuid"));
        entregarTodo();
        fComp().rechazar(rech, "no", null);
        entregarTodo();
        assertEquals("RECHAZADO", estadoComp(bJdbc, rech));
        assertThrows(ConvenioErrorPermanente.class, () -> bRecibe(CompensacionService.COMP_ANULACION_PEDIDA, json(rech)));
        // COMP_CONFIRMADA en RETIRADO → DESCUADRE (forzado; la árbitra decide el retiro).
        String ret = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "100000", e[1], "100000"), null).get("uuid"));
        entregarTodo();
        bComp.retirar(ret, "me equivoqué", null);
        entregarTodo();
        assertEquals("RETIRADO", estadoComp(bJdbc, ret));
        bRecibe(CompensacionService.COMP_CONFIRMADA, json(ret));
        assertEquals("DESCUADRE", estadoComp(bJdbc, ret));
    }

    // Plan 19: red apagada en Farmacia con una compensación en vuelo (CONFIRMADO con error allá, retiro pedido acá).
    @Test
    void redApagadaConCompensacionEnVuelo() throws Exception {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        Long clienteF = fJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_FARMACIA);
        fJdbc.update("update convenio.empresa_par set cliente_id = null where id = ?", PAR_EN_FARMACIA);
        fComp().confirmar(uuid, null);
        assertEquals("CONFIRMADO", estadoComp(fJdbc, uuid));
        // Se apaga la red en Farmacia con el COMP_CONFIRMADA todavía en su bandeja.
        ch.qos.logback.classic.Logger lg = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(CompensacionService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> ap = new ch.qos.logback.core.read.ListAppender<>();
        ap.start();
        farmacia.close();
        levantarFarmacia(false);
        try {
            // Spring reinicia logback al levantar el contexto: se engancha después y se corre el mismo gancho de arranque.
            lg.addAppender(ap);
            farmacia.getBean(ConvenioVencidosScheduler.class).alArrancar();
            assertTrue(ap.list.stream().anyMatch(ev -> ev.getFormattedMessage().contains("CONVENIO_COMP_PENDIENTES_RED_APAGADA")),
                    "alerta de pendientes al arrancar con la red apagada");
            assertThrows(IllegalStateException.class, () -> fComp().confirmar(uuid, null), "mutaciones de red rechazadas");
            scheduler(farmacia, puertoBodega).ejecutar(); // la pasada programada: con la red apagada no envía nada
            assertEquals("PROPUESTO", estadoComp(bJdbc, uuid), "a Bodega no le llegó la confirmación");
            assertEquals(1, pendientesEn(fJdbc, PAR_EN_FARMACIA, CompensacionService.COMP_CONFIRMADA), "el mensaje se conserva");
            // Bodega pide retirar: Farmacia rechaza el envío entrante y Bodega lo conserva para reintentar.
            bComp.retirar(uuid, "apuro", null);
            bodegaEnvia();
            assertEquals(1, pendientesEn(bJdbc, PAR_EN_BODEGA, CompensacionService.COMP_RETIRO_PEDIDO), "conservado en la bandeja de Bodega");
            assertEquals("CONFIRMADO", estadoComp(fJdbc, uuid), "no entró nada");
            // Deudas reservadas congeladas: no se pasan a manual ni se pagan.
            assertThrows(RuntimeException.class, () -> fDeudas.desvincular(e[0], "manual", false, false, null));
            assertThrows(RuntimeException.class, () -> fMov().pagar(e[0], UUID.randomUUID().toString(), lineaBanco("1000000"), fUsuario()));
            // Lo único local: aplicar la CONFIRMADO con error, una vez corregida la configuración.
            fJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", clienteF, PAR_EN_FARMACIA);
            fComp().aplicar(uuid, null);
            assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        } finally {
            lg.detachAppender(ap);
            fJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", clienteF, PAR_EN_FARMACIA);
            farmacia.close();
            levantarFarmacia(true);
        }
        // Al reencender se entregan los guardados (el reintento con espera se adelanta) y las dos terminan iguales.
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc))
            j.update("update convenio.bandeja_salida set proximo_intento = now() where estado = 'PENDIENTE' and empresa_par_id in (?,?)",
                    PAR_EN_BODEGA, PAR_EN_FARMACIA);
        entregarTodo();
        assertEquals("APLICADO", estadoComp(bJdbc, uuid), "retiro tardío: la otra ya había confirmado");
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        igual("1000000", sp(bJdbc, e[1]).get("pagado"));
    }

    // ------------------------------------------------------------------ 2.ª auditoría: pruebas 5, 6, 8, ventana del desvío 1, RETIRO_PENDIENTE

    private void reservaEnCurso(JdbcTemplate j, long par, String deudaUuid) {
        Long cid = j.queryForObject("insert into convenio.compensacion (uuid, empresa_par_id, rol_propio, estado, hash_sha256)"
                + " values (gen_random_uuid(), ?, 'PROPONENTE', 'PROPUESTO', repeat('a', 64)) returning id", Long.class, par);
        j.update("insert into convenio.compensacion_item (compensacion_id, deuda_id, monto, reserva_activa) values (?, ?, 1, true)",
                cid, deuda(j, deudaUuid).get("id"));
    }

    private void bloqueadaPorReserva(org.junit.jupiter.api.function.Executable op, String que) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, op, que);
        assertTrue(e.getMessage().contains("compensación en curso"), que + ": " + e.getMessage());
    }

    private int compsEn(JdbcTemplate j, String uuid) {
        return j.queryForObject("select count(*) from convenio.compensacion where uuid = cast(? as uuid)", Integer.class, uuid);
    }

    // Plan 5: propuesta con hash inválido, RUC ajeno o rol no opuesto → error permanente y nada guardado en la árbitra.
    @Test
    void protocoloInvalidoNoGuardaNada() throws Exception {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "500000", e[1], "500000"), null).get("uuid"));
        com.fasterxml.jackson.databind.node.ObjectNode prop = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(
                bJdbc.queryForObject("select payload::text from convenio.bandeja_salida where empresa_par_id = ? and tipo = ? order by id desc limit 1",
                        String.class, PAR_EN_BODEGA, CompensacionService.COMP_PROPUESTA));
        List<com.fasterxml.jackson.databind.node.ObjectNode> malas = Arrays.asList(
                prop.deepCopy().put("hash", "0".repeat(64)),                 // hash inválido
                prop.deepCopy().put("monto", "999999"),                      // datos que no coinciden con el hash
                prop.deepCopy().put("rucProponente", "80099999-9"),          // RUC ajeno
                prop.deepCopy().put("rucArbitra", RUC_BODEGA));              // rol no opuesto (la árbitra sería la misma proponente)
        for (com.fasterxml.jackson.databind.node.ObjectNode m : malas) {
            assertThrows(ConvenioErrorPermanente.class, () -> fRecibe(CompensacionService.COMP_PROPUESTA, m), m.toString());
            assertEquals(0, compsEn(fJdbc, uuid), "nada guardado");
            assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.deuda_empresa d on d.id = i.deuda_id"
                    + " where d.empresa_par_id = ? and i.reserva_activa", Integer.class, PAR_EN_FARMACIA), "nada reservado");
        }
        entregarTodo();
        assertEquals("PROPUESTO", estadoComp(fJdbc, uuid), "la propuesta íntegra sí entra");
    }

    // Plan 6: la árbitra rechaza sola (con motivo) si la deuda pasó a manual, es de otro par, es de otra moneda o no tiene saldo.
    @Test
    void arbitraRechazaAutomaticamente() {
        String[] e = escenario();
        Map<String, String[]> casos = new LinkedHashMap<>();
        casos.put("manual", new String[]{"update convenio.deuda_empresa set manual_desde = now() where uuid = cast(? as uuid)",
                "update convenio.deuda_empresa set manual_desde = null where uuid = cast(? as uuid)"});
        casos.put("moneda", new String[]{"update convenio.deuda_empresa set moneda_iso = 'USD' where uuid = cast(? as uuid)",
                "update convenio.deuda_empresa set moneda_iso = 'PYG' where uuid = cast(? as uuid)"});
        casos.put("saldo", new String[]{"update convenio.deuda_empresa set monto = 500000 where uuid = cast(? as uuid)",
                "update convenio.deuda_empresa set monto = 4000000 where uuid = cast(? as uuid)"});
        fJdbc.update("insert into convenio.empresa_par (id, nombre, ruc, url_api, rol, cliente_id, proveedor_id, activo)"
                + " select 900003, 'Otra IT', '80033333-3', 'https://otra.invalid', rol, cliente_id, proveedor_id, true from convenio.empresa_par where id = ?", PAR_EN_FARMACIA);
        casos.put("otro par", new String[]{"update convenio.deuda_empresa set empresa_par_id = 900003 where uuid = cast(? as uuid)",
                "update convenio.deuda_empresa set empresa_par_id = " + PAR_EN_FARMACIA + " where uuid = cast(? as uuid)"});
        try {
            for (Map.Entry<String, String[]> c : casos.entrySet()) {
                fJdbc.update(c.getValue()[0], e[1]);
                try {
                    String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
                    entregarTodo();
                    assertEquals("RECHAZADO", estadoComp(bJdbc, uuid), c.getKey());
                    String motivo = bJdbc.queryForObject("select string_agg(coalesce(detalle, ''), ' | ') from convenio.compensacion_evento"
                            + " where compensacion_id = (select id from convenio.compensacion where uuid = cast(? as uuid))", String.class, uuid);
                    assertTrue(motivo != null && motivo.replace("|", "").trim().length() > 0, c.getKey() + ": el rechazo trae el motivo: " + motivo);
                } finally {
                    fJdbc.update(c.getValue()[1], e[1]);
                }
            }
        } finally {
            fJdbc.update("delete from convenio.empresa_par where id = 900003");
        }
        // Y libera: con todo en orden, la misma propuesta pasa.
        aplicadaEnLasDosComp(e, "1000000", "1000000");
    }

    // Plan 8: con la deuda reservada fallan pagar, desembolso, devolución, conciliar, rechazar, anular movimiento y desvincular.
    @Test
    void conReservaFallanTodasLasOperaciones() {
        String[] e = escenario(); // e[0]: préstamo de Bodega a Farmacia
        String p2 = UUID.randomUUID().toString();
        fMov().pagar(e[0], p2, lineaBanco("1000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        bMov.conciliar(p2, porBanco("1000000"), null, null);
        entregarTodo();
        String p = UUID.randomUUID().toString();
        fMov().pagar(e[0], p, lineaBanco("1000000"), fUsuario());
        assertEquals(1, farmaciaEnvia());
        reservaEnCurso(bJdbc, PAR_EN_BODEGA, e[0]);
        reservaEnCurso(fJdbc, PAR_EN_FARMACIA, e[0]);
        bloqueadaPorReserva(() -> bMov.conciliar(p, porBanco("1000000"), null, null), "conciliar");
        bloqueadaPorReserva(() -> bMov.rechazar(p, "x", null), "rechazar");
        bloqueadaPorReserva(() -> bMov.registrarDevolucion(p2, UUID.randomUUID().toString(), porBanco("1000000"), "x", null), "devolución");
        bloqueadaPorReserva(() -> bMov.registrarDesembolso(e[0], UUID.randomUUID().toString(), porBanco("100000"), null), "desembolso");
        bloqueadaPorReserva(() -> fMov().pedirAnulacion(p, "x", null), "anular movimiento");
        bloqueadaPorReserva(() -> fMov().pagar(e[0], UUID.randomUUID().toString(), lineaBanco("100000"), fUsuario()), "pagar");
        assertThrows(IllegalArgumentException.class, () -> fDeudas.desvincular(e[0], "manual", false, false, null), "desvincular");
        // Control: sin la reserva, la misma operación pasa.
        bJdbc.update("update convenio.compensacion_item set reserva_activa = false where deuda_id = ?", deuda(bJdbc, e[0]).get("id"));
        bMov.conciliar(p, porBanco("1000000"), null, null);
    }

    // Ventana del desvío 1: el proceso cae después del commit del acuerdo y antes de aplicar (CONFIRMADO sin error y con reserva).
    // Mientras tanto las deudas siguen reservadas; la pasada del scheduler la aplica sin esperar el vencimiento.
    @Test
    void caidaEntreAcuerdoYAplicarLaCompletaElScheduler() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        // Simula la caída en Farmacia: el acuerdo quedó confirmado (y su mensaje encolado) pero el aplicar nunca corrió.
        fJdbc.update("update convenio.compensacion set estado = 'CONFIRMADO', error_aplicacion = null, actualizado_en = now() - interval '10 minutes'"
                + " where uuid = cast(? as uuid)", uuid);
        assertEquals(1, fJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.reserva_activa", Integer.class, uuid) > 0 ? 1 : 0, "las deudas siguen reservadas");
        assertThrows(IllegalArgumentException.class, () -> fMov().pagar(e[0], UUID.randomUUID().toString(), lineaBanco("100000"), fUsuario()));
        fComp().avisarVencidos();
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        assertEquals(0, fJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.reserva_activa", Integer.class, uuid), "libera al aplicar");
        fComp().avisarVencidos();
        assertEquals(2, fJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.aplicado_en is not null", Integer.class, uuid), "una sola aplicación");
    }

    // Desvío 2 también en RETIRO_PENDIENTE: un pedido de anulación que llega antes de la confirmación se reintenta.
    @Test
    void anulacionEnRetiroPendienteSeReintenta() throws Exception {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        bComp.retirar(uuid, "x", null);
        assertEquals("RETIRO_PENDIENTE", estadoComp(bJdbc, uuid));
        assertThrows(IllegalStateException.class, () -> bRecibe(CompensacionService.COMP_ANULACION_PEDIDA, json(uuid)));
        assertEquals("RETIRO_PENDIENTE", estadoComp(bJdbc, uuid));
    }

    private int aplicados(JdbcTemplate j, String uuid) {
        return j.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.aplicado_en is not null", Integer.class, uuid);
    }

    private void cayoAntesDeAplicar(String uuid) {
        fJdbc.update("update convenio.compensacion set estado = 'CONFIRMADO', error_aplicacion = null, actualizado_en = now() - interval '10 minutes'"
                + " where uuid = cast(? as uuid)", uuid);
    }

    // Desvío 1 — las tres vías que aplican una CONFIRMADO (reintento manual, scheduler y confirmación recibida de nuevo)
    // corren a la vez sobre la misma compensación: se aplica una sola vez y el saldo se mueve una sola vez.
    @Test
    void tresViasAplicanALaVezUnaSolaVez() throws Exception {
        String[] e = escenario();
        BigDecimal fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        entregarTodo();
        cayoAntesDeAplicar(uuid);
        com.fasterxml.jackson.databind.JsonNode conf = json(uuid);
        ExecutorService ex = Executors.newFixedThreadPool(9);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            final int k = i % 3;
            fs.add(ex.submit(() -> {
                try {
                    if (k == 0) fComp().aplicar(uuid, null);
                    else if (k == 1) fComp().avisarVencidos();
                    else fRecibe(CompensacionService.COMP_CONFIRMADA, conf);
                } catch (RuntimeException ignorada) {
                    // aplicar sobre una APLICADO rechaza: es lo esperado para los que llegan tarde
                }
                return null;
            }));
        }
        for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        ex.shutdown();
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        assertEquals(2, aplicados(fJdbc, uuid), "una sola aplicación por ítem");
        assertEquals(0, fCxc.subtract(new BigDecimal("1000000")).compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)), "el saldo se mueve una sola vez");
        assertEquals(1, (int) fJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where descripcion like ?",
                Integer.class, "%comp " + uuid + "%"), "un solo movimiento de cuenta corriente");
    }

    // Desvío 1 — una anulación pedida mientras la compensación está CONFIRMADO sin aplicar (Bodega no pudo aplicar),
    // a la vez que el reintento y el scheduler la aplican: o se aplica y después se revierte, o no se aplica nunca.
    // Al final las dos bases quedan ANULADO, sin cambios en el saldo y sin reservas.
    @Test
    void anulacionContraAplicarEnConfirmado() throws Exception {
        Long cliente = bJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_BODEGA);
        for (int vuelta = 0; vuelta < 3; vuelta++) {
            if (vuelta > 0) {
                limpiar();
                pares();
                cliente = bJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_BODEGA);
            }
            String[] e = escenario();
            BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
            bJdbc.update("update convenio.empresa_par set cliente_id = null where id = ?", PAR_EN_BODEGA);
            String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
            assertEquals(1, bodegaEnvia());
            fComp().confirmar(uuid, null);
            assertEquals(1, farmaciaEnvia());
            assertEquals("CONFIRMADO", estadoComp(bJdbc, uuid));
            bJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", cliente, PAR_EN_BODEGA);
            bJdbc.update("update convenio.compensacion set actualizado_en = now() - interval '10 minutes' where uuid = cast(? as uuid)", uuid);
            ExecutorService ex = Executors.newFixedThreadPool(3);
            List<Future<?>> fs = new ArrayList<>();
            fs.add(ex.submit(() -> { try { bComp.pedirAnulacion(uuid, "mal tomada", null); } catch (RuntimeException ignorada) { } return null; }));
            fs.add(ex.submit(() -> { try { bComp.aplicar(uuid, null); } catch (RuntimeException ignorada) { } return null; }));
            fs.add(ex.submit(() -> { try { bComp.avisarVencidos(); } catch (RuntimeException ignorada) { } return null; }));
            for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
            ex.shutdown();
            String est = estadoComp(bJdbc, uuid);
            int n = aplicados(bJdbc, uuid);
            assertTrue(n == 0 || n == 2, "todo o nada: " + n);
            if ("ANULACION_PENDIENTE".equals(est)) {
                String previo = bJdbc.queryForObject("select estado_previo from convenio.compensacion where uuid = cast(? as uuid)", String.class, uuid);
                assertEquals(n == 2 ? "APLICADO" : "CONFIRMADO", previo, "el estado previo coincide con lo aplicado");
            } else {
                assertEquals("APLICADO", est);
                assertEquals(2, n);
                bComp.pedirAnulacion(uuid, "mal tomada", null);
            }
            entregarTodo();
            assertEquals("ANULADO", estadoComp(bJdbc, uuid));
            assertEquals("ANULADO", estadoComp(fJdbc, uuid));
            assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)), "Bodega sin cambios en el saldo");
            assertEquals(0, fCxc.compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)), "Farmacia sin cambios en el saldo");
            assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                    + " where c.uuid = cast(? as uuid) and i.reserva_activa", Integer.class, uuid), "sin reservas colgadas");
            System.out.println("CONCURRENCIA vuelta " + vuelta + ": " + est + ", aplicados " + n);
        }
    }

    // Desvío 2 — la anulación llega antes que la confirmación y agota los reintentos: queda en ERROR en la bandeja,
    // las deudas siguen reservadas en Bodega y el scheduler de vencidos de Farmacia la reenvía; al llegar en orden, las dos ANULADO.
    @Test
    void anulacionAgotaReintentosYElSchedulerLaReenvia() {
        String[] e = escenario();
        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        fComp().pedirAnulacion(uuid, "mal tomada", null);
        // Se retiene la confirmación y la anulación sale sola, en su último intento.
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() + interval '1 day' where empresa_par_id = ? and tipo = ?",
                PAR_EN_FARMACIA, CompensacionService.COMP_CONFIRMADA);
        fJdbc.update("update convenio.bandeja_salida set intentos = ? where empresa_par_id = ? and tipo = ?",
                BandejaSalidaService.MAX_INTENTOS - 1, PAR_EN_FARMACIA, CompensacionService.COMP_ANULACION_PEDIDA);
        farmaciaEnvia();
        assertEquals("ERROR", fJdbc.queryForObject("select estado from convenio.bandeja_salida where empresa_par_id = ? and tipo = ?",
                String.class, PAR_EN_FARMACIA, CompensacionService.COMP_ANULACION_PEDIDA));
        assertEquals("PROPUESTO", estadoComp(bJdbc, uuid));
        assertEquals("ANULACION_PENDIENTE", estadoComp(fJdbc, uuid));
        assertTrue(bJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.reserva_activa", Integer.class, uuid) > 0, "Bodega sigue reservada");
        // Llega la confirmación y vence: el scheduler de Farmacia reenvía la anulación.
        fJdbc.update("update convenio.bandeja_salida set proximo_intento = now() where empresa_par_id = ? and tipo = ?",
                PAR_EN_FARMACIA, CompensacionService.COMP_CONFIRMADA);
        assertTrue(farmaciaEnvia() >= 1);
        fJdbc.update("update convenio.compensacion set vence_en = now() - interval '1 minute' where uuid = cast(? as uuid)", uuid);
        assertTrue(fComp().avisarVencidos() >= 1);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals(0, fCxc.compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)));
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id"
                + " where c.uuid = cast(? as uuid) and i.reserva_activa", Integer.class, uuid), "sin reservas colgadas");
    }

    // Plan 12) DESCUADRE por saldo editado a mano en Bodega antes de aplicar: Bodega no asienta nada y la anulación
    // acordada lo resuelve sin asientos en esa base; Farmacia (que sí aplicó) revierte.
    @Test
    void descuadrePorSaldoEditadoSeResuelveSinAsientos() {
        String[] e = escenario();
        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        Map<String, Object> bSp = sp(bJdbc, e[1]);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        BigDecimal monto = bJdbc.queryForObject("select monto from convenio.deuda_empresa where uuid = cast(? as uuid)", BigDecimal.class, e[1]);
        bJdbc.update("update convenio.deuda_empresa set monto = 500000 where uuid = cast(? as uuid)", e[1]);
        fComp().confirmar(uuid, null);
        assertEquals("APLICADO", estadoComp(fJdbc, uuid));
        assertEquals(1, farmaciaEnvia());
        assertEquals("DESCUADRE", estadoComp(bJdbc, uuid));
        assertEquals(0, aplicados(bJdbc, uuid), "Bodega no asentó nada");
        bJdbc.update("update convenio.deuda_empresa set monto = ? where uuid = cast(? as uuid)", monto, e[1]);
        bComp.pedirAnulacion(uuid, "saldo editado", null);
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals(0, fCxc.compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)));
        igual(String.valueOf(bSp.get("pagado")), sp(bJdbc, e[1]).get("pagado"));
        assertEquals(0, (int) bJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where descripcion like ?",
                Integer.class, "%comp " + uuid + "%"), "sin asientos en Bodega");
        assertEquals(1, (int) fJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where tipo = 'AJUSTE_POSITIVO'"
                + " and descripcion like ?", Integer.class, "Reversión compensación convenio · comp " + uuid + "%"), "Farmacia revierte una vez");
    }

    // Auditoría — aplicar gana la carrera: Bodega está aplicando (un trigger lento retiene la transacción con la fila bloqueada)
    // cuando llega el pedido de anulación; la anulación espera, ve APLICADO, guarda ese estado previo y al final las dos revierten.
    @Test
    void aplicarGanaYDespuesSeAnula() throws Exception {
        String[] e = escenario();
        BigDecimal bCxc = saldoCliente(bJdbc, PAR_EN_BODEGA), fCxc = saldoCliente(fJdbc, PAR_EN_FARMACIA);
        Long cliente = bJdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class, PAR_EN_BODEGA);
        Long spId = ((Number) deuda(bJdbc, e[1]).get("solicitud_pago_id")).longValue();
        bJdbc.update("update convenio.empresa_par set cliente_id = null where id = ?", PAR_EN_BODEGA);
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        assertEquals(1, farmaciaEnvia());
        assertEquals("CONFIRMADO", estadoComp(bJdbc, uuid));
        bJdbc.update("update convenio.empresa_par set cliente_id = ? where id = ?", cliente, PAR_EN_BODEGA);
        bJdbc.execute("create or replace function convenio.it_lento_sp() returns trigger language plpgsql as $$ begin"
                + " if new.id = " + spId + " then perform pg_sleep(3); end if; return new; end $$");
        bJdbc.execute("create trigger it_lento_sp before update on operaciones.solicitud_pago for each row execute function convenio.it_lento_sp()");
        try {
            ExecutorService ex = Executors.newFixedThreadPool(2);
            Future<?> aplicar = ex.submit(() -> bComp.aplicar(uuid, null));
            Thread.sleep(1000); // aplicar ya tiene la fila de la compensación bloqueada y está dentro del trigger
            Future<?> anular = ex.submit(() -> bComp.pedirAnulacion(uuid, "mal tomada", null));
            aplicar.get(60, TimeUnit.SECONDS);
            anular.get(60, TimeUnit.SECONDS);
            ex.shutdown();
        } finally {
            bJdbc.execute("drop trigger if exists it_lento_sp on operaciones.solicitud_pago");
            bJdbc.execute("drop function if exists convenio.it_lento_sp()");
        }
        assertEquals("ANULACION_PENDIENTE", estadoComp(bJdbc, uuid));
        assertEquals("APLICADO", bJdbc.queryForObject("select estado_previo from convenio.compensacion where uuid = cast(? as uuid)", String.class, uuid));
        assertEquals(2, aplicados(bJdbc, uuid), "aplicar terminó antes que la anulación");
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        assertEquals(0, bCxc.compareTo(saldoCliente(bJdbc, PAR_EN_BODEGA)));
        assertEquals(0, fCxc.compareTo(saldoCliente(fJdbc, PAR_EN_FARMACIA)));
        assertEquals(1, (int) bJdbc.queryForObject("select count(*) from financiero.movimiento_cliente where tipo = 'AJUSTE_POSITIVO'"
                + " and descripcion like ?", Integer.class, "Reversión compensación convenio · comp " + uuid + "%"), "Bodega revierte una vez");
    }

    // Plan 14, variante: anulación cruzada. La árbitra valida y reserva al pedir la suya, así que después ya no puede aparecer
    // un problema de su lado por la app (pasar la deuda a manual queda bloqueado) y su decisión es anular: ANULADO en las dos,
    // una reversión por base. (Que la árbitra rechace y las dos vuelvan a APLICADO es anulacionRechazadaPorDeudaManual.)
    @Test
    void anulacionCruzadaLaArbitraYaValido() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        entregarTodo();
        bComp.pedirAnulacion(uuid, "desde Bodega", null);
        fComp().pedirAnulacion(uuid, "desde Farmacia", null);
        assertThrows(IllegalArgumentException.class, () -> fDeudas.desvincular(e[0], "manual", false, false, null),
                "con la anulación en curso no se pasa a manual");
        entregarTodo();
        entregarTodo();
        assertEquals("ANULADO", estadoComp(bJdbc, uuid));
        assertEquals("ANULADO", estadoComp(fJdbc, uuid));
        for (JdbcTemplate j : Arrays.asList(bJdbc, fJdbc))
            assertEquals(1, (int) j.queryForObject("select count(*) from financiero.movimiento_cliente where tipo = 'AJUSTE_POSITIVO'"
                    + " and descripcion like ?", Integer.class, "Reversión compensación convenio · comp " + uuid + "%"));
    }

    // Plan 14, variante: anulación cruzada y la proponente no puede validar el pedido de la árbitra (deuda manual de su lado):
    // igual no responde y decide la árbitra; las dos terminan en el mismo estado. La deuda se marca manual por SQL
    // (por la app queda bloqueado con la reserva), para probar que una edición por fuera no deja las bases distintas.
    @Test
    void anulacionCruzadaProponenteNoValida() {
        String[] e = escenario();
        String uuid = String.valueOf(bComp.proponer(PAR_EN_BODEGA, items(e[0], "1000000", e[1], "1000000"), null).get("uuid"));
        assertEquals(1, bodegaEnvia());
        fComp().confirmar(uuid, null);
        entregarTodo();
        bComp.pedirAnulacion(uuid, "desde Bodega", null);
        fComp().pedirAnulacion(uuid, "desde Farmacia", null);
        bJdbc.update("update convenio.deuda_empresa set manual_desde = now() where uuid = cast(? as uuid)", e[1]);
        entregarTodo();
        entregarTodo();
        System.out.println("VARIANTE14b: B=" + estadoComp(bJdbc, uuid) + " F=" + estadoComp(fJdbc, uuid));
        assertEquals(estadoComp(fJdbc, uuid), estadoComp(bJdbc, uuid), "las dos en el mismo estado");
        assertEquals(0, bJdbc.queryForObject("select count(*) from convenio.bandeja_salida where empresa_par_id = ? and estado = 'ERROR'",
                Integer.class, PAR_EN_BODEGA), "sin envíos en error en Bodega");
    }
}
