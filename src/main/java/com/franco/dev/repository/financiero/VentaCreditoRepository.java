package com.franco.dev.repository.financiero;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface VentaCreditoRepository extends HelperRepository<VentaCredito, EmbebedPrimaryKey> {

    default Class<VentaCredito> getEntityClass() {
        return VentaCredito.class;
    }

    public List<VentaCredito> findAllByClienteIdAndCreadoEnLessThanEqualAndCreadoEnGreaterThanEqualOrderByCreadoEnDesc(Long id, LocalDateTime start, LocalDateTime end);

    public Page<VentaCredito> findAllByClienteIdAndEstadoOrderByCreadoEnDescIdDescSucursalIdDesc(Long id, EstadoVentaCredito estado, Pageable pageable);

    /**
     * Todos los convenios del cliente, sin filtrar por estado.
     *
     * La consulta derivada con `AndEstado` traduce un estado nulo a
     * `estado IS NULL`, asi que pedir "todos" devolvia cero filas. El schema
     * declara `estado` opcional en `ventaCreditoPorClientePage`, pero sin
     * este metodo esa opcionalidad no existia en la practica.
     */
    public Page<VentaCredito> findAllByClienteIdOrderByCreadoEnDescIdDescSucursalIdDesc(Long id, Pageable pageable);

    @Query(value = "SELECT vc FROM VentaCredito vc " +
            "WHERE vc.cliente.id = (:clienteId) " +
            "AND (vc.estado = (:estado) or cast(:estado as com.franco.dev.domain.financiero.enums.EstadoVentaCredito) IS NULL) " +
            "AND (:cobro = true or (vc.creadoEn between cast(:fechaInicio as timestamp) and cast(:fechaFin as timestamp))) " +
            "AND (:cobro = false or (vc.fechaCobro between cast(:fechaInicio as timestamp) and cast(:fechaFin as timestamp))) " +
            "ORDER BY vc.creadoEn DESC, vc.id DESC, vc.sucursalId DESC")
    List<VentaCredito> findAllWithDateAndFilters(
            @Param("clienteId") Long clienteId,
            @Param("fechaInicio") LocalDateTime fechaInicio,
            @Param("fechaFin") LocalDateTime fechaFin,
            @Param("estado") EstadoVentaCredito estado,
            @Param("cobro") Boolean cobro
    );

    @Query(value = "SELECT vc FROM VentaCredito vc " +
            "WHERE vc.cliente.id = (:clienteId) " +
            "AND (vc.estado = (:estado) or cast(:estado as com.franco.dev.domain.financiero.enums.EstadoVentaCredito) IS NULL) " +
            "ORDER BY vc.creadoEn DESC, vc.id DESC, vc.sucursalId DESC")
    List<VentaCredito> findAllWithFilters(
            @Param("clienteId") Long clienteId,
            @Param("estado") EstadoVentaCredito estado
    );

    @Query(value = "SELECT sum(vc.id) FROM VentaCredito vc " +
            "WHERE vc.cliente.id = (:clienteId) " +
            "AND (vc.estado = (:estado) or cast(:estado as com.franco.dev.domain.financiero.enums.EstadoVentaCredito) IS NULL)")
    Long countWithFilters(
            @Param("clienteId") Long clienteId,
            @Param("estado") EstadoVentaCredito estado
    );

    public List<VentaCredito> findAllByClienteIdAndEstadoOrderByCreadoEnDesc(Long id, EstadoVentaCredito estado);

    public long countByClienteIdAndEstado(Long id, EstadoVentaCredito estado);

    /**
     * Cobro por grupo de convenio (#735): por cliente del grupo con ventas abiertas, [clienteId, nombre, documento,
     * principal, cantidad, deuda]. Una sola consulta para todo el grupo.
     */
    @Query(value = "select c.id, per.nombre, per.documento, m.principal, count(vc), sum(vc.valorTotal) " +
            "from VentaCredito vc join vc.cliente c join c.persona per, ClienteGrupoConvenio m " +
            "where m.clienteId = c.id and m.grupoConvenio.id = :grupoId " +
            "and (:soloPrincipal = false or m.principal = true) " +
            "and vc.estado = com.franco.dev.domain.financiero.enums.EstadoVentaCredito.ABIERTO " +
            "group by c.id, per.nombre, per.documento, m.principal " +
            "order by per.nombre asc, c.id asc")
    List<Object[]> resumenAbiertasDeGrupo(@Param("grupoId") Long grupoId, @Param("soloPrincipal") boolean soloPrincipal);

    @Query(value = "select vc from VentaCredito vc " +
            "where vc.cliente.id in (:clienteIds) " +
            "and vc.estado = com.franco.dev.domain.financiero.enums.EstadoVentaCredito.ABIERTO " +
            "order by vc.creadoEn asc, vc.id asc, vc.sucursalId asc")
    List<VentaCredito> findAbiertasDeClientes(@Param("clienteIds") java.util.Collection<Long> clienteIds);

    public VentaCredito findByVentaIdAndSucursalId(Long id, Long sucId);

    public VentaCredito findByIdAndSucursalId(Long id, Long sucId);

//    Moneda findByPaisId(Long id);

}