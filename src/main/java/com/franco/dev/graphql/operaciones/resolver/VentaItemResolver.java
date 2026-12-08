package com.franco.dev.graphql.operaciones.resolver;

import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.domain.operaciones.VentaItem;
import com.franco.dev.domain.productos.Combo;
import com.franco.dev.domain.productos.enums.UnidadMedida;
import com.franco.dev.repository.productos.ComboRepository;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.operaciones.VentaService;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.kickstart.tools.GraphQLResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class VentaItemResolver implements GraphQLResolver<VentaItem> {

    @Autowired
    private VentaItemService ventaItemService;

    @Autowired
    private PrecioSecurityService seg;

    @Autowired
    private ComboRepository comboRepository;

    /** El combo con el que se cargo el item (lista de ventas agrupada); null si es suelto. */
    public Combo combo(VentaItem v) {
        return v.getComboId() == null ? null : comboRepository.findById(v.getComboId()).orElse(null);
    }

    /** Costo del producto al vender: solo con rol de costo (#731). */
    public Double precioCosto(VentaItem v) {
        return seg.puedeVerCostos() ? v.getPrecioCosto() : null;
    }

    public Double valorTotal(VentaItem v) {
        Integer cantidad = 1;
        if (v.getUnidadMedida() == UnidadMedida.CAJA) {
            cantidad = v.getProducto().getUnidadPorCaja();
        }
        if (v.getPrecio() != null && v.getCantidad() != null) {
            return (v.getPrecio() * v.getCantidad() * cantidad);
        } else {
            return 0.0;
        }
    }
}
