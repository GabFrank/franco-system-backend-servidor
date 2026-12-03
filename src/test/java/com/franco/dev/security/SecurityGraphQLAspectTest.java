package com.franco.dev.security;

import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import graphql.kickstart.tools.GraphQLSubscriptionResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * El control de login del aspecto (issue #177). Hasta ahora solo cubria los beans que implementan
 * GraphQLQueryResolver: una clase con solo mutations quedaba sin control de login, y por el websocket
 * /subscriptions (que no pide token) se podia ejecutar sin sesion.
 */
class SecurityGraphQLAspectTest {

    public static class SoloMutation implements GraphQLMutationResolver {
        public String hacer() { return "ok"; }
        @Unsecured
        public String libre() { return "ok"; }
    }

    public static class QueryYMutation implements GraphQLQueryResolver, GraphQLMutationResolver {
        public String hacer() { return "ok"; }
    }

    public static class SoloSubscription implements GraphQLSubscriptionResolver {
        public String escuchar() { return "ok"; }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(T target) {
        AspectJProxyFactory f = new AspectJProxyFactory(target);
        f.setProxyTargetClass(true);
        f.addAspect(new SecurityGraphQLAspect());
        return (T) f.getProxy();
    }

    private static void conSesion() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("juan", null, Collections.emptyList()));
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sinSesion_mutationResolver_lanzaGraphQLException() {
        SoloMutation r = proxy(new SoloMutation());
        GraphQLException e = assertThrows(GraphQLException.class, r::hacer);
        assertEquals("Sorry, you should log in first to do that!", e.getMessage());
    }

    @Test
    void conSesion_mutationResolver_pasa() {
        conSesion();
        SoloMutation r = proxy(new SoloMutation());
        assertEquals("ok", r.hacer());
    }

    @Test
    void unsecured_sinSesion_pasa() {
        SoloMutation r = proxy(new SoloMutation());
        assertEquals("ok", r.libre());
    }

    @Test
    void sinSesion_queryResolver_sigueRechazando() {
        QueryYMutation r = proxy(new QueryYMutation());
        assertThrows(GraphQLException.class, r::hacer);
    }

    @Test
    void subscriptionResolver_noSeIntercepta() {
        SoloSubscription r = proxy(new SoloSubscription());
        assertDoesNotThrow(r::escuchar);
    }
}
