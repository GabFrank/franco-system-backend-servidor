package com.franco.dev.repository.productos;

import com.franco.dev.domain.productos.Combo;
import com.franco.dev.repository.HelperRepository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ComboRepository extends HelperRepository<Combo, Long> {

    default Class<Combo> getEntityClass() {
        return Combo.class;
    }

    @Query(value = "select c from Combo c " +
            "where (:texto is null or UPPER(c.descripcion) like %:texto% or UPPER(c.codigo) like %:texto%) " +
            "and (:activo is null or c.activo = :activo) order by c.descripcion",
            countQuery = "select count(c) from Combo c " +
                    "where (:texto is null or UPPER(c.descripcion) like %:texto% or UPPER(c.codigo) like %:texto%) " +
                    "and (:activo is null or c.activo = :activo)")
    Page<Combo> filtrar(@Param("texto") String texto, @Param("activo") Boolean activo, Pageable pageable);

    /** Otro combo con el mismo codigo (sin distinguir mayusculas). */
    @Query(value = "select exists(select 1 from productos.combo where upper(codigo) = :codigo " +
            "and (cast(:id as bigint) is null or id <> :id))", nativeQuery = true)
    boolean existeOtroConCodigo(@Param("codigo") String codigo, @Param("id") Long id);

    /** Codigo de algun producto, activo o no: el PDV busca primero el producto y taparia al combo. */
    @Query(value = "select exists(select 1 from productos.codigo where upper(codigo) = :codigo)", nativeQuery = true)
    boolean existeCodigoDeProducto(@Param("codigo") String codigo);

    @Query(value = "select exists(select 1 from operaciones.venta_item where combo_id = :id)", nativeQuery = true)
    boolean tieneVentas(@Param("id") Long id);

    /** Ventas de un combo por sucursal: ver ComboService.ventas. */
    interface VentasPorSucursal {
        Long getSucursalId();
        String getSucursal();
        Long getCombos();
        Long getTickets();
        Double getTotal();
    }

    // Combos de una venta = el mayor combo_cantidad entre sus lineas (es igual en todas; si el cajero
    // borro una linea, las otras lo conservan). Ventas CONCLUIDAS, items activos, fin exclusivo.
    @Query(value = "with por_venta as (" +
            "  select v.sucursal_id, v.id, coalesce(max(vi.combo_cantidad), 0) as combos, " +
            "         sum(vi.cantidad * vi.precio) as total " +
            "  from operaciones.venta v " +
            "  join operaciones.venta_item vi on vi.venta_id = v.id and vi.sucursal_id = v.sucursal_id " +
            "  where v.estado = 'CONCLUIDA' and v.creado_en >= :inicio and v.creado_en < :fin " +
            "    and vi.combo_id = :id and vi.activo is not false " +
            "  group by v.sucursal_id, v.id) " +
            "select pv.sucursal_id as sucursalId, s.nombre as sucursal, sum(pv.combos) as combos, " +
            "       count(*) as tickets, sum(pv.total) as total " +
            "from por_venta pv left join empresarial.sucursal s on s.id = pv.sucursal_id " +
            "group by pv.sucursal_id, s.nombre order by s.nombre", nativeQuery = true)
    List<VentasPorSucursal> ventasPorSucursal(@Param("id") Long id, @Param("inicio") LocalDateTime inicio,
                                              @Param("fin") LocalDateTime fin);
}
