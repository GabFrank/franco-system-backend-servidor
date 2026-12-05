package com.franco.dev.graphql.operaciones.resolver;

import com.franco.dev.domain.operaciones.NotaCreditoDevolucionItem;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.kickstart.tools.GraphQLResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Cada línea de la nota va a costo medio: sin rol de costo, ni el costo ni el total de la línea
 * (que lo deja deducir) (#731). El monto de la nota sigue visible: es plata del proveedor.
 */
@Component
public class NotaCreditoDevolucionItemResolver implements GraphQLResolver<NotaCreditoDevolucionItem> {

    @Autowired
    private PrecioSecurityService seg;

    public Double costoUnitario(NotaCreditoDevolucionItem item) {
        return seg.puedeVerCostos() ? item.getCostoUnitario() : null;
    }

    public Double total(NotaCreditoDevolucionItem item) {
        return seg.puedeVerCostos() ? item.getTotal() : null;
    }
}
