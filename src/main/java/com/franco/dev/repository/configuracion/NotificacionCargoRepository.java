package com.franco.dev.repository.configuracion;

import com.franco.dev.domain.configuracion.NotificacionCargo;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificacionCargoRepository extends HelperRepository<NotificacionCargo, Long> {

    boolean existsByTipoNotificacion(String tipoNotificacion);

    List<NotificacionCargo> findByCargoIdOrderByTipoNotificacionAsc(Long cargoId);

    @Query("select distinct n.tipoNotificacion from NotificacionCargo n")
    List<String> findTiposConfigurados();

    /** Misma linea (cargo, tipo, rol), con el rol nulo contado como un valor. */
    @Query("select count(n) > 0 from NotificacionCargo n where n.cargo.id = :cargoId"
            + " and n.tipoNotificacion = :tipo"
            + " and ((:roleId is null and n.role is null) or n.role.id = :roleId)")
    boolean existeLinea(@Param("cargoId") Long cargoId, @Param("tipo") String tipo,
                        @Param("roleId") Long roleId);
}
