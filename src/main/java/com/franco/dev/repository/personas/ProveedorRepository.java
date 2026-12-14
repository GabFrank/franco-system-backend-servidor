package com.franco.dev.repository.personas;

import java.util.Collection;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import javax.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface ProveedorRepository extends HelperRepository<Proveedor, Long> {

    default Class<Proveedor> getEntityClass() {
        return Proveedor.class;
    }

    Proveedor findByPersonaId(Long id);

    /** Toma el proveedor con lock pesimista para mutar su saldo de cuenta corriente. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Proveedor p where p.id = :id")
    Optional<Proveedor> lockById(@Param("id") Long id);

    @Query("select distinct p from Proveedor p " +
            "left outer join p.persona as per " +
            "where UPPER(per.nombre) like %?1% or cast(p.id as text) like %?1% or UPPER(per.apodo) like %?1% or UPPER(per.documento) like %?1%")
    public List<Proveedor> findByPersona(String texto);

    @Query("select distinct p from Proveedor p " +
            "left outer join p.persona as per " +
            "where (UPPER(per.nombre) like %?1% or cast(p.id as text) like %?1% or UPPER(per.apodo) like %?1% or UPPER(per.documento) like %?1%) " +
            "and p.activo = ?2")
    public List<Proveedor> findByPersonaAndActivo(String texto, Boolean activo);

    @Query("select distinct pro FROM VendedorProveedor v " +
            "left outer JOIN v.vendedor as ven " +
            "left outer JOIN v.proveedor as pro " +
            "where ven.id = ?1")
    public List<Proveedor> findByVendedorId(Long id);

    Page<Proveedor> findByPersonaNombreLikeOrPersonaApodoLikeOrPersonaDocumentoLike(String nombre, String apodo, String documento, Pageable page);

    /**
     * Búsqueda paginada ignorando mayúsculas/minúsculas en nombre, apodo y documento.
     * Los patrones deben incluir % (ej. "%texto%" o "%palabra1%palabra2%").
     */
    @Query("SELECT p FROM Proveedor p LEFT JOIN p.persona per " +
            "WHERE UPPER(per.nombre) LIKE UPPER(?1) OR UPPER(per.apodo) LIKE UPPER(?2) OR UPPER(per.documento) LIKE UPPER(?3)")
    Page<Proveedor> findByPersonaNombreOrApodoOrDocumentoIgnoreCase(String patternNombre, String patternApodo, String patternDocumento, Pageable pageable);

    /** Lo mismo filtrando por estado. */
    @Query("SELECT p FROM Proveedor p LEFT JOIN p.persona per " +
            "WHERE (UPPER(per.nombre) LIKE UPPER(?1) OR UPPER(per.apodo) LIKE UPPER(?1) OR UPPER(per.documento) LIKE UPPER(?1)) " +
            "AND p.activo = ?2")
    Page<Proveedor> findByTextoAndActivo(String pattern, Boolean activo, Pageable pageable);

    Page<Proveedor> findByActivo(Boolean activo, Pageable pageable);

    /** Vista de entes (#652): los proveedores de varias personas, en una consulta. */
    @Query("select p from Proveedor p where p.persona.id in :ids order by p.id")
    List<Proveedor> findParaResumenByPersonaIds(@Param("ids") Collection<Long> personaIds);
}
