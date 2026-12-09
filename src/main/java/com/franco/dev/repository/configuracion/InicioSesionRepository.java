package com.franco.dev.repository.configuracion;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.configuracion.InicioSesion;
import com.franco.dev.repository.HelperRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InicioSesionRepository extends HelperRepository<InicioSesion, EmbebedPrimaryKey> {

    default Class<InicioSesion> getEntityClass() {
        return InicioSesion.class;
    }

    @Query("SELECT MAX(s.id) FROM InicioSesion s WHERE s.sucursalId = :sucursalId")
    Long findMaxId(@Param("sucursalId") Long sucursalId);

    Page<InicioSesion> findByUsuarioIdAndHoraFinIsNullOrderByIdDescSucursalIdDesc(Long id, Pageable page);

    Page<InicioSesion> findByUsuarioIdAndSucursalIdAndHoraFinIsNullOrderByIdDescSucursalIdDesc(Long id, Long sucId, Pageable page);

    /**
     * Sesiones abiertas del usuario, la mas reciente primero.
     *
     * No se ordena por id: la clave es (id, sucursal_id) y cada sucursal numera
     * sus sesiones por separado, asi que el id mas alto puede ser una sesion de
     * hace semanas en otra sucursal (#749). El id solo desempata.
     */
    @Query(value = "SELECT s FROM InicioSesion s WHERE s.usuario.id = :usuarioId AND s.horaFin IS NULL "
            + "ORDER BY COALESCE(s.horaInicio, s.creadoEn) DESC NULLS LAST, s.id DESC, s.sucursalId DESC",
            countQuery = "SELECT COUNT(s) FROM InicioSesion s WHERE s.usuario.id = :usuarioId AND s.horaFin IS NULL")
    Page<InicioSesion> findAbiertasMasRecientePrimero(@Param("usuarioId") Long usuarioId, Pageable page);

    @Query(value = "SELECT s FROM InicioSesion s WHERE s.usuario.id = :usuarioId AND s.sucursalId = :sucursalId "
            + "AND s.horaFin IS NULL "
            + "ORDER BY COALESCE(s.horaInicio, s.creadoEn) DESC NULLS LAST, s.id DESC, s.sucursalId DESC",
            countQuery = "SELECT COUNT(s) FROM InicioSesion s WHERE s.usuario.id = :usuarioId "
                    + "AND s.sucursalId = :sucursalId AND s.horaFin IS NULL")
    Page<InicioSesion> findAbiertasMasRecientePrimero(@Param("usuarioId") Long usuarioId,
                                                      @Param("sucursalId") Long sucursalId, Pageable page);

    List<InicioSesion> findByUsuarioIdInAndHoraFinIsNullOrderByIdDesc(Collection<Long> usuarioIds);

    List<InicioSesion> findByToken(String token);

    boolean existsByUsuarioIdAndIdDispositivo(Long usuarioId, String idDispositivo);
    boolean existsByUsuarioIdAndIdDispositivoAndHoraFinIsNull(Long usuarioId, String idDispositivo);
    List<InicioSesion> findByUsuarioIdAndIdDispositivoAndHoraFinIsNull(Long usuarioId, String idDispositivo);

    /**
     * Sesiones abiertas de un dispositivo, sin importar de que usuario sean. El
     * ultimo que inicia sesion en un aparato se queda con el: las anteriores,
     * propias o ajenas, tienen que cerrarse.
     */
    List<InicioSesion> findByIdDispositivoAndHoraFinIsNull(String idDispositivo);
    Optional<InicioSesion> findFirstByIdDispositivoAndUsuarioIsNotNullOrderByIdAsc(String idDispositivo);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("UPDATE InicioSesion s SET s.token = null WHERE s.token = :token")
    void clearTokenByToken(@org.springframework.data.repository.query.Param("token") String token);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("UPDATE InicioSesion s SET s.token = null WHERE s.token = :token "
            + "AND (s.usuario.id IS NULL OR s.usuario.id <> :usuarioId)")
    int liberarTokenDeOtrosUsuarios(
            @org.springframework.data.repository.query.Param("token") String token,
            @org.springframework.data.repository.query.Param("usuarioId") Long usuarioId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("UPDATE InicioSesion s SET s.token = null WHERE s.token = :token "
            + "AND s.id <> :sesionActivaId")
    int liberarTokenDeOtrasSesiones(
            @org.springframework.data.repository.query.Param("token") String token,
            @org.springframework.data.repository.query.Param("sesionActivaId") Long sesionActivaId);

    @org.springframework.data.jpa.repository.Query("SELECT s FROM InicioSesion s WHERE s.usuario.id IN :usuarioIds " +
            "AND s.token IS NOT NULL AND s.token != '' AND s.horaFin IS NULL " +
            "ORDER BY s.id DESC")
    List<InicioSesion> findByUsuarioIdInWithValidTokens(
            @org.springframework.data.repository.query.Param("usuarioIds") Collection<Long> usuarioIds);

    @org.springframework.data.jpa.repository.Query("SELECT s FROM InicioSesion s WHERE " +
            "s.token IS NOT NULL AND s.token != '' AND s.usuario IS NOT NULL AND s.horaFin IS NULL " +
            "ORDER BY s.id DESC")
    List<InicioSesion> findAllWithValidTokens();

    @org.springframework.data.jpa.repository.Query("SELECT s FROM InicioSesion s WHERE s.token IN :tokens " +
            "AND s.horaFin IS NULL AND s.usuario IS NOT NULL")
    List<InicioSesion> findActiveSessionsByTokens(
            @org.springframework.data.repository.query.Param("tokens") Collection<String> tokens);
}