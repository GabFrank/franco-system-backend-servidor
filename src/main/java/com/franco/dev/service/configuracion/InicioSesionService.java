package com.franco.dev.service.configuracion;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.configuracion.InicioSesion;
import com.franco.dev.repository.configuracion.InicioSesionRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.utilitarios.IdCentral;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@AllArgsConstructor
public class InicioSesionService extends CrudService<InicioSesion, InicioSesionRepository, EmbebedPrimaryKey> {

    private final InicioSesionRepository repository;

    @Override
    public InicioSesionRepository getRepository() {
        return repository;
    }

    public List<InicioSesion> findAll() {
        return repository.findAll();
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher publisher;

    /**
     * Una sesion con id par la abrio un filial. Si el central todavia no la tiene,
     * no puede insertarla con ese id: cuando llegue el INSERT replicado del filial
     * chocaria con inicio_sesion_pk y cortaria la replicacion entera. Pasa cuando
     * un cliente conectado al central manda la sesion que el filial le devolvio.
     */
    boolean esSesionDeFilialQueElCentralNoTiene(InicioSesion entity) {
        return IdCentral.esDeFilial(entity.getId())
                && !repository.existsById(new EmbebedPrimaryKey(entity.getId(), entity.getSucursalId()));
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public InicioSesion save(InicioSesion entity) {
        LocalDateTime now = LocalDateTime.now();

        if (entity.getSucursalId() == null) {
            if (entity.getSucursal() != null) {
                entity.setSucursalId(entity.getSucursal().getId());
            } else {
                entity.setSucursalId(0L);
            }
        }

        if (esSesionDeFilialQueElCentralNoTiene(entity)) {
            if (entity.getHoraFin() != null) {
                // Cierre de una sesion que el filial abrio y que todavia no llego
                // por replicacion: aca no hay nada que cerrar.
                return entity;
            }
            entity.setId(null);
        }

        boolean isNew = entity.getId() == null;
        if (isNew) {
            entity.setCreadoEn(now);
            entity.setId(IdCentral.siguienteImpar(repository.findMaxId(entity.getSucursalId())));
        }

        cerrarOtrasSesionesActivasDelDispositivo(entity, now);
        liberarTokenDeOtrasSesionesDelDispositivo(entity);

        if (entity.getHoraFin() != null) {
            entity.setToken(null);
        }

        if (tieneTokenValido(entity.getToken()) && entity.getUsuario() != null) {
            repository.liberarTokenDeOtrosUsuarios(entity.getToken(), entity.getUsuario().getId());
        }

        InicioSesion e = super.save(entity);

        if (entity.getHoraFin() == null && e.getUsuario() != null && e.getId() != null
                && tieneTokenValido(e.getToken())) {
            asignarTokenExclusivo(e.getToken(), e.getUsuario().getId(), e.getId());
        }

        if (isNew) {
            publisher.publishEvent(new com.franco.dev.fmc.event.InicioSesionCreadoEvent(this, e));
        }

        return e;
    }

    /**
     * Cierra las sesiones previas del mismo usuario en ese aparato. Solo toca
     * sesiones propias: cerrar la de otra persona es una decision del ciclo de
     * vida de login/logout, no del ruteo de notificaciones.
     */
    void cerrarOtrasSesionesActivasDelDispositivo(InicioSesion entity, LocalDateTime now) {
        if (entity.getIdDispositivo() == null || entity.getUsuario() == null) {
            return;
        }
        List<InicioSesion> sesionesPrevias = repository.findByUsuarioIdAndIdDispositivoAndHoraFinIsNull(
                entity.getUsuario().getId(), entity.getIdDispositivo());
        for (InicioSesion previa : sesionesPrevias) {
            if (esLaMismaSesion(entity, previa)) {
                continue;
            }
            previa.setHoraFin(now);
            previa.setToken(null);
            repository.save(previa);
        }
    }

    /**
     * El push de un aparato va al ultimo que inicio sesion en el: al abrirse una
     * sesion, las demas sesiones de ese dispositivo dejan de ser destino.
     *
     * Libera unicamente el token y NO toca hora_fin. Cerrarle la sesion a otra
     * persona porque compartio la terminal seria un efecto lateral fuera del
     * alcance de las notificaciones, y dejaria sesiones cerrandose solas.
     *
     * Hace falta ademas de liberarTokenDeOtrasSesiones porque aquella solo actua
     * cuando el token FCM es identico. Si el token roto entre un login y otro,
     * las dos sesiones del mismo aparato quedaban con token vivo y la persona
     * anterior seguia recibiendo notificaciones ahi.
     */
    void liberarTokenDeOtrasSesionesDelDispositivo(InicioSesion entity) {
        if (entity.getIdDispositivo() == null) {
            return;
        }
        List<InicioSesion> sesionesDelDispositivo = repository.findByIdDispositivoAndHoraFinIsNull(
                entity.getIdDispositivo());
        for (InicioSesion otra : sesionesDelDispositivo) {
            if (esLaMismaSesion(entity, otra) || otra.getToken() == null) {
                continue;
            }
            otra.setToken(null);
            repository.save(otra);
        }
    }

    /**
     * La clave primaria de inicio_sesion es (id, sucursal_id) y el id se genera
     * por sucursal, asi que comparar solo el id confundiria sesiones de
     * sucursales distintas.
     */
    private boolean esLaMismaSesion(InicioSesion entity, InicioSesion otra) {
        if (entity.getId() == null || !entity.getId().equals(otra.getId())) {
            return false;
        }
        return entity.getSucursalId() == null
                ? otra.getSucursalId() == null
                : entity.getSucursalId().equals(otra.getSucursalId());
    }

    private boolean tieneTokenValido(String token) {
        return token != null && !token.trim().isEmpty();
    }

    @org.springframework.transaction.annotation.Transactional
    public void reclamarTokenParaUsuario(String token, Long usuarioId) {
        if (!tieneTokenValido(token) || usuarioId == null) {
            return;
        }
        repository.liberarTokenDeOtrosUsuarios(token, usuarioId);
    }

    /**
     * Reasigna el token FCM sin cerrar sesiones activas:
     * - ningún otro usuario conserva ese token
     * - el usuario no mantiene ese token en otra sesión distinta
     */
    private void asignarTokenExclusivo(String token, Long usuarioId, Long sesionActivaId) {
        repository.liberarTokenDeOtrosUsuarios(token, usuarioId);
        repository.liberarTokenDeOtrasSesiones(token, sesionActivaId);
    }

    /**
     * Sesiones abiertas del usuario, la mas reciente primero: de aca sale
     * {@code usuario.inicioSesion} y, con el, la sucursal que usa la app (#749).
     */
    public Page<InicioSesion> findByUsuarioIdAndHoraFinIsNul(Long id, Long sucId, Pageable pageable) {
        if (sucId != null) {
            return repository.findAbiertasMasRecientePrimero(id, sucId, pageable);
        } else {
            return repository.findAbiertasMasRecientePrimero(id, pageable);
        }
    }

    @Override
    public InicioSesion saveAndSend(InicioSesion entity, Boolean recibir) {
        return save(entity);
    }

    public List<InicioSesion> findActiveSessionsByUsuarioIds(Collection<Long> usuarioIds) {
        if (usuarioIds == null || usuarioIds.isEmpty()) {
            return Collections.emptyList();
        }
        return repository.findByUsuarioIdInAndHoraFinIsNullOrderByIdDesc(usuarioIds);
    }

    public List<InicioSesion> findSessionsWithValidTokensByUsuarioIds(Collection<Long> usuarioIds) {
        if (usuarioIds == null || usuarioIds.isEmpty()) {
            return Collections.emptyList();
        }
        return deduplicarSesionesParaEnvio(repository.findByUsuarioIdInWithValidTokens(usuarioIds));
    }

    /**
     * Obtiene todas las sesiones con tokens válidos (para envío masivo de
     * notificaciones)
     * 
     * @return Lista de sesiones con tokens válidos
     */
    public List<InicioSesion> findSessionsWithValidTokens() {
        return deduplicarSesionesParaEnvio(repository.findAllWithValidTokens());
    }

    public List<InicioSesion> findActiveSessionsByTokens(Collection<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return Collections.emptyList();
        }
        return repository.findActiveSessionsByTokens(tokens);
    }

    public InicioSesion findActiveSessionByUsuarioAndDispositivo(Long usuarioId, String idDispositivo) {
        if (usuarioId == null || idDispositivo == null || idDispositivo.trim().isEmpty()) {
            return null;
        }
        List<InicioSesion> sesiones = repository.findByUsuarioIdAndIdDispositivoAndHoraFinIsNull(usuarioId,
                idDispositivo);
        return sesiones.stream()
                .max(java.util.Comparator.comparing(InicioSesion::getId,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .orElse(null);
    }

    /**
     * Deja un solo destino push por dispositivo del usuario (sesión más reciente)
     * y deduplica tokens huérfanos sin usuario asociado. Un usuario con varios
     * dispositivos activos recibe la notificación en todos.
     */
    private List<InicioSesion> deduplicarSesionesParaEnvio(List<InicioSesion> sesiones) {
        Set<String> destinosVistos = new LinkedHashSet<>();
        Set<String> tokensHuerfanos = new LinkedHashSet<>();
        List<InicioSesion> resultado = new ArrayList<>();
        for (InicioSesion sesion : sesiones) {
            Long usuarioId = sesion.getUsuario() != null ? sesion.getUsuario().getId() : null;
            String token = sesion.getToken();
            if (usuarioId != null) {
                if (destinosVistos.add(usuarioId + "|" + claveDispositivo(sesion))) {
                    resultado.add(sesion);
                }
            } else if (token != null && tokensHuerfanos.add(token)) {
                resultado.add(sesion);
            }
        }
        return resultado;
    }

    /**
     * Identifica el dispositivo destino. Sin id_dispositivo el token es lo único
     * que distingue un aparato de otro, y si tampoco hay token se cae a la sesión
     * para no colapsar destinos distintos.
     */
    private String claveDispositivo(InicioSesion sesion) {
        String idDispositivo = sesion.getIdDispositivo();
        if (idDispositivo != null && !idDispositivo.trim().isEmpty()) {
            return "d:" + idDispositivo.trim();
        }
        String token = sesion.getToken();
        if (token != null && !token.trim().isEmpty()) {
            return "t:" + token.trim();
        }
        return "s:" + sesion.getId();
    }

    @org.springframework.transaction.annotation.Transactional
    public void clearToken(String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        repository.clearTokenByToken(token);
    }

    public void detectarYNotificarNuevoDispositivo(InicioSesion sesion,
            com.franco.dev.fmc.service.PushNotificationService pushNotificationService,
            com.franco.dev.fmc.service.NotificationTemplateService notificationTemplateService,
            com.franco.dev.service.empresarial.SucursalService sucursalService) {

        if (sesion == null) {
            return;
        }

        if (sesion.getUsuario() == null) {
            return;
        }

        try {
            boolean esDispositivoNuevo = sesion.getIdDispositivo() != null &&
                    !repository.existsByUsuarioIdAndIdDispositivo(
                            sesion.getUsuario().getId(), sesion.getIdDispositivo());

            String nombreSucursal = null;
            if (sesion.getSucursal() != null && sucursalService != null) {
                com.franco.dev.domain.empresarial.Sucursal sucursal = sucursalService
                        .findById(sesion.getSucursal().getId()).orElse(null);
                if (sucursal != null) {
                    nombreSucursal = sucursal.getNombre();
                }
            }
            if (esDispositivoNuevo) {
                String tipoDispositivo = sesion.getTipoDespositivo() != null
                        ? sesion.getTipoDespositivo().toString()
                        : "DESCONOCIDO";

                com.franco.dev.fmc.model.PushNotificationRequest requestSeguridad = notificationTemplateService
                        .nuevoDispositivoDetectado(tipoDispositivo, nombreSucursal);

                requestSeguridad.setUsuarioIds(java.util.Collections.singletonList(sesion.getUsuario().getId()));
                pushNotificationService.sendPushNotificationToToken(requestSeguridad);
            }

        } catch (Exception e) {
            System.err.println("[ERROR] Error al detectar/notificar inicio de sesión: " + e.getMessage());
            e.printStackTrace();
        }
    }
}