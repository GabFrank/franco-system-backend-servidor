package com.franco.dev.graphql.productos;

import com.franco.dev.domain.productos.PrecioCliente;
import com.franco.dev.service.productos.PrecioClienteService;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Precios reservados para clientes (SPEC-PRECIO-RESERVADO-CLIENTE.md). Las escrituras exigen CREAR
 * PRECIOS o EDITAR PRECIOS; la query queda abierta, como el resto de productos.
 */
@Component
@AllArgsConstructor
public class PrecioClienteGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final PrecioClienteService service;
    private final PrecioSecurityService seg;

    public List<PrecioCliente> clientesDePrecio(Long precioId) {
        return service.clientesDePrecio(precioId);
    }

    public List<PrecioCliente> reservarPrecioParaClientes(Long precioId, List<Long> clienteIds) {
        seg.requireGestionar();
        return service.reservar(precioId, clienteIds, seg.currentUsuario());
    }

    public PrecioCliente quitarClienteDePrecio(Long id) {
        seg.requireGestionar();
        return service.quitar(id);
    }
}
