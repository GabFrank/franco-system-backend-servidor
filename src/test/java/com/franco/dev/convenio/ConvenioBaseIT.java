package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.support.HttpRequestWrapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Red de convenios F1 contra la DB real y HTTP real (#746). La misma instancia hace de empresa par de sí misma:
 * emite una clave, la usa por /graphql y la bandeja le envía a su propio convenioRecibir (la URL https de la
 * empresa par se redirige al puerto local solo en este test).
 *
 * NO corre en CI (no hay DB): -Dit.financiero=true. Limpia lo que crea.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "convenio.red.enabled=true", "convenio.propio.nombre=Empresa IT", "convenio.propio.ruc=80000001-1",
        "convenio.bandeja.demora-inicial-ms=3600000"})
@ActiveProfiles({"dev", "user-dev"})
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.financiero", matches = "true")
class ConvenioBaseIT {

    static {
        // Igual que FrancoSystemsApplication.main: el esquema GraphQL completo pasa el límite por defecto de tokens.
        graphql.parser.ParserOptions.setDefaultSdlParserOptions(graphql.parser.ParserOptions.getDefaultSdlParserOptions()
                .transform(b -> b.maxTokens(500_000)));
        graphql.parser.ParserOptions.setDefaultParserOptions(graphql.parser.ParserOptions.getDefaultParserOptions()
                .transform(b -> b.maxTokens(500_000)));
        graphql.parser.ParserOptions.setDefaultOperationParserOptions(graphql.parser.ParserOptions.getDefaultOperationParserOptions()
                .transform(b -> b.maxTokens(500_000)));
    }

    @LocalServerPort private int puerto;
    @Autowired private EmpresaParService empresas;
    @Autowired private ConvenioTokenService tokens;
    @Autowired private BandejaSalidaService bandeja;
    @Autowired private ConvenioConfig config;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PlatformTransactionManager txManager;

    private Long empresaId;
    private String clave;
    private final RestTemplate http = new RestTemplate();

    @BeforeEach
    void setUp() {
        String ruc = (10000000 + new Random().nextInt(80000000)) + "-" + new Random().nextInt(10);
        empresaId = empresas.guardar(null, "Empresa par IT", ruc, "https://convenio-par.invalid", "AMBAS", null, null, true);
        clave = tokens.emitir(empresaId, "it");
        System.setProperty("CONVENIO_PAR_" + empresaId + "_TOKEN", clave);
    }

    @AfterEach
    void limpiar() {
        System.clearProperty("CONVENIO_PAR_" + empresaId + "_TOKEN");
        jdbc.update("delete from convenio.recibido where empresa_par_id = ?", empresaId);
        jdbc.update("delete from convenio.bandeja_salida where empresa_par_id = ?", empresaId);
        jdbc.update("delete from convenio.auditoria_llamada where empresa_par_id = ? or (empresa_par_id is null and operacion = 'autenticacion')", empresaId);
        jdbc.update("delete from convenio.token_tecnico where empresa_par_id = ?", empresaId);
        jdbc.update("delete from convenio.empresa_par where id = ?", empresaId);
    }

