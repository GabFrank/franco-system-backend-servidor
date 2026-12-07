package com.franco.dev.repository.productos;

import com.franco.dev.domain.productos.Combo;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ComboRepository extends HelperRepository<Combo, Long> {

    default Class<Combo> getEntityClass() {
        return Combo.class;
    }

    @Query(value = "select c from Combo c " +
            "where (:texto is null or UPPER(c.descripcion) like %:texto% or UPPER(c.codigo) like %:texto%) " +
            "and (:activo is null or c.activo = :activo) order by c.descripcion",
            countQuery = "select count(c) from Combo c " +
                    "where (:texto is null or UPPER(c.descripcion) like %:texto% or UPPER(c.codigo) like %:texto%) " +
                    "and (:activo is null or c.activo = :activo)")
    Page<Combo> filtrar(@Param("texto") String texto, @Param("activo") Boolean activo, Pageable pageable);

    /** Otro combo con el mismo codigo (sin distinguir mayusculas). */
    @Query(value = "select exists(select 1 from productos.combo where upper(codigo) = :codigo " +
            "and (cast(:id as bigint) is null or id <> :id))", nativeQuery = true)
    boolean existeOtroConCodigo(@Param("codigo") String codigo, @Param("id") Long id);

    /** Codigo de algun producto, activo o no: el PDV busca primero el producto y taparia al combo. */
    @Query(value = "select exists(select 1 from productos.codigo where upper(codigo) = :codigo)", nativeQuery = true)
    boolean existeCodigoDeProducto(@Param("codigo") String codigo);
}
