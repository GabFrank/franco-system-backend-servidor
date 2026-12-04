package com.franco.dev.repository.productos;

import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface PrecioPorSucursalRepository extends HelperRepository<PrecioPorSucursal, Long> {

    default Class<PrecioPorSucursal> getEntityClass() {
        return PrecioPorSucursal.class;
    }

    public List<PrecioPorSucursal> findByPresentacionId(Long id);

    public List<PrecioPorSucursal> findBySucursalId(Long id);

    @Query(value = "select c.* from productos.presentacion p " +
            "            left outer join productos.precio_por_sucursal c on c.presentacion_id = p.id " +
            "            where c.principal = true and p.id = ?1 limit 1", nativeQuery = true)
    public PrecioPorSucursal findPrincipalByPresentacionId(Long id);

    /** Los principales de la presentacion (mas de uno solo en datos viejos sin corregir, #719). */
    List<PrecioPorSucursal> findByPresentacionIdAndPrincipalTrue(Long presentacionId);

    /**
     * Bloquea la fila de la presentacion hasta el fin de la transaccion: serializa a dos usuarios que
     * marcan el principal de la misma presentacion a la vez (#719). Solo dentro de una transaccion.
     */
    @Query(value = "select id from productos.presentacion where id = ?1 for update", nativeQuery = true)
    Long bloquearPresentacion(Long presentacionId);

    PrecioPorSucursal findBySucursalIdAndPresentacionId(Long sucId, Long preId);

    PrecioPorSucursal findBySucursalIdAndPresentacionIdAndTipoPrecioId(Long sucursalId, Long presentacionId,
            Long tipoPrecioId);

    /** Los precios activos con moneda propia (moneda_id no nulo, V260.5). */
    @Query("select p from PrecioPorSucursal p join fetch p.moneda where p.moneda is not null and (p.activo is null or p.activo = true)")
    List<PrecioPorSucursal> findConMoneda();
}