    private ResponseEntity<String> graphql(String ruta, String clave, String query) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (clave != null) h.set("X-Convenio-Token", clave);
        Map<String, Object> cuerpo = Collections.singletonMap("query", query);
        return http.exchange("http://localhost:" + puerto + ruta, HttpMethod.POST, new HttpEntity<>(cuerpo, h), String.class);
    }

    private JsonNode json(ResponseEntity<String> r) throws Exception {
        return objectMapper.readTree(r.getBody());
    }

    @Test
    void laClaveTecnicaSoloAbreLaListaBlanca() throws Exception {
        JsonNode ping = json(graphql("/graphql", clave, "{ convenioPing { nombre versionContrato empresaParId } }"));
        assertFalse(ping.has("errors") && ping.get("errors").size() > 0, ping.toString());
        assertEquals("Empresa IT", ping.at("/data/convenioPing/nombre").asText());
        assertEquals(empresaId.longValue(), ping.at("/data/convenioPing/empresaParId").asLong());

        // Administración y cualquier otra operación: rechazadas.
        JsonNode admin = json(graphql("/graphql", clave, "mutation { convenioEmitirToken(empresaParId: " + empresaId + ") }"));
        assertTrue(admin.get("errors").size() > 0, admin.toString());
        assertTrue(admin.at("/data/convenioEmitirToken").isNull() || admin.at("/data/convenioEmitirToken").isMissingNode());
        JsonNode otra = json(graphql("/graphql", clave, "{ convenioEmpresasPar { id ruc } }"));
        assertTrue(otra.get("errors").size() > 0, otra.toString());

        Integer rechazadas = jdbc.queryForObject("select count(*) from convenio.auditoria_llamada where empresa_par_id = ? and not ok",
                Integer.class, empresaId);
        assertTrue(rechazadas >= 2);

        // Fuera de /graphql, una clave mala o revocada: 401.
        HttpClientErrorException api = assertThrows(HttpClientErrorException.class, () -> graphql("/api/cualquiera", clave, "{x}"));
        assertEquals(401, api.getRawStatusCode());
        HttpClientErrorException mala = assertThrows(HttpClientErrorException.class,
                () -> graphql("/graphql", "frc_cv_estaclavenoexisteenlabase", "{ convenioPing { nombre } }"));
        assertEquals(401, mala.getRawStatusCode());
        Long tokenId = jdbc.queryForObject("select id from convenio.token_tecnico where empresa_par_id = ?", Long.class, empresaId);
        assertTrue(tokens.revocar(tokenId));
        HttpClientErrorException revocada = assertThrows(HttpClientErrorException.class,
                () -> graphql("/graphql", clave, "{ convenioPing { nombre } }"));
        assertEquals(401, revocada.getRawStatusCode());
    }

    @Test
    void laClaveRevocadaSeRechazaEnGraphql() throws Exception {
        JsonNode antes = json(graphql("/graphql", clave, "{ convenioPing { empresaParId } }"));
        assertEquals(empresaId.longValue(), antes.at("/data/convenioPing/empresaParId").asLong(), antes.toString());

        Long tokenId = jdbc.queryForObject("select id from convenio.token_tecnico where empresa_par_id = ?", Long.class, empresaId);
        assertTrue(tokens.revocar(tokenId));
        assertNull(tokens.validar(clave));
        HttpClientErrorException revocada = assertThrows(HttpClientErrorException.class,
                () -> graphql("/graphql", clave, "{ convenioPing { empresaParId } }"));
        assertEquals(401, revocada.getRawStatusCode());

        // Una clave nueva de la misma empresa sigue andando: la revocación es por clave, no por empresa.
        String nueva = tokens.emitir(empresaId, "it-rotada");
        JsonNode rotada = json(graphql("/graphql", nueva, "{ convenioPing { empresaParId } }"));
        assertEquals(empresaId.longValue(), rotada.at("/data/convenioPing/empresaParId").asLong(), rotada.toString());
        Integer fallidas = jdbc.queryForObject("select count(*) from convenio.auditoria_llamada"
                + " where operacion = 'autenticacion' and not ok", Integer.class);
        assertTrue(fallidas >= 1);
    }

    @Test
    void conLaEmpresaParInactivaSeRechaza() throws Exception {
        JsonNode antes = json(graphql("/graphql", clave, "{ convenioPing { empresaParId } }"));
        assertEquals(empresaId.longValue(), antes.at("/data/convenioPing/empresaParId").asLong(), antes.toString());

        jdbc.update("update convenio.empresa_par set activo = false where id = ?", empresaId);
        assertNull(tokens.validar(clave));
        HttpClientErrorException inactiva = assertThrows(HttpClientErrorException.class,
                () -> graphql("/graphql", clave, "{ convenioPing { empresaParId } }"));
        assertEquals(401, inactiva.getRawStatusCode());

        jdbc.update("update convenio.empresa_par set activo = true where id = ?", empresaId);
        JsonNode reactivada = json(graphql("/graphql", clave, "{ convenioPing { empresaParId } }"));
        assertEquals(empresaId.longValue(), reactivada.at("/data/convenioPing/empresaParId").asLong(), reactivada.toString());
    }

    @Test
    void sinTransaccionNoSeEncola() {
        assertThrows(IllegalTransactionStateException.class, () -> bandeja.encolar(empresaId, "PING", Collections.emptyMap()));
    }

    /** Cliente que manda a este mismo servidor lo que va a la URL https de la empresa par (o a un puerto muerto). */
    private ConvenioBandejaScheduler schedulerHacia(int puertoDestino) {
        RestTemplate rt = new RestTemplate(new SimpleClientHttpRequestFactory());
        rt.getInterceptors().add((req, body, exec) -> exec.execute(new HttpRequestWrapper(req) {
            @Override
            public URI getURI() {
                URI u = req.getURI();
                return URI.create("http://localhost:" + puertoDestino + u.getPath());
            }
        }, body));
        return new ConvenioBandejaScheduler(config, bandeja, empresas, new ConvenioParCliente(rt, objectMapper, config));
    }

    private UUID encolarPing() {
        return new TransactionTemplate(txManager).execute(s -> bandeja.encolar(empresaId, "PING",
                Collections.singletonMap("hola", "mundo")));
    }

    @Test
    void laBandejaEntregaUnaSolaVezAunqueSeReenvie() {
        UUID uuid = encolarPing();
        assertEquals(1, schedulerHacia(puerto).procesar(50));
        assertEquals("ENVIADO", jdbc.queryForObject("select estado from convenio.bandeja_salida where uuid = ?", String.class, uuid));
        assertEquals(1, jdbc.queryForObject("select count(*) from convenio.recibido where uuid = ?", Integer.class, uuid));

        // Como si el proceso hubiera caído después de enviar y antes de marcarlo: vuelve a salir con el mismo uuid.
        jdbc.update("update convenio.bandeja_salida set estado = 'PENDIENTE', proximo_intento = now() where uuid = ?", uuid);
        assertEquals(1, schedulerHacia(puerto).procesar(50));
        assertEquals(1, jdbc.queryForObject("select count(*) from convenio.recibido where uuid = ?", Integer.class, uuid));
    }

    @Test
    void conLaOtraEmpresaCaidaReintentaMasTarde() throws Exception {
        int muerto;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            muerto = s.getLocalPort();
        }
        UUID uuid = encolarPing();
        assertEquals(0, schedulerHacia(muerto).procesar(50));
        Map<String, Object> f = jdbc.queryForMap("select estado, intentos, proximo_intento > now() + interval '50 seconds' as espera"
                + " from convenio.bandeja_salida where uuid = ?", uuid);
        assertEquals("PENDIENTE", f.get("estado"));
        assertEquals(1, ((Number) f.get("intentos")).intValue());
        assertEquals(Boolean.TRUE, f.get("espera"));
        // Todavía no vence: otra pasada no la toma. Al volver la otra empresa (y vencer la espera), sale una vez.
        assertEquals(0, schedulerHacia(puerto).procesar(50));
        jdbc.update("update convenio.bandeja_salida set proximo_intento = now() where uuid = ?", uuid);
        assertEquals(1, schedulerHacia(puerto).procesar(50));
        assertEquals(1, jdbc.queryForObject("select count(*) from convenio.recibido where uuid = ?", Integer.class, uuid));
    }

    @Test
    void dosPasadasEnParaleloNoTomanLaMismaFila() throws Exception {
        for (int i = 0; i < 20; i++) encolarPing();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch largada = new CountDownLatch(1);
        Callable<List<Map<String, Object>>> tomar = () -> {
            largada.await();
            return bandeja.reclamar(15);
        };
        Future<List<Map<String, Object>>> a = pool.submit(tomar);
        Future<List<Map<String, Object>>> b = pool.submit(tomar);
        largada.countDown();
        Set<Object> ids = new HashSet<>();
        int total = 0;
        for (Future<List<Map<String, Object>>> f : Arrays.asList(a, b)) {
            for (Map<String, Object> fila : f.get(30, TimeUnit.SECONDS)) {
                ids.add(fila.get("id"));
                total++;
            }
        }
        pool.shutdown();
        assertEquals(20, total);
        assertEquals(20, ids.size(), "una fila quedó reclamada dos veces");
    }
}
