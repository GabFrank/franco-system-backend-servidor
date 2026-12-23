package com.franco.dev.repository.financiero;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.Gasto;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.repository.query.Param;

public interface GastoRepository extends HelperRepository<Gasto, EmbebedPrimaryKey> {

        default Class<Gasto> getEntityClass() {
                return Gasto.class;
        }

        @Query(value = "SELECT max(g.id) FROM financiero.gasto g WHERE g.sucursal_id = CAST(:sucursalId AS bigint)", nativeQuery = true)
        Long findMaxId(@Param("sucursalId") Long sucursalId);

        public List<Gasto> findBySucursalIdAndCreadoEnBetween(Long id, LocalDateTime inicio, LocalDateTime fin);

        public List<Gasto> findByCajaIdAndSucursalId(Long id, Long sucId);

        @Query("select r from Gasto r " +
                        "left join r.caja ca " +
                        "left join r.responsable res " +
                        "where " +
                        "(r.id = :id or :id is null) and " +
                        "(ca.id = :cajaId or :cajaId is null) and " +
                        "(r.sucursalId = :sucId or :sucId is null) and " +
                        "(res.id = :responsableId or :responsableId is null) and " +
                        "(r.observacion like :descripcion or :descripcion is null) " +
                        "order by r.id desc, r.sucursalId desc")
        List<Gasto> findByAll(@Param("id") Long id, @Param("cajaId") Long cajaId, @Param("sucId") Long sucId,
                        @Param("responsableId") Long responsableId, @Param("descripcion") String descripcion,
                        Pageable pageable);

        @Query("select r from Gasto r " +
                        "left join r.caja ca " +
                        "left join r.responsable res " +
                        "where " +
                        "(r.id = :id or :id is null) and " +
                        "(ca.id = :cajaId or :cajaId is null) and " +
                        "(r.sucursalId = :sucId or :sucId is null) and " +
                        "(res.id = :responsableId or :responsableId is null) and " +
                        "(r.observacion like :descripcion or :descripcion is null) " +
                        "order by r.id desc, r.sucursalId desc")
        Page<Gasto> findByAllPage(@Param("id") Long id, @Param("cajaId") Long cajaId, @Param("sucId") Long sucId,
                        @Param("responsableId") Long responsableId, @Param("descripcion") String descripcion,
                        Pageable pageable);

        @Query(value = "SELECT " +
                        "COALESCE(tg.descripcion, 'Sin Categoría'), " +
                        GastoEnGsSql.TOTAL + ", COUNT(g.id) " +
                        "FROM financiero.gasto g " +
                        "LEFT JOIN financiero.tipo_gasto tg ON g.tipo_gasto_id = tg.id " +
                        GastoEnGsSql.COTIZACIONES +
                        "WHERE g.creado_en BETWEEN :inicio AND :fin " +
                        "AND g.sucursal_id = :sucId " +
                        "AND g.activo = true " +
                        "AND (g.cancelado IS NOT TRUE) " +
                        "GROUP BY tg.descripcion " +
                        "ORDER BY 2 DESC", nativeQuery = true)
        List<Object[]> gastosPorCategoria(
                        @Param("inicio") LocalDateTime inicio,
                        @Param("fin") LocalDateTime fin, @Param("sucId") Long sucId);

        @Query(value = "SELECT " +
                        "COALESCE(tg.descripcion, 'Sin Categoría'), " +
                        GastoEnGsSql.TOTAL + ", COUNT(g.id) " +
                        "FROM financiero.gasto g " +
                        "LEFT JOIN financiero.tipo_gasto tg ON g.tipo_gasto_id = tg.id " +
                        GastoEnGsSql.COTIZACIONES +
                        "WHERE g.creado_en BETWEEN :inicio AND :fin " +
                        "AND g.activo = true " +
                        "AND (g.cancelado IS NOT TRUE) " +
                        "GROUP BY tg.descripcion " +
                        "ORDER BY 2 DESC", nativeQuery = true)
        List<Object[]> gastosPorCategoriaSinSucursal(
                        @Param("inicio") LocalDateTime inicio,
                        @Param("fin") LocalDateTime fin);

        @Query(value = "SELECT CAST(extract(month from g.creado_en) as integer), " + GastoEnGsSql.TOTAL + ", COUNT(g.id) "
                        +
                        "FROM financiero.gasto g " +
                        GastoEnGsSql.COTIZACIONES +
                        "WHERE g.creado_en BETWEEN :inicio AND :fin " +
                        "AND g.sucursal_id = :sucId " +
                        "AND g.activo = true " +
                        "AND (g.cancelado IS NOT TRUE) " +
                        "GROUP BY extract(month from g.creado_en) " +
                        "ORDER BY extract(month from g.creado_en)", nativeQuery = true)
        List<Object[]> gastosPorMes(@Param("inicio") LocalDateTime inicio,
                        @Param("fin") LocalDateTime fin, @Param("sucId") Long sucId);

        @Query(value = "SELECT CAST(extract(month from g.creado_en) as integer), " + GastoEnGsSql.TOTAL + ", COUNT(g.id) "
                        +
                        "FROM financiero.gasto g " +
                        GastoEnGsSql.COTIZACIONES +
                        "WHERE g.creado_en BETWEEN :inicio AND :fin " +
                        "AND g.activo = true " +
                        "AND (g.cancelado IS NOT TRUE) " +
                        "GROUP BY extract(month from g.creado_en) " +
                        "ORDER BY extract(month from g.creado_en)", nativeQuery = true)
        List<Object[]> gastosPorMesSinSucursal(@Param("inicio") LocalDateTime inicio,
                        @Param("fin") LocalDateTime fin);

        /** En otra moneda (#807): [categoria, total, cantidad, gastos sin cotizacion]. */
        @Query(value = GastoEnMonedaSql.TOTALES + "COALESCE(tg.descripcion, 'Sin Categoría')" + GastoEnMonedaSql.GASTOS +
                        "ORDER BY 2 DESC", nativeQuery = true)
        List<Object[]> gastosPorCategoriaEnMoneda(@Param("salidaId") Long salidaId,
                        @Param("inicio") LocalDateTime inicio, @Param("fin") LocalDateTime fin,
                        @Param("filtrarSucursal") Boolean filtrarSucursal, @Param("sucId") Long sucId);

        /** En otra moneda (#807): [mes, total, cantidad, gastos sin cotizacion]. */
        @Query(value = GastoEnMonedaSql.TOTALES + "CAST(extract(month from g.creado_en) as integer)" +
                        GastoEnMonedaSql.GASTOS + "ORDER BY 1", nativeQuery = true)
        List<Object[]> gastosPorMesEnMoneda(@Param("salidaId") Long salidaId,
                        @Param("inicio") LocalDateTime inicio, @Param("fin") LocalDateTime fin,
                        @Param("filtrarSucursal") Boolean filtrarSucursal, @Param("sucId") Long sucId);

        public Gasto findByIdAndSucursalId(Long id, Long sucId);

        /** Toma el gasto con lock para cancelarlo o habilitarlo: dos pedidos a la vez se serializan. */
        @org.springframework.data.jpa.repository.Lock(javax.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select g from Gasto g where g.id = :id and g.sucursalId = :sucId")
        java.util.Optional<Gasto> lockByIdAndSucursalId(@Param("id") Long id, @Param("sucId") Long sucId);

        /** [cancelado, solicitudPagoId] de la base; el lock devuelve la instancia ya cargada, sin refrescar. */
        @Query("select g.cancelado, g.solicitudPagoId from Gasto g where g.id = :id and g.sucursalId = :sucId")
        List<Object[]> findCanceladoYSolicitud(@Param("id") Long id, @Param("sucId") Long sucId);

        /** Cambia solo el flag: guardar la entidad reescribiría la fila entera con lo ya cargado. */
        @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
        @Query("update Gasto g set g.cancelado = :cancelado where g.id = :id and g.sucursalId = :sucId")
        int marcarCancelado(@Param("id") Long id, @Param("sucId") Long sucId, @Param("cancelado") boolean cancelado);

        Gasto findFirstByPreGastoIdAndPreGastoSucursalIdOrderByCreadoEnDescIdDesc(Long preGastoId,
                        Long preGastoSucursalId);

        /**
         * Gasto de tesoreria materializado a partir de una solicitud de pago de tipo GASTO
         * (pagada desde la caja mayor). Hay a lo sumo uno: lo garantiza el indice unico
         * uk_gasto_solicitud_pago.
         */
        Gasto findFirstBySolicitudPagoId(Long solicitudPagoId);
}