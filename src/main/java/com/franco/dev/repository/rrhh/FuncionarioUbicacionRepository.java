package com.franco.dev.repository.rrhh;

import com.franco.dev.domain.rrhh.FuncionarioUbicacion;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.Set;

public interface FuncionarioUbicacionRepository extends HelperRepository<FuncionarioUbicacion, Long> {

    default Class<FuncionarioUbicacion> getEntityClass() {
        return FuncionarioUbicacion.class;
    }

    @Query("select u.url from FuncionarioUbicacion u where u.funcionario.id = :funcionarioId")
    Optional<String> findUrl(@Param("funcionarioId") Long funcionarioId);

    @Query("select u from FuncionarioUbicacion u where u.funcionario.id = :funcionarioId")
    Optional<FuncionarioUbicacion> findByFuncionarioId(@Param("funcionarioId") Long funcionarioId);

    @Query("select u.funcionario.id from FuncionarioUbicacion u")
    Set<Long> findFuncionariosConUbicacion();

    /** Upsert: dos guardados a la vez no chocan con el UNIQUE, que desharia tambien los datos de la persona. */
    @Modifying
    @Query(value = "INSERT INTO rrhh.funcionario_ubicacion (funcionario_id, url, origen, precision_m, usuario_id)"
            + " VALUES (:funcionarioId, :url, :origen, :precision, :usuarioId)"
            + " ON CONFLICT (funcionario_id) DO UPDATE SET url = excluded.url, origen = excluded.origen,"
            + " precision_m = excluded.precision_m, usuario_id = excluded.usuario_id, actualizado_en = now()",
            nativeQuery = true)
    void guardar(@Param("funcionarioId") Long funcionarioId, @Param("url") String url, @Param("origen") String origen,
                 @Param("precision") Double precision, @Param("usuarioId") Long usuarioId);
}
