package com.franco.dev.service.personas;

import com.franco.dev.graphql.personas.VerificacionRostroResult;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static com.franco.dev.service.personas.LimiteIntentosVerificacionFacial.MAX_RECHAZOS;
import static com.franco.dev.service.personas.LimiteIntentosVerificacionFacial.VENTANA_MS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LimiteIntentosVerificacionFacialTest {

    private final AtomicLong ahora = new AtomicLong(1_000_000L);
    private final LimiteIntentosVerificacionFacial limite = new LimiteIntentosVerificacionFacial();

    @BeforeEach
    void armar() {
        limite.setClock(new Clock() {
            public ZoneOffset getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId z) { return this; }
            public Instant instant() { return Instant.ofEpochMilli(ahora.get()); }
        });
        sesion("CAJA1");
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void alTopeRechazaSinVerificar() {
        rechazar(7L, MAX_RECHAZOS - 1);
        assertDoesNotThrow(() -> limite.exigirDisponible(7L));
        GraphQLException e = assertThrows(GraphQLException.class, () -> limite.exigirDisponible(7L));
        assertEquals(LimiteIntentosVerificacionFacial.MENSAJE, e.getMessage());
    }

    @Test
    void laVentanaVence() {
        rechazar(7L, MAX_RECHAZOS);
        ahora.addAndGet(VENTANA_MS - 1);
        assertThrows(GraphQLException.class, () -> limite.exigirDisponible(7L));
        ahora.addAndGet(1);
        assertDoesNotThrow(() -> limite.exigirDisponible(7L));
    }

    @Test
    void unaAprobacionReinicia() {
        rechazar(7L, MAX_RECHAZOS - 1);
        limite.registrar(7L, resultado(true, true, false));
        rechazar(7L, MAX_RECHAZOS - 1);
        assertDoesNotThrow(() -> limite.exigirDisponible(7L));
    }

    @Test
    void sinRegistroNoCuentaYSinRespuestaSi() {
        for (int i = 0; i < MAX_RECHAZOS * 2; i++) {
            limite.exigirDisponible(7L);
            limite.registrar(7L, resultado(false, false, false));
        }
        for (int i = 0; i < MAX_RECHAZOS; i++) {
            limite.exigirDisponible(8L);
            limite.registrar(8L, resultado(true, false, true));
        }
        assertThrows(GraphQLException.class, () -> limite.exigirDisponible(8L));
    }

    @Test
    void unIntentoQueFallaAntesDeRegistrarCuenta() {
        // Frames inválidos: verificar lanza y registrar no corre.
        for (int i = 0; i < MAX_RECHAZOS; i++) limite.exigirDisponible(7L);
        assertThrows(GraphQLException.class, () -> limite.exigirDisponible(7L));
    }

    @Test
    void rafagaEnParaleloNoPasaDelTope() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(16);
        java.util.concurrent.atomic.AtomicInteger pasaron = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> f = new java.util.ArrayList<>();
        for (int i = 0; i < 500; i++) {
            f.add(pool.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("CAJA1", null));
                try { limite.exigirDisponible(7L); pasaron.incrementAndGet(); } catch (GraphQLException ignored) { }
            }));
        }
        for (java.util.concurrent.Future<?> x : f) x.get();
        pool.shutdown();
        assertEquals(MAX_RECHAZOS, pasaron.get());
    }

    @Test
    void porSesionYPorPersona() {
        rechazar(7L, MAX_RECHAZOS);
        assertDoesNotThrow(() -> limite.exigirDisponible(8L));
        sesion("caja2");
        assertDoesNotThrow(() -> limite.exigirDisponible(7L));
        sesion(" caja1 ");
        assertThrows(GraphQLException.class, () -> limite.exigirDisponible(7L));
    }

    @Test
    void purgaClavesVencidas() {
        for (long id = 0; id <= LimiteIntentosVerificacionFacial.MAX_CLAVES; id++) rechazar(id, 1);
        ahora.addAndGet(VENTANA_MS);
        rechazar(-1L, 1);
        rechazar(-2L, 1);
        // Las vencidas se fueron: queda lugar y la nueva sigue contando.
        rechazar(-1L, MAX_RECHAZOS - 1);
        assertThrows(GraphQLException.class, () -> limite.exigirDisponible(-1L));
        assertDoesNotThrow(() -> limite.exigirDisponible(0L));
    }

    @Test
    void cadaConsultaTieneSuCuenta() {
        rechazar(7L, MAX_RECHAZOS);
        assertDoesNotThrow(() -> limite.exigirDisponible(LimiteIntentosVerificacionFacial.INCORPORAR, 7L));
        for (int i = 0; i < LimiteIntentosVerificacionFacial.MAX_BUSQUEDAS; i++) limite.exigirDisponible(LimiteIntentosVerificacionFacial.BUSCAR, null);
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> limite.exigirDisponible(LimiteIntentosVerificacionFacial.BUSCAR, null));
        assertEquals(LimiteIntentosVerificacionFacial.MENSAJE_GENERAL, e.getMessage());
    }

    @Test
    void devolverNoCuenta() {
        for (int i = 0; i < MAX_RECHAZOS * 3; i++) {
            limite.exigirDisponible(LimiteIntentosVerificacionFacial.BUSCAR, null);
            limite.devolver(LimiteIntentosVerificacionFacial.BUSCAR, null);
        }
        assertDoesNotThrow(() -> limite.exigirDisponible(LimiteIntentosVerificacionFacial.BUSCAR, null));
    }

    private void rechazar(Long id, int veces) {
        for (int i = 0; i < veces; i++) {
            limite.exigirDisponible(id);
            limite.registrar(id, resultado(true, false, false));
        }
    }

    private static VerificacionRostroResult resultado(boolean registro, boolean aprobado, boolean sinRespuesta) {
        VerificacionRostroResult r = new VerificacionRostroResult();
        r.setTieneRegistro(registro);
        r.setAprobado(aprobado);
        r.setSinRespuesta(sinRespuesta);
        return r;
    }

    private static void sesion(String nick) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(nick, null));
    }
}
