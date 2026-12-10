package com.franco.dev.security;

import graphql.kickstart.execution.subscriptions.SubscriptionSession;
import graphql.kickstart.execution.subscriptions.apollo.OperationMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Websocket /subscriptions (issue #177): el token llega en connection_init y la operacion corre con ese usuario.
 * En modo LOG nadie queda afuera (se loguea); en EXIGIR, sin token valido no se conecta ni ejecuta.
 */
class WebsocketSeguridadListenerTest {

    private final JwtValidator validator = mock(JwtValidator.class);
    private final SubscriptionSession session = mock(SubscriptionSession.class);
    private final Map<String, Object> propiedades = new HashMap<>();

    @BeforeEach
    void armar() {
        when(session.getUserProperties()).thenReturn(propiedades);
        when(session.getId()).thenReturn("s1");
        JwtUser pepe = new JwtUser();
        pepe.setNickname("PEPE");
        when(validator.validate("BUENO")).thenReturn(pepe);
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    private WebsocketSeguridadListener listener(String modo) {
        return new WebsocketSeguridadListener(validator, modo);
    }

    private static OperationMessage init(Object payload) {
        return new OperationMessage(OperationMessage.Type.GQL_CONNECTION_INIT, null, payload);
    }

    private static OperationMessage start() {
        return new OperationMessage(OperationMessage.Type.GQL_START, "1", Collections.singletonMap("query", "{ x }"));
    }

    private static Map<String, Object> conToken(String valor) {
        return Collections.singletonMap("Authorization", valor);
    }

    @Test
    void tokenValido_laOperacionCorreConEseUsuario() {
        WebsocketSeguridadListener l = listener("EXIGIR");
        l.onConnect(session, init(conToken("Token BUENO")));
        l.onStart(session, start());
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        assertEquals("PEPE", a.getName());
        assertTrue(a.isAuthenticated()); // lo que exige SecurityGraphQLAspect
    }

    @Test
    void elNombreDelCampoSinImportarMayusculas() {
        WebsocketSeguridadListener l = listener("EXIGIR");
        l.onConnect(session, init(Collections.singletonMap("authorization", "Token BUENO")));
        l.onStart(session, start());
        assertEquals("PEPE", SecurityContextHolder.getContext().getAuthentication().getName());
    }

    @Test
    void sinToken_modoLog_conectaYCorreSinUsuario() {
        WebsocketSeguridadListener l = listener("LOG");
        assertDoesNotThrow(() -> l.onConnect(session, init(null)));
        assertDoesNotThrow(() -> l.onStart(session, start()));
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void tokenInvalido_modoLog_conectaSinUsuario() {
        WebsocketSeguridadListener l = listener("LOG");
        assertDoesNotThrow(() -> l.onConnect(session, init(conToken("Token MALO"))));
        l.onStart(session, start());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void sinToken_modoExigir_noConecta() {
        WebsocketSeguridadListener l = listener("EXIGIR");
        assertThrows(RuntimeException.class, () -> l.onConnect(session, init(Collections.emptyMap())));
    }

    @Test
    void tokenInvalido_modoExigir_noConecta() {
        WebsocketSeguridadListener l = listener("EXIGIR");
        assertThrows(RuntimeException.class, () -> l.onConnect(session, init(conToken("Token MALO"))));
        assertThrows(RuntimeException.class, () -> l.onConnect(session, init(conToken("BUENO")))); // sin «Token »
    }

    @Test
    void start_sinUsuario_modoExigir_noEjecuta() {
        WebsocketSeguridadListener l = listener("EXIGIR");
        assertThrows(RuntimeException.class, () -> l.onStart(session, start()));
    }

    /** El hilo de Tomcat atiende sesiones distintas: una sin usuario no hereda el de la anterior. */
    @Test
    void unaSesionSinUsuario_noHeredaElContextoQueDejoOtra() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("OTRO", null, "X"));
        WebsocketSeguridadListener l = listener("LOG");
        l.onConnect(session, init(null));
        l.onStart(session, start());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void reconectarConOtroToken_cambiaElUsuario() {
        JwtUser ana = new JwtUser();
        ana.setNickname("ANA");
        when(validator.validate("DE_ANA")).thenReturn(ana);
        WebsocketSeguridadListener l = listener("LOG");
        l.onConnect(session, init(conToken("Token BUENO")));
        l.onConnect(session, init(conToken("Token DE_ANA")));
        l.onStart(session, start());
        assertEquals("ANA", SecurityContextHolder.getContext().getAuthentication().getName());
        l.onConnect(session, init(null));
        l.onStart(session, start());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void modoDesconocido_esLog() {
        WebsocketSeguridadListener l = listener("cualquiera");
        assertDoesNotThrow(() -> l.onConnect(session, init(null)));
    }
}
