package com.franco.dev.graphql.operaciones.compras;

import com.franco.dev.domain.operaciones.PedidoItem;
import com.franco.dev.service.operaciones.compras.VariacionCostoService;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * Ítems del pedido: precio contra la última compra y vencimiento desde la tabla.
 *
 * Usado en: Desktop sí (gestión de compras, «Ítems del pedido») · Mobile no.
 */
@Component
public class VariacionCostoGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private VariacionCostoService service;

    @Autowired
    private PrecioSecurityService seg;

    /** Compara contra el costo de la última compra: sin rol de costo de compras, lista vacía (#731). */
    public List<VariacionCostoPedidoItem> variacionCostoPedidoItems(Long pedidoId) {
        if (!seg.puedeVerCostosCompras()) return Collections.emptyList();
        return service.variaciones(pedidoId);
    }

    public PedidoItem actualizarVencimientoPedidoItem(Long pedidoItemId, String vencimiento) {
        return service.actualizarVencimiento(pedidoItemId, vencimiento);
    }
}
