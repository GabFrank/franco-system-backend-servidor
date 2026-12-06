package com.franco.dev.repository.personas;

import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface GrupoConvenioRepository extends HelperRepository<GrupoConvenio, Long> {

    default Class<GrupoConvenio> getEntityClass() {
        return GrupoConvenio.class;
    }

    /** texto ya en mayusculas con comodines ('%' = todos); activo null = todos. Orden estable nombre, id. */
    @Query(value = "select g from GrupoConvenio g " +
            "where upper(g.nombre) like :texto " +
            "and (:activo is null or g.activo = :activo) " +
            "order by upper(g.nombre) asc, g.id asc",
            countQuery = "select count(g) from GrupoConvenio g " +
            "where upper(g.nombre) like :texto and (:activo is null or g.activo = :activo)")
    Page<GrupoConvenio> findByFiltro(@Param("texto") String texto, @Param("activo") Boolean activo, Pageable page);

    @Query("select g from GrupoConvenio g where upper(trim(g.nombre)) = upper(trim(:nombre))")
    Optional<GrupoConvenio> findByNombreNormalizado(@Param("nombre") String nombre);

    List<GrupoConvenio> findByActivoTrueOrderByNombreAsc();
}
