package com.franco.dev.service.utils;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.function.Supplier;

/**
 * Un valor calculado una sola vez por request HTTP. Sirve para los chequeos de rol que corren en
 * resolvers de campo ({@code Producto.costo}, {@code Producto.existenciaTotal}): una lista de 100
 * productos no debe leer los roles 100 veces. Mismo patrón que {@code TesoreriaSecurityService}.
 *
 * Sin request (un test, un hilo propio) se calcula cada vez. Un null no se guarda.
 */
public final class CacheDeRequest {

    private CacheDeRequest() {
    }

    @SuppressWarnings("unchecked")
    public static <T> T obtener(String clave, Supplier<T> calcular) {
        RequestAttributes req = RequestContextHolder.getRequestAttributes();
        if (req == null) return calcular.get();
        try {
            Object v = req.getAttribute(clave, RequestAttributes.SCOPE_REQUEST);
            if (v == null) {
                v = calcular.get();
                if (v != null) req.setAttribute(clave, v, RequestAttributes.SCOPE_REQUEST);
            }
            return (T) v;
        } catch (IllegalStateException e) {
            return calcular.get(); // request ya terminado (atributos heredados por otro hilo): sin caché
        }
    }
}
