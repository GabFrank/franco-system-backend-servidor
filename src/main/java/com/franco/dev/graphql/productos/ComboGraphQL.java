package com.franco.dev.graphql.productos;

import com.franco.dev.domain.productos.Combo;
import com.franco.dev.graphql.productos.input.ComboInput;
import com.franco.dev.repository.productos.ComboRepository;
import com.franco.dev.service.productos.ComboService;
import com.franco.dev.service.productos.PrecioSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/** Combos por codigo. Las escrituras y comboVentas exigen EDITAR PRODUCTOS (o ADMIN); las demas queries quedan abiertas. */
@Component
@AllArgsConstructor
public class ComboGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final ComboService service;
    private final PrecioSecurityService seg;

    public Optional<Combo> combo(Long id) {
        return service.findById(id);
    }

    public Page<Combo> combos(String texto, Boolean activo, Integer page, Integer size) {
        // query abierta: se acota page/size para no bajar toda la tabla de una vez
        int p = page != null && page >= 0 ? page : 0;
        int s = size != null ? Math.min(Math.max(size, 1), 100) : 15;
        return service.filtrar(texto, activo, p, s);
    }

    /** Ventas del combo por sucursal: totales de venta, solo para quien administra combos. */
    public List<ComboRepository.VentasPorSucursal> comboVentas(Long id, String inicio, String fin) {
        seg.requireAnyRole(PrecioSecurityService.EDITAR_PRODUCTOS);
        return service.ventas(id, inicio, fin);
    }

    public Combo saveCombo(ComboInput input) {
        seg.requireAnyRole(PrecioSecurityService.EDITAR_PRODUCTOS);
        return service.guardar(input, seg.currentUsuario());
    }

    public Boolean deleteCombo(Long id) {
        seg.requireAnyRole(PrecioSecurityService.EDITAR_PRODUCTOS);
        return service.borrar(id);
    }
}
