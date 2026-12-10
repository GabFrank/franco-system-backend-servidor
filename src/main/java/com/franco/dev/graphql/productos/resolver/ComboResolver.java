package com.franco.dev.graphql.productos.resolver;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.productos.Combo;
import com.franco.dev.domain.productos.ComboItem;
import com.franco.dev.service.productos.ComboService;
import graphql.kickstart.tools.GraphQLResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@AllArgsConstructor
public class ComboResolver implements GraphQLResolver<Combo> {

    private final ComboService service;

    public List<ComboItem> comboItens(Combo c) {
        return service.items(c.getId());
    }

    public List<Sucursal> sucursales(Combo c) {
        return service.sucursales(c.getId());
    }
}
