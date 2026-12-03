package com.franco.dev.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.TestingAuthenticationToken;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Websocket STOMP {@code /ws/gps} (issue #177, H9): el token llega en el CONNECT y {@code /topic} solo lo publica el
 * servidor (las posiciones entran por TCP desde los equipos GPS, no por aca).
 */
class GpsWebsocketSeguridadTest {

    private final JwtValidator validator = mock(JwtValidator.class);
    private final MessageChannel canal = mock(MessageChannel.class);

    @BeforeEach
    void armar() {
        JwtUser pepe = new JwtUser();
        pepe.setNickname("PEPE");
        when(validator.validate("BUENO")).thenReturn(pepe);
    }

    private GpsWebsocketSeguridad seguridad(String modo) {
        return new GpsWebsocketSeguridad(validator, modo);
    }

    private static Message<byte[]> stomp(StompCommand comando, String authorization, String destino, Principal usuario) {
        StompHeaderAccessor a = StompHeaderAccessor.create(comando);
        if (authorization != null) a.setNativeHeader("Authorization", authorization);
        if (destino != null) a.setDestination(destino);
        if (usuario != null) a.setUser(usuario);
        a.setSessionId("s1");
        a.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], a.getMessageHeaders());
    }

    private static Principal usuarioDe(Message<?> m) {
        return MessageHeaderAccessor.getAccessor(m, StompHeaderAccessor.class).getUser();
    }

    @Test
    void connectConToken_quedaElUsuario() {
        Message<?> m = seguridad("EXIGIR").preSend(stomp(StompCommand.CONNECT, "Token BUENO", null, null), canal);
        assertEquals("PEPE", usuarioDe(m).getName());
    }

    @Test
    void connectSinToken_modoExigir_rechaza() {
        assertThrows(RuntimeException.class,
                () -> seguridad("EXIGIR").preSend(stomp(StompCommand.CONNECT, null, null, null), canal));
    }

    @Test
    void connectTokenInvalido_modoExigir_rechaza() {
        assertThrows(RuntimeException.class,
                () -> seguridad("EXIGIR").preSend(stomp(StompCommand.CONNECT, "Token MALO", null, null), canal));
        assertThrows(RuntimeException.class,
                () -> seguridad("EXIGIR").preSend(stomp(StompCommand.CONNECT, "BUENO", null, null), canal));
    }

    @Test
    void connectSinToken_modoLog_pasaSinUsuario() {
        Message<?> m = seguridad("LOG").preSend(stomp(StompCommand.CONNECT, null, null, null), canal);
        assertNull(usuarioDe(m));
    }

    @Test
    void subscribe_conUsuario_pasa() {
        assertDoesNotThrow(() -> seguridad("EXIGIR").preSend(
                stomp(StompCommand.SUBSCRIBE, null, "/topic/gps/all", new TestingAuthenticationToken("PEPE", null)), canal));
    }

    @Test
    void subscribe_sinUsuario_modoExigir_rechaza() {
        assertThrows(RuntimeException.class, () -> seguridad("EXIGIR").preSend(
                stomp(StompCommand.SUBSCRIBE, null, "/topic/gps/all", null), canal));
    }

    @Test
    void subscribe_sinUsuario_modoLog_pasa() {
        assertDoesNotThrow(() -> seguridad("LOG").preSend(
                stomp(StompCommand.SUBSCRIBE, null, "/topic/gps/all", null), canal));
    }

    /** Con el broker simple, un SEND a /topic se reparte a todos: serian posiciones falsas en los mapas. */
    @Test
    void sendATopic_rechazaSiempre_inclusoConUsuarioYEnLog() {
        assertThrows(RuntimeException.class, () -> seguridad("LOG").preSend(
                stomp(StompCommand.SEND, null, "/topic/gps/all", new TestingAuthenticationToken("PEPE", null)), canal));
        assertThrows(RuntimeException.class, () -> seguridad("LOG").preSend(
                stomp(StompCommand.SEND, null, "/topic/gps/vehiculo/1", null), canal));
    }

    @Test
    void mensajeNoStomp_pasaIntacto() {
        Message<byte[]> m = MessageBuilder.withPayload(new byte[0]).build();
        assertEquals(m, seguridad("EXIGIR").preSend(m, canal));
    }
}
