package com.franco.dev.repository.activos;

import java.util.Collection;
import org.springframework.data.repository.query.Param;
import com.franco.dev.domain.activos.Vehiculo;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface VehiculoRepository extends HelperRepository<Vehiculo, Long> {

    default Class<Vehiculo> getEntityClass() {
        return Vehiculo.class;
    }

    public Vehiculo findByChapa(String chapa);

    @Query("select v from Vehiculo v left join v.modelo m left join m.marca ma left join v.propietario p where " +
            "CAST(v.id as text) like concat('%', ?1, '%') or " +
            "UPPER(v.chapa) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(v.color) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(v.identificadorInterno) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(m.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(ma.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(p.nombre) like UPPER(concat('%', ?1, '%'))")
    public List<Vehiculo> findByAll(String texto);

    @Query("select v from Vehiculo v left join v.modelo m left join m.marca ma left join v.propietario p where " +
            "(CAST(v.id as text) like concat('%', ?1, '%') or " +
            "UPPER(v.chapa) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(v.color) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(v.identificadorInterno) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(m.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(ma.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(p.nombre) like UPPER(concat('%', ?1, '%'))) " +
            "order by v.id asc")
    public Page<Vehiculo> findByAllWithPage(String texto, Pageable pageable);

    /** Lo mismo que findByAllWithPage, solo de un tipo de vehiculo (#772: la lista pagina en el central). */
    @Query("select v from Vehiculo v left join v.modelo m left join m.marca ma left join v.propietario p where " +
            "v.tipoVehiculo.id = ?2 and " +
            "(CAST(v.id as text) like concat('%', ?1, '%') or " +
            "UPPER(v.chapa) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(v.color) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(v.identificadorInterno) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(m.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(ma.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(p.nombre) like UPPER(concat('%', ?1, '%'))) " +
            "order by v.id asc")
    public Page<Vehiculo> findByAllAndTipoWithPage(String texto, Long tipoVehiculoId, Pageable pageable);

    @Query("select v from Vehiculo v where v.modelo.marca.id = ?1")
    public List<Vehiculo> findByMarcaId(Long marcaId);

    @Query("select v from Vehiculo v where v.modelo.id = ?1")
    public List<Vehiculo> findByModeloId(Long modeloId);

    @Query("select v from Vehiculo v where v.tipoVehiculo.id = ?1")
    public List<Vehiculo> findByTipoVehiculoId(Long tipoVehiculoId);

    public List<Vehiculo> findByPropietarioId(Long propietarioId);

    @Query("select v from Vehiculo v join v.especificaciones e where e.tipoCombustible.id = ?1")
    public List<Vehiculo> findByTipoCombustibleId(Long tipoCombustibleId);

    /**
     * Vista de entes (#652): los vehiculos de una pagina, con lo que lee el resumen financiero. Las
     * especificaciones y los adjuntos van en el join porque son el lado inverso de un uno a uno: Hibernate
     * los lee igual, y si no van aca los lee de a uno por vehiculo.
     */
    @Query("select distinct v from Vehiculo v left join fetch v.finanzas f left join fetch f.proveedor p "
            + "left join fetch p.persona left join fetch f.moneda left join fetch v.modelo "
            + "left join fetch v.especificaciones left join fetch v.adjuntos where v.id in :ids")
    List<Vehiculo> findParaResumen(@Param("ids") Collection<Long> ids);
}
