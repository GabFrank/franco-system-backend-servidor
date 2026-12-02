package com.franco.dev.graphql.productos.resolver;

import com.franco.dev.service.productos.PrecioClienteService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;

import com.franco.dev.domain.productos.Codigo;
import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.service.productos.PrecioPorSucursalService;
import com.franco.dev.service.productos.ProductoService;
import graphql.kickstart.tools.GraphQLResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class PrecioPorSucursalResolver implements GraphQLResolver<PrecioPorSucursal> {

    @Autowired
    private PrecioPorSucursalService precioPorSucursalService;

//    public List<PrecioPorSucursal> precioPorSucursalPorProductoId(PrecioPorSucursal c){
//
//        return precioPorSucursalService.find(c.getId());
//    }

    @Autowired
    private PrecioClienteService precioClienteService;

    /** Reservado para ciertos clientes (productos.precio_cliente): la filial solo lo cobra por convenio o factura a ellos. */
    public Boolean reservado(PrecioPorSucursal p) {
        return p != null && p.getId() != null && precioClienteService.snapshot().containsKey(p.getId());
    }

    public List<Long> clientesReservadosIds(PrecioPorSucursal p) {
        if (p == null || p.getId() == null) return Collections.emptyList();
        Set<Long> clientes = precioClienteService.snapshot().get(p.getId());
        return clientes != null ? new ArrayList<>(clientes) : Collections.emptyList();
    }

}
