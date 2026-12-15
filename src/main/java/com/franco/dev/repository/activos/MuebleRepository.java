package com.franco.dev.repository.activos;

import java.util.Collection;
import org.springframework.data.repository.query.Param;
import com.franco.dev.domain.activos.Mueble;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface MuebleRepository extends HelperRepository<Mueble, Long> {

    default Class<Mueble> getEntityClass() {
        return Mueble.class;
    }

    @Query("select m from Mueble m left join m.propietario p left join m.familia f left join m.tipoMueble tm where " +
            "CAST(m.id as text) like concat('%', ?1, '%') or " +
            "UPPER(m.identificador) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(m.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(f.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(tm.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(p.nombre) like UPPER(concat('%', ?1, '%'))")
    List<Mueble> findByAll(String texto);

    @Query("select m from Mueble m left join m.propietario p left join m.familia f left join m.tipoMueble tm where " +
            "(CAST(m.id as text) like concat('%', ?1, '%') or " +
            "UPPER(m.identificador) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(m.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(f.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(tm.descripcion) like UPPER(concat('%', ?1, '%')) or " +
            "UPPER(p.nombre) like UPPER(concat('%', ?1, '%'))) " +
            "order by m.id desc")
    Page<Mueble> findByAllWithPage(String texto, Pageable pageable);

    @Query("select m from Mueble m where m.familia.id = ?1")
    List<Mueble> findByFamiliaId(Long familiaId);

    @Query("select m from Mueble m where m.tipoMueble.id = ?1")
    List<Mueble> findByTipoMuebleId(Long tipoMuebleId);

    List<Mueble> findByPropietarioId(Long propietarioId);

    /** Vista de entes (#652): los muebles de una pagina, con lo que lee el resumen financiero. */
    @Query("select distinct m from Mueble m left join fetch m.proveedor p left join fetch p.persona "
            + "left join fetch m.moneda where m.id in :ids")
    List<Mueble> findParaResumen(@Param("ids") Collection<Long> ids);
}
