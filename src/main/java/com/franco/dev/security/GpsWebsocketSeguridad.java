package com.franco.dev.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.util.Collections;

/**
 * Usuario del websocket STOMP {@code /ws/gps} (issue #177, H9). La ruta es publica (el navegador no manda headers
 * en el handshake), asi que el token llega como header nativo del frame CONNECT: {@code Authorization: Token …}.
 *
 * <ul>
 *   <li>CONNECT: valida el token y deja el usuario en la sesion STOMP (los frames siguientes lo traen).</li>
 *   <li>SUBSCRIBE: en {@code EXIGIR}, sin usuario no se escucha.</li>
 *   <li>SEND a {@code /topic/**}: <b>siempre</b> rechazado. Las posiciones entran por TCP desde los equipos GPS y
 *       las publica el servidor; con el broker simple, un SEND de un cliente se repartia a todos los mapas.</li>
 * </ul>
 *
 * {@code seguridad.gps.modo} ({@code LOG} | {@code EXIGIR}; si falta, toma {@code seguridad.websocket.modo}):
 * {@code LOG} deja conectar sin token y lo loguea, para ver que desktops faltan actualizar.
 */
@Component
public class GpsWebsocketSeguridad implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(GpsWebsocketSeguridad.class);
    private static final String TOPIC = "/topic";

    private final JwtValidator validator;
    private final boolean exigir;

    public GpsWebsocketSeguridad(JwtValidator validator,
                                 @Value("${seguridad.gps.modo:${seguridad.websocket.modo:LOG}}") String modo) {
        this.validator = validator;
        this.exigir = "EXIGIR".equalsIgnoreCase(modo == null ? "" : modo.trim());
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor stomp = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (stomp == null || stomp.getCommand() == null) return message;
        switch (stomp.getCommand()) {
            case CONNECT:
            case STOMP:
                conectar(stomp);
                break;
            case SUBSCRIBE:
                if (exigir && stomp.getUser() == null) {
                    throw new MessageDeliveryException(message, "No autorizado: inicie sesión para ver el GPS.");
                }
                break;
            case SEND:
                String destino = stomp.getDestination();
                if (destino != null && (destino.equals(TOPIC) || destino.startsWith(TOPIC + "/"))) {
                    log.warn("GPS websocket {}: SEND a {} rechazado (solo publica el servidor)", stomp.getSessionId(), destino);
                    throw new MessageDeliveryException(message, "No autorizado: solo el servidor publica posiciones.");
                }
                break;
            default:
                break;
        }
        return message;
    }

    private void conectar(StompHeaderAccessor stomp) {
        String token = WebsocketSeguridadListener.token(
                Collections.singletonMap("Authorization", stomp.getFirstNativeHeader("Authorization")));
        if (token == null) {
            token = WebsocketSeguridadListener.token(
                    Collections.singletonMap("authorization", stomp.getFirstNativeHeader("authorization")));
        }
        JwtUser usuario = token != null ? validator.validate(token) : null;
        if (usuario != null) {
            stomp.setUser(WebsocketSeguridadListener.autenticacion(usuario, token));
            return;
        }
        String motivo = token == null ? "sin token" : "token invalido";
        if (exigir) {
            log.warn("GPS websocket {} rechazado: {}", stomp.getSessionId(), motivo);
            throw new MessageDeliveryException("No autorizado: inicie sesión para ver el GPS.");
        }
        log.info("GPS websocket {} sin usuario ({}): se deja conectar (seguridad.gps.modo=LOG)", stomp.getSessionId(), motivo);
    }
}
