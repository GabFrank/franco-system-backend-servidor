package com.franco.dev.config.websocket;

import com.franco.dev.security.GpsWebsocketSeguridad;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * Configuración de WebSocket utilizando STOMP para mensajería en tiempo real.
 * Utilizado principalmente para:
 * - Actualizaciones de telemetría GPS en tiempo real
 * - Notificaciones de eventos del sistema
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final GpsWebsocketSeguridad seguridad;

    public WebSocketConfig(GpsWebsocketSeguridad seguridad) {
        this.seguridad = seguridad;
    }

    /** Token en el CONNECT y {@code /topic} solo lo publica el servidor (issue #177). */
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(seguridad);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // Habilitar broker simple para enviar mensajes a clientes
        // Los clientes se suscriben a /topic/...
        config.enableSimpleBroker("/topic");

        // Prefijo para mensajes desde el cliente al servidor
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Patrones y no setAllowedOrigins("*"): SockJS habilita credenciales y Spring 5.3 rechaza "*" con ellas
        // (IllegalArgumentException en /ws/gps/info -> HTTP 500), asi que ningun navegador conectaba los mapas.
        // El usuario se identifica por el token del CONNECT (GpsWebsocketSeguridad), no por cookie.
        // Endpoint para conexión WebSocket con SockJS fallback
        registry.addEndpoint("/ws/gps")
                .setAllowedOriginPatterns("*")
                .withSockJS();

        // Endpoint sin SockJS para clientes nativos
        registry.addEndpoint("/ws/gps")
                .setAllowedOriginPatterns("*");
    }
}
