package com.franco.dev.repository.rrhh;

import com.franco.dev.domain.rrhh.FuncionarioDocumento;
import com.franco.dev.domain.rrhh.enums.FuncionarioDocumentoTipo;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface FuncionarioDocumentoRepository extends HelperRepository<FuncionarioDocumento, Long> {

    default Class<FuncionarioDocumento> getEntityClass() {
        return FuncionarioDocumento.class;
    }

    List<FuncionarioDocumento> findByFuncionarioIdAndAnuladoFalseOrderByFechaSubidaDesc(Long funcionarioId);

    Optional<FuncionarioDocumento> findFirstByFuncionarioIdAndTipoAndAnuladoFalseOrderByFechaSubidaDesc(
            Long funcionarioId, FuncionarioDocumentoTipo tipo);

    @Query("select distinct d.funcionario.id from FuncionarioDocumento d where d.tipo = :tipo and d.anulado = false")
    Set<Long> findFuncionariosConDocumento(@Param("tipo") FuncionarioDocumentoTipo tipo);

    List<FuncionarioDocumento> findByAnuladoFalseAndVencimientoBetween(java.time.LocalDate desde, java.time.LocalDate hasta);
}
