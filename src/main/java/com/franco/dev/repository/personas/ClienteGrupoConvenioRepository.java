package com.franco.dev.repository.personas;

import com.franco.dev.domain.personas.ClienteGrupoConvenio;
import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ClienteGrupoConvenioRepository extends HelperRepository<ClienteGrupoConvenio, Long> {

    default Class<ClienteGrupoConvenio> getEntityClass() {
        return ClienteGrupoConvenio.class;
    }

    List<ClienteGrupoConvenio> findByClienteIdOrderByIdAsc(Long clienteId);

    /** El grupo principal del cliente, solo si esta activo. */
    @Query("select m.grupoConvenio from ClienteGrupoConvenio m " +
            "where m.clienteId = :clienteId and m.principal = true and m.grupoConvenio.activo = true")
    Optional<GrupoConvenio> findPrincipalActivo(@Param("clienteId") Long clienteId);

    boolean existsByGrupoConvenioId(Long grupoConvenioId);

    @Query("select m.clienteId from ClienteGrupoConvenio m " +
            "where m.grupoConvenio.id = :grupoId and (:soloPrincipal = false or m.principal = true)")
    List<Long> findClienteIdsDeGrupo(@Param("grupoId") Long grupoId, @Param("soloPrincipal") boolean soloPrincipal);

    long countByGrupoConvenioId(Long grupoConvenioId);
}
