package com.franco.dev.repository.rrhh;

import com.franco.dev.domain.rrhh.SolicitudFuncionario;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioEstado;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioTipo;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import javax.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface SolicitudFuncionarioRepository extends HelperRepository<SolicitudFuncionario, Long> {

    default Class<SolicitudFuncionario> getEntityClass() {
        return SolicitudFuncionario.class;
    }

    List<SolicitudFuncionario> findByFuncionarioIdOrderByIdDesc(Long funcionarioId, Pageable pageable);

    List<SolicitudFuncionario> findByFuncionarioIdAndTipoAndEstado(Long funcionarioId, SolicitudFuncionarioTipo tipo,
                                                                   SolicitudFuncionarioEstado estado);

    @Query("select s from SolicitudFuncionario s where (:estado is null or s.estado = :estado) "
            + "and (:tipo is null or s.tipo = :tipo)")
    Page<SolicitudFuncionario> findPage(@Param("estado") SolicitudFuncionarioEstado estado,
                                        @Param("tipo") SolicitudFuncionarioTipo tipo, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SolicitudFuncionario s where s.id = :id")
    Optional<SolicitudFuncionario> lockById(@Param("id") Long id);
}
