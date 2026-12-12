package com.franco.dev.convenio;

import graphql.GraphQLException;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Lista blanca cerrada por defecto (#746). Corre antes que cualquier otro control de los resolvers:
 * <ul>
 *   <li>Sesión de empresa par + método sin {@link ConvenioPar}: «No autorizado» (y queda auditado).</li>
 *   <li>Método con {@link ConvenioPar} y sesión que no es de empresa par (un usuario): «No autorizado».</li>
 * </ul>
 */
@Aspect
@Component
@Order(0)
public class ConvenioParAspect {

    private final ConvenioAuditoria auditoria;

    public ConvenioParAspect(ConvenioAuditoria auditoria) {
        this.auditoria = auditoria;
    }

    @Before("(target(graphql.kickstart.tools.GraphQLQueryResolver) || target(graphql.kickstart.tools.GraphQLMutationResolver))"
            + " && within(com.franco.dev..*)")
    public void controlar(JoinPoint jp) {
        ConvenioParAuthentication par = ConvenioParAuthentication.actual();
        boolean permitido = ((MethodSignature) jp.getSignature()).getMethod().isAnnotationPresent(ConvenioPar.class);
        String operacion = jp.getSignature().getDeclaringType().getSimpleName() + "." + jp.getSignature().getName();
        if (par != null) {
            auditoria.registrar(par.getEmpresaParId(), par.getTokenId(), operacion, permitido,
                    permitido ? null : "fuera de la lista blanca", par.getIp());
            if (!permitido) throw new GraphQLException("No autorizado para la red de convenios: " + jp.getSignature().getName());
        } else if (permitido) {
            throw new GraphQLException("No autorizado: operación solo para empresas de la red de convenios.");
        }
    }
}
