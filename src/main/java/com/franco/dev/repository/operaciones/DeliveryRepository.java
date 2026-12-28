package com.franco.dev.repository.operaciones;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.operaciones.Delivery;
import com.franco.dev.domain.operaciones.Pedido;
import com.franco.dev.domain.operaciones.enums.DeliveryEstado;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface DeliveryRepository extends HelperRepository<Delivery, EmbebedPrimaryKey> {
    default Class<Delivery> getEntityClass() {
        return Delivery.class;
    }

    public List<Delivery> findByEstado(DeliveryEstado estado);

    @Query(value = "select * from operaciones.delivery d " +
            "where cast(d.estado as text) = 'ABIERTO' or cast(d.estado as text) = 'EN_CAMINO'", nativeQuery = true)
    public List<Delivery> findActivos();

    @Query(value = "select * from operaciones.delivery d " +
            "where cast(d.estado as text) != 'ABIERTO' and cast(d.estado as text) != 'EN_CAMINO' limit 10", nativeQuery = true)
    public List<Delivery> findUltimos10();

    Delivery findByIdAndSucursalId(Long id, Long sucId);

    /**
     * Total facturado en delivery por sucursal (gráfico "Ventas con Delivery").
     * Suma el valor del precio de delivery de los deliveries CONCLUIDOS en el rango.
     * Devuelve: [sucursalId, nombreSucursal, totalGs, cantidadDeliveries].
     */
    @Query(value = "SELECT d.sucursal_id, s.nombre, COALESCE(SUM(pd.valor), 0), COUNT(DISTINCT d.id) " +
            "FROM operaciones.delivery d " +
            "JOIN operaciones.precio_delivery pd ON d.precio_delivery_id = pd.id " +
            "JOIN empresarial.sucursal s ON s.id = d.sucursal_id " +
            "WHERE cast(d.estado as text) = 'CONCLUIDO' " +
            "AND d.creado_en BETWEEN :startDate AND :endDate " +
            "GROUP BY d.sucursal_id, s.nombre " +
            "ORDER BY COALESCE(SUM(pd.valor), 0) DESC", nativeQuery = true)
    List<Object[]> findTotalDeliveryPorSucursal(
            @org.springframework.data.repository.query.Param("startDate") java.time.LocalDateTime startDate,
            @org.springframework.data.repository.query.Param("endDate") java.time.LocalDateTime endDate);

    /**
     * Lo mismo en otra moneda que la de la empresa (#807). El precio del delivery está en guaraníes: va a la
     * cotización de su venta si se vendió en la moneda de salida y, si no, a la del comercio vigente al crear
     * el delivery. venta.delivery_id no tiene índice, por eso las ventas se acotan por fecha (nacen con el
     * delivery; el margen es de sobra).
     * Devuelve: [sucursalId, nombreSucursal, total, cantidadDeliveries, deliveries sin cotización].
     */
    @Query(value = LucroEnMonedaSql.COTIZ +
            ", ventas AS ( " +
            "  SELECT v.delivery_id, v.sucursal_id, MAX(v.cotizacion) AS cotizacion FROM operaciones.venta v " +
            "  WHERE v.delivery_id IS NOT NULL AND v.estado = 'CONCLUIDA' " +
            "  AND v.moneda_id = :salidaId AND v.cotizacion > 0 " +
            "  AND v.creado_en BETWEEN CAST(:startDate AS timestamp) - INTERVAL '7 days' " +
            "    AND CAST(:endDate AS timestamp) + INTERVAL '7 days' " +
            "  GROUP BY v.delivery_id, v.sucursal_id " +
            "), deliveries AS ( " +
            "  SELECT d.id, d.sucursal_id, pd.valor, COALESCE(v.cotizacion, k.valor) AS cotiz " +
            "  FROM operaciones.delivery d " +
            "  JOIN operaciones.precio_delivery pd ON d.precio_delivery_id = pd.id " +
            "  LEFT JOIN ventas v ON v.delivery_id = d.id AND v.sucursal_id = d.sucursal_id " +
            "  LEFT JOIN cotiz k ON d.creado_en >= k.desde AND (k.hasta IS NULL OR d.creado_en < k.hasta) " +
            "  WHERE cast(d.estado as text) = 'CONCLUIDO' " +
            "  AND d.creado_en BETWEEN :startDate AND :endDate " +
            ") " +
            "SELECT d.sucursal_id, s.nombre, COALESCE(SUM(d.valor / d.cotiz), 0) AS total, " +
            "COUNT(DISTINCT d.id) AS cantidad, COUNT(*) FILTER (WHERE d.cotiz IS NULL) AS sin_cotizacion " +
            "FROM deliveries d " +
            "JOIN empresarial.sucursal s ON s.id = d.sucursal_id " +
            "GROUP BY d.sucursal_id, s.nombre " +
            "ORDER BY total DESC", nativeQuery = true)
    List<Object[]> totalDeliveryPorSucursalEnMoneda(
            @org.springframework.data.repository.query.Param("salidaId") Long salidaId,
            @org.springframework.data.repository.query.Param("startDate") java.time.LocalDateTime startDate,
            @org.springframework.data.repository.query.Param("endDate") java.time.LocalDateTime endDate);

//    @Query("select p from Delivery p left outer join p.proveedor as pro left outer join pro.persona as per where LOWER(per.nombre) like %?1%")
//    public List<Delivery> findByProveedor(String texto);

    //@Query("select p from Producto p where CAST(id as text) like %?1% or LOWER(p.descripcion) like %?1% or LOWER(p.descripcionFactura) like %?1%")
    //public List<Producto> findbyAll(String texto);
}