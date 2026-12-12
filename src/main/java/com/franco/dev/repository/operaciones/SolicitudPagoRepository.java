package com.franco.dev.repository.operaciones;

import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado;
import com.franco.dev.domain.operaciones.enums.TipoSolicitudPago;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import javax.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface SolicitudPagoRepository extends HelperRepository<SolicitudPago, Long>, JpaSpecificationExecutor<SolicitudPago> {
    default Class<SolicitudPago> getEntityClass() {
        return SolicitudPago.class;
    }

    /** Toma la solicitud con lock pesimista para el pago (serializa pagos parciales concurrentes). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SolicitudPago s where s.id = :id")
    Optional<SolicitudPago> lockById(@Param("id") Long id);

    /**
     * Solo el tipo, sin cargar la entidad: una lectura previa dejaria la solicitud en el contexto de persistencia y
     * {@link #lockById} devolveria esa instancia sin refrescar (saldo viejo ante pagos concurrentes).
     */
    @Query("select s.tipo from SolicitudPago s where s.id = :id")
    Optional<TipoSolicitudPago> findTipoById(@Param("id") Long id);

    /** Números de las solicitudes de la lista que son de alguno de esos tipos, sin cargarlas. */
    @Query("select s.numeroSolicitud from SolicitudPago s where s.id in :ids and s.tipo in :tipos")
    List<String> findNumerosByIdInAndTipoIn(@Param("ids") java.util.Collection<Long> ids,
                                            @Param("tipos") java.util.Collection<TipoSolicitudPago> tipos);

    /** Números de las solicitudes de la lista con ese tipo y estado, sin cargarlas (mismo motivo que findTipoById). */
    @Query("select s.numeroSolicitud from SolicitudPago s where s.id in :ids and s.tipo = :tipo and s.estado = :estado")
    List<String> findNumerosByIdInAndTipoAndEstado(@Param("ids") java.util.Collection<Long> ids,
                                                   @Param("tipo") TipoSolicitudPago tipo,
                                                   @Param("estado") SolicitudPagoEstado estado);

    java.util.List<SolicitudPago> findByEstadoIn(java.util.List<com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado> estados);

    /**
     * Solicitudes pagables asignadas a alguna de estas cajas. {@code compras} elige entre las de compra
     * (incluye las viejas sin tipo) y las de gasto; las de RRHH nunca entran. {@code cajaIds} no puede
     * venir vacía: sin cajas el servicio no consulta.
     */
    @Query("select s from SolicitudPago s where s.estado in :estados and s.cajaVirtualAsignadaId in :cajaIds "
            + "and ((:compras = true and (s.tipo is null or s.tipo = com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.COMPRA)) "
            + " or (:compras = false and s.tipo = com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO)) "
            + "order by s.id")
    java.util.List<SolicitudPago> findAsignadasACajas(
            @Param("estados") java.util.List<com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado> estados,
            @Param("cajaIds") java.util.List<Long> cajaIds, @Param("compras") boolean compras);

    /** Las solicitudes de un tipo que cargó un usuario: los gastos pagables del rol acotado de tesorería. */
    java.util.List<SolicitudPago> findByEstadoInAndTipoAndUsuario_Id(
            java.util.List<com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado> estados,
            com.franco.dev.domain.operaciones.enums.TipoSolicitudPago tipo, Long usuarioId);

    public List<SolicitudPago> findByUsuarioId(Long id);
    
    // public SolicitudPago findByTipoAndReferenciaId(TipoSolicitudPago tipo, Long referenciaId);
    
    public List<SolicitudPago> findByPagoId(Long pagoId);
    
    // Methods for solicitud pago functionality
    public List<SolicitudPago> findByEstado(SolicitudPagoEstado estado);
    
    public List<SolicitudPago> findByProveedorId(Long proveedorId);
    
    @Query("SELECT DISTINCT sp FROM SolicitudPago sp " +
           "JOIN sp.notasRecepcion spnr " +
           "JOIN spnr.notaRecepcion nr " +
           "WHERE nr.pedido.id = :pedidoId " +
           "ORDER BY sp.fechaSolicitud DESC, sp.id DESC")
    public List<SolicitudPago> findByPedidoId(@Param("pedidoId") Long pedidoId);
    
    @Query("SELECT DISTINCT sp FROM SolicitudPago sp " +
           "JOIN sp.notasRecepcion spnr " +
           "JOIN spnr.notaRecepcion nr " +
           "WHERE nr.pedido.id = :pedidoId " +
           "ORDER BY sp.fechaSolicitud DESC, sp.id DESC")
    public Page<SolicitudPago> findByPedidoIdPaginated(@Param("pedidoId") Long pedidoId, Pageable pageable);
    
    @Query("SELECT sp FROM SolicitudPago sp " +
           "WHERE sp.proveedor.id = :proveedorId " +
           "AND sp.estado = :estado " +
           "ORDER BY sp.fechaSolicitud DESC, sp.id DESC")
    public Page<SolicitudPago> findByProveedorIdAndEstado(@Param("proveedorId") Long proveedorId, 
                                                          @Param("estado") SolicitudPagoEstado estado, 
                                                          Pageable pageable);

    /**
     * Find SolicitudPago by ID with usuario and persona eagerly loaded for report printing.
     * Usado en: impresion PDF solicitud pago (evita LazyInitializationException en usuario)
     */
    @Query("SELECT DISTINCT sp FROM SolicitudPago sp " +
           "LEFT JOIN FETCH sp.usuario u " +
           "LEFT JOIN FETCH u.persona " +
           "LEFT JOIN FETCH sp.proveedor p " +
           "LEFT JOIN FETCH p.persona " +
           "LEFT JOIN FETCH sp.moneda " +
           "LEFT JOIN FETCH sp.formaPago " +
           "WHERE sp.id = :id")
    public java.util.Optional<SolicitudPago> findByIdWithUsuarioAndMoneda(@Param("id") Long id);

    // Using basic query for simple filters
    // Page<SolicitudPago> findByReferenciaIdAndTipoAndEstadoAndCreadoEnBetween(
    //         Long referenciaId, 
    //         TipoSolicitudPago tipo, 
    //         SolicitudPagoEstado estado, 
    //         LocalDateTime fechaInicio,
    //         LocalDateTime fechaFin,
    //         Pageable pageable);

    /**
     * Próximo número de solicitud ({@code SP-…}), de la secuencia. Declara transacción de <b>escritura</b>:
     * los métodos de consulta de un repositorio son de solo lectura por defecto, y nextval escribe. Hoy
     * todos los que llegan acá ya vienen dentro de una transacción de escritura; esto lo deja explícito.
     */
    @org.springframework.transaction.annotation.Transactional
    @Query(value = "SELECT nextval('operaciones.solicitud_pago_numero_seq')", nativeQuery = true)
    Long siguienteNumero();
}
