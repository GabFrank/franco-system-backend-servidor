package com.franco.dev.service.productos;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.utils.CacheDeRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * El stock de la sucursal COMPRAS solo lo ve quien tiene VER STOCK COMPRAS (o ADMIN) (#729).
 *
 * Se aplica en los resolvers GraphQL, nunca en los servicios: las validaciones del propio central
 * (lotes, devoluciones, inventario, transferencias) leen el stock real por los servicios y no
 * deben cambiar según quién esté logueado. COMPRAS se reconoce por nombre, igual que en el resto
 * del repo ({@link CostosPorProductoService#SUCURSAL_COMPRAS}).
 */
@Service
public class StockComprasVisibilidad {

    public static final String NOMBRE_COMPRAS = CostosPorProductoService.SUCURSAL_COMPRAS;

    @Autowired
    private PrecioSecurityService seg;

    @Autowired
    private SucursalService sucursalService;

    /** true si la sesión NO puede ver el stock de COMPRAS. */
    public boolean ocultaCompras() {
        return !seg.puedeVerStockCompras();
    }

    /** true si la sucursal es COMPRAS y la sesión no la puede ver. */
    public boolean ocultar(Long sucursalId) {
        return sucursalId != null && ocultaCompras() && idsCompras().contains(sucursalId);
    }

    /** Ids de las sucursales llamadas COMPRAS, una vez por request. */
    public Set<Long> idsCompras() {
        return CacheDeRequest.obtener(StockComprasVisibilidad.class.getName() + ".ids", () -> {
            Set<Long> ids = new HashSet<>();
            for (Sucursal s : sucursalService.findAll2()) {
                if (s.getNombre() != null && NOMBRE_COMPRAS.equalsIgnoreCase(s.getNombre().trim())) {
                    ids.add(s.getId());
                }
            }
            return Collections.unmodifiableSet(ids);
        });
    }
}
