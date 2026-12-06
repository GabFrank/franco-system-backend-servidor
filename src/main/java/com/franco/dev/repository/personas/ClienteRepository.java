package com.franco.dev.repository.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.enums.TipoCliente;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import javax.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface ClienteRepository extends HelperRepository<Cliente, Long> {

    default Class<Cliente> getEntityClass() {
        return Cliente.class;
    }

    Cliente findByPersonaId(Long id);

    /** Toma el cliente con lock pesimista para mutar su saldo de cuenta corriente. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Cliente c where c.id = :id")
    Optional<Cliente> lockById(@Param("id") Long id);

    @Query("select c from Cliente c " +
            "left join c.persona per " +
            " where CAST(per.id as text) like %?1% or UPPER(per.nombre) like %?1% or UPPER(per.apodo) like %?1% or UPPER(per.documento) like %?1%")
    List<Cliente> findByPersona(String texto);

    @Query("select c from Cliente c " +
            "left join c.persona per " +
            " where " +
            "(:texto is null or (CAST(per.id as text) like %:texto% or " +
            "UPPER(per.nombre) like %:texto% or " +
            "UPPER(per.apodo) like %:texto% or " +
            "UPPER(per.documento) like %:texto%)) and " +
            "(c.tipo = :tipoCliente or cast(:tipoCliente as com.franco.dev.domain.personas.enums.TipoCliente) is null) and " +
            "(cast(:grupoId as long) is null or exists (select 1 from ClienteGrupoConvenio m " +
            "where m.clienteId = c.id and m.grupoConvenio.id = :grupoId and (:soloPrincipal = false or m.principal = true))) " +
            "group by per.nombre, c.id " +
            "order by per.nombre asc, c.id asc")
    Page<Cliente> findByAll(@Param("texto") String texto, @Param("tipoCliente") TipoCliente tipoCliente,
                            @Param("grupoId") Long grupoId, @Param("soloPrincipal") boolean soloPrincipal, Pageable page);

    /** Sin filtro de grupo de convenio. */
    default Page<Cliente> findByAll(String texto, TipoCliente tipoCliente, Pageable page) {
        return findByAll(texto, tipoCliente, null, false, page);
    }

    Cliente findByPersonaDocumento(String texto);
}
