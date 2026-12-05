package com.franco.dev.graphql.operaciones.resolver;

import com.franco.dev.domain.operaciones.DevolucionItem;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.kickstart.tools.GraphQLResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** El costo de lo devuelto solo lo ve quien tiene rol de costo (#731). */
@Component
public class DevolucionItemResolver implements GraphQLResolver<DevolucionItem> {

    @Autowired
    private PrecioSecurityService seg;

    public Double costoUnitario(DevolucionItem item) {
        return seg.puedeVerCostos() ? item.getCostoUnitario() : null;
    }
}
