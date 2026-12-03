package com.franco.dev.security;

import com.franco.dev.security.model.JwtUserDetails;
import graphql.kickstart.execution.subscriptions.SubscriptionSession;
import graphql.kickstart.execution.subscriptions.apollo.ApolloSubscriptionConnectionListener;
import graphql.kickstart.execution.subscriptions.apollo.OperationMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Map;

/**
 * Usuario del websocket {@code /subscriptions} (issue #177). El navegador no puede mandar headers en un websocket,
 * asi que la ruta es publica y el token llega en el {@code connection_init} ({@code {"Authorization": "Token …"}}).
 *
 * <ul>
 *   <li>{@code onConnect} valida el token y guarda la autenticacion en la sesion.</li>
 *   <li>{@code onStart} la pone en el {@code SecurityContext} justo antes de ejecutar la operacion (kickstart la
 *       ejecuta en el mismo hilo). La pisa <b>siempre</b>, con el usuario o vacia: el hilo de Tomcat atiende otras
 *       sesiones y no hay un gancho «despues», asi que una sesion sin usuario no hereda la de la anterior.</li>
 * </ul>
 *
 * {@code seguridad.websocket.modo}: {@code LOG} (por defecto) deja conectar sin token y lo loguea, para ver quien
 * falta actualizar; {@code EXIGIR} no da el ack sin un token valido y cierra la conexion si igual pide una
 * operacion (el cliente se reconecta solo). Las queries y mutations por el websocket ya exigian login por
 * {@link SecurityGraphQLAspect}; lo que este listener cierra son las subscriptions.
 */
@Component
public class WebsocketSeguridadListener implements ApolloSubscriptionConnectionListener {

    private static final Logger log = LoggerFactory.getLogger(WebsocketSeguridadListener.class);
    static final String AUTENTICACION = WebsocketSeguridadListener.class.getName() + ".autenticacion";
    private static final String PREFIJO = "Token ";

    private final JwtValidator validator;
    private final boolean exigir;

    public WebsocketSeguridadListener(JwtValidator validator,
                                      @Value("${seguridad.websocket.modo:LOG}") String modo) {
        this.validator = validator;
        this.exigir = "EXIGIR".equalsIgnoreCase(modo == null ? "" : modo.trim());
    }

    @Override
    public void onConnect(SubscriptionSession session, OperationMessage message) {
        String token = token(message != null ? message.getPayload() : null);
        JwtUser usuario = token != null ? validator.validate(token) : null;
        if (usuario != null) {
            session.getUserProperties().put(AUTENTICACION, autenticacion(usuario, token));
            return;
        }
        session.getUserProperties().remove(AUTENTICACION);
        String motivo = token == null ? "sin token" : "token invalido";
        if (exigir) {
            log.warn("Websocket {} rechazado: {}", session.getId(), motivo);
            throw new IllegalStateException("No autorizado: inicie sesión para recibir avisos del servidor.");
        }
        log.info("Websocket {} sin usuario ({}): se deja conectar (seguridad.websocket.modo=LOG)", session.getId(), motivo);
    }

    @Override
    public void onStart(SubscriptionSession session, OperationMessage message) {
        Object a = session.getUserProperties().get(AUTENTICACION);
        if (a instanceof Authentication) {
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication((Authentication) a);
            SecurityContextHolder.setContext(ctx);
            return;
        }
        SecurityContextHolder.clearContext();
        if (exigir) {
            // Sale del start sin ejecutar; GraphQLWebsocketServlet cierra la conexion y el cliente se reconecta.
            throw new IllegalStateException("No autorizado: websocket sin usuario.");
        }
    }

    private static String token(Object payload) {
        if (!(payload instanceof Map)) return null;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) payload).entrySet()) {
            if (e.getKey() != null && "authorization".equalsIgnoreCase(e.getKey().toString())
                    && e.getValue() instanceof String) {
                String v = ((String) e.getValue()).trim();
                return v.startsWith(PREFIJO) && v.length() > PREFIJO.length() ? v.substring(PREFIJO.length()).trim() : null;
            }
        }
        return null;
    }

    /** La misma autenticacion que arma el filtro HTTP: el nombre es el nickname, sin autoridades. */
    private static Authentication autenticacion(JwtUser usuario, String token) {
        JwtUserDetails detalle = new JwtUserDetails(usuario.getNickname(), null, token, Collections.emptyList());
        return new UsernamePasswordAuthenticationToken(detalle, null, detalle.getAuthorities());
    }
}
