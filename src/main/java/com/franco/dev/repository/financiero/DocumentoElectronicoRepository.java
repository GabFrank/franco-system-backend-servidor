package com.franco.dev.repository.financiero;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.enums.EstadoDE;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface DocumentoElectronicoRepository extends HelperRepository<DocumentoElectronico, EmbebedPrimaryKey> {

    default Class<DocumentoElectronico> getEntityClass() {
        return DocumentoElectronico.class;
    }

    List<DocumentoElectronico> findAllByOrderByIdAsc(Pageable pageable);

    Optional<DocumentoElectronico> findByCdc(String cdc);
    
    @Query("SELECT d FROM DocumentoElectronico d " +
           "LEFT JOIN d.facturaLegal f " +
           "WHERE f.id = :facturaLegalId AND d.sucursalId = :sucursalId")
    Optional<DocumentoElectronico> findByFacturaLegalId(@Param("facturaLegalId") Long facturaLegalId, @Param("sucursalId") Long sucursalId);

    List<DocumentoElectronico> findByEstado(EstadoDE estado);

    /**
     * Siguiente id de la secuencia. Desde V226.1 el central genera impares y cada filial pares, asi
     * que este nextval es tambien lo que mantiene separados los dos espacios de ids.
     */
    @Query(value = "SELECT nextval('financiero.documento_electronico_id_seq')", nativeQuery = true)
    Long siguienteId();

    /**
     * Pasa a PENDIENTE un DE que sigue RECHAZADO y devuelve cuantas filas cambio (0 o 1): solo un reenvio
     * a la vez lo consigue. Un SELECT ... FOR UPDATE no alcanza: con open-in-view devuelve la entidad ya
     * cargada en el request, con el estado de antes de esperar el lock.
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = "UPDATE financiero.documento_electronico SET estado = 'PENDIENTE' "
            + "WHERE id = :id AND sucursal_id = :sucursalId AND estado = 'RECHAZADO'", nativeQuery = true)
    int reclamarRechazado(@Param("id") Long id, @Param("sucursalId") Long sucursalId);

    @Query("SELECT d FROM DocumentoElectronico d WHERE d.notaCreditoId = :notaCreditoId "
           + "AND d.sucursalId = :sucursalId")
    Optional<DocumentoElectronico> findByNotaCreditoId(@Param("notaCreditoId") Long notaCreditoId,
                                                       @Param("sucursalId") Long sucursalId);

    @Query("SELECT d FROM DocumentoElectronico d WHERE d.notaRemisionId = :notaRemisionId "
           + "AND d.sucursalId = :sucursalId")
    Optional<DocumentoElectronico> findByNotaRemisionId(@Param("notaRemisionId") Long notaRemisionId,
                                                        @Param("sucursalId") Long sucursalId);

    /**
     * Documentos de un lote: la FK al lote es (lote_de_id, sucursal_id). Reemplaza una JPQL con
     * parametros opcionales que fallaba siempre en Postgres («no se pudo determinar el tipo del
     * parametro») porque el estado llegaba null sin cast.
     */
    List<DocumentoElectronico> findByLoteDeIdAndSucursalId(Long loteDeId, Long sucursalId);

    @Query("SELECT d FROM DocumentoElectronico d WHERE " +
           "(d.estado = :estado OR cast(:estado as com.franco.dev.domain.financiero.enums.EstadoDE) IS NULL) AND " +
           "(d.fechaEmision >= :fechaInicio OR cast(:fechaInicio as timestamp) IS NULL) AND " +
           "(d.fechaEmision <= :fechaFin OR cast(:fechaFin as timestamp) IS NULL) " +
           // Entre parentesis: sin ellos el OR abarcaba todo el WHERE y, sin sucursal,
           // devolvia los documentos de cualquier estado y fecha (#582)
           "AND (d.sucursalId = :sucursalId OR :sucursalId IS NULL) " +
           "ORDER BY d.id DESC, d.sucursalId DESC")
    Page<DocumentoElectronico> findByFilters(
        @Param("estado") EstadoDE estado,
        @Param("fechaInicio") LocalDateTime fechaInicio,
        @Param("fechaFin") LocalDateTime fechaFin,
        @Param("sucursalId") Long sucursalId,
        Pageable pageable
    );

    List<DocumentoElectronico> findByIdIn(List<Long> ids);

    List<DocumentoElectronico> findByLoteDe(com.franco.dev.domain.financiero.LoteDE loteDe);

    /** Una factura vigente cuya venta esta cancelada. {@code estado} es el del documento electronico. */
    interface CancelacionPorReintentar {
        Long getVentaId();
        Long getSucursalId();
        String getCdc();
        String getEstado();
    }

    /**
     * Facturas vigentes (activo true o NULL) de ventas canceladas que hay que dar de baja: las APROBADAS que
     * SIFEN todavia acepta cancelar, y las que ya figuran CANCELADAS y quedaron activas por un corte entre
     * las dos escrituras.
     * <p>
     * 47 h: SIFEN acepta el evento hasta las 48 h de la aprobacion. 10 minutos: no cruzarse con quien esta
     * cancelando a mano. Un evento con un codigo fuera de {@code codigosReintentables} la excluye, asi no se
     * insiste con un rechazo definitivo. creado_en acota a un indice: las tablas tienen todo el historial.
     */
    @Query(nativeQuery = true, value = "SELECT f.venta_id AS \"ventaId\", f.sucursal_id AS \"sucursalId\", "
            + "d.cdc AS \"cdc\", cast(d.estado as text) AS \"estado\" "
            + "FROM financiero.documento_electronico d "
            + "JOIN financiero.factura_legal f ON f.id = d.factura_legal_id AND f.sucursal_id = d.sucursal_id "
            + "  AND f.activo IS NOT FALSE AND f.cdc = d.cdc "
            + "JOIN operaciones.venta v ON v.id = f.venta_id AND v.sucursal_id = f.sucursal_id "
            + "  AND v.estado = 'CANCELADA' "
            + "WHERE d.creado_en > now() - interval '5 days' "
            + "AND NOT EXISTS (SELECT 1 FROM operaciones.venta_cancelacion c WHERE c.venta_id = v.id "
            + "  AND c.sucursal_id = v.sucursal_id AND c.creado_en > now() - interval '10 minutes') "
            + "AND (d.estado = 'CANCELADO' OR (d.estado = 'APROBADO' "
            + "  AND d.fecha_recepcion_sifen > now() - interval '47 hours' "
            + "  AND NOT EXISTS (SELECT 1 FROM financiero.nota_credito n WHERE n.factura_legal_id = f.id "
            + "    AND n.sucursal_id = f.sucursal_id AND n.activo) "
            + "  AND NOT EXISTS (SELECT 1 FROM financiero.evento_cancelacion_de e "
            + "    WHERE e.documento_electronico_id = d.id AND e.sucursal_id = d.sucursal_id "
            + "    AND (e.estado IN ('PENDIENTE', 'APROBADO') OR e.creado_en > now() - interval '10 minutes' "
            + "      OR (e.codigo_respuesta IS NOT NULL AND e.codigo_respuesta NOT IN (:codigosReintentables)))))) "
            + "ORDER BY d.fecha_recepcion_sifen")
    List<CancelacionPorReintentar> findCancelacionesPorReintentar(
            @Param("codigosReintentables") List<String> codigosReintentables);
}
