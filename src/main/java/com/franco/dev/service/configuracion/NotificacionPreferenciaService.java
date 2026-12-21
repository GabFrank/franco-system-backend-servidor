package com.franco.dev.service.configuracion;

import com.franco.dev.domain.configuracion.NotificacionPreferenciaUsuario;
import com.franco.dev.domain.configuracion.NotificacionTipoRole;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.configuracion.model.ConfiguracionNotificacionDto;
import com.franco.dev.repository.configuracion.NotificacionPreferenciaUsuarioRepository;
import com.franco.dev.repository.configuracion.NotificacionTipoRoleRepository;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioRoleService;
import com.franco.dev.domain.personas.UsuarioRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class NotificacionPreferenciaService {

    private static final Logger log = LoggerFactory.getLogger(NotificacionPreferenciaService.class);

    @Autowired
    private NotificacionTipoRoleRepository tipoRoleRepository;

    @Autowired
    private NotificacionPreferenciaUsuarioRepository preferenciaUsuarioRepository;

    @Autowired
    private RoleService roleService;

    @Autowired
    private UsuarioRoleService usuarioRoleService;

    @Autowired
    private NotificacionCargoService notificacionCargoService;

    @Autowired
    private com.franco.dev.repository.personas.UsuarioRepository usuarioRepository;

    public List<ConfiguracionNotificacionDto> obtenerConfiguracionesPorUsuario(Usuario usuario) {
        List<Role> roles = roleService.findByUsuarioId(usuario.getId());
        List<Long> roleIds = roles.stream().map(Role::getId).collect(Collectors.toList());

        List<NotificacionTipoRole> tiposPermitidos = tipoRoleRepository.findByRoleIdIn(roleIds);

        Map<String, NotificacionTipoRole> tiposMap = new HashMap<>();
        for (NotificacionTipoRole tipo : tiposPermitidos) {
            String key = tipo.getTipoNotificacion();
            if (!tiposMap.containsKey(key) || (!tiposMap.get(key).getEsObligatorio() && tipo.getEsObligatorio())) {
                tiposMap.put(key, tipo);
            }
        }

        // Un tipo configurado por cargo sale solo a los del cargo: sus roles
        // no cuentan, y se agrega si el usuario lo recibe por su cargo.
        Set<String> porCargo = notificacionCargoService.tiposConfigurados();
        tiposMap.keySet().removeAll(porCargo);
        List<String> propiosPorCargo = porCargo.isEmpty() ? Collections.emptyList()
                : notificacionCargoService.tiposPorUsuario(usuario.getId());
        for (String tipo : propiosPorCargo) {
            NotificacionTipoRole porSuCargo = new NotificacionTipoRole();
            porSuCargo.setTipoNotificacion(tipo);
            porSuCargo.setDescripcion(NotificacionCargoService.TIPOS_ASIGNABLES.getOrDefault(tipo, tipo));
            porSuCargo.setEsObligatorio(false);
            tiposMap.put(tipo, porSuCargo);
        }

        List<ConfiguracionNotificacionDto> resultado = new ArrayList<>();

        for (NotificacionTipoRole tipoRole : tiposMap.values()) {
            boolean habilitado = true;

            Optional<NotificacionPreferenciaUsuario> pref = preferenciaUsuarioRepository
                    .findByUsuarioIdAndTipoNotificacion(usuario.getId(), tipoRole.getTipoNotificacion());

            if (pref.isPresent()) {
                habilitado = pref.get().getHabilitado();
            }

            if (tipoRole.getEsObligatorio()) {
                habilitado = true;
            }

            resultado.add(new ConfiguracionNotificacionDto(
                    tipoRole.getTipoNotificacion(),
                    tipoRole.getDescripcion(),
                    habilitado,
                    tipoRole.getEsObligatorio()));
        }

        return resultado;
    }

    @Transactional
    public boolean actualizarPreferencia(Usuario usuario, String tipoNotificacion, Boolean habilitado) {
        if (notificacionCargoService.tieneConfiguracion(tipoNotificacion)) {
            // Por cargo nunca es obligatoria; solo la puede tocar quien la recibe.
            if (!notificacionCargoService.tiposPorUsuario(usuario.getId()).contains(tipoNotificacion)) {
                return false;
            }
            guardarPreferencia(usuario, tipoNotificacion, habilitado);
            return true;
        }
        List<Role> roles = roleService.findByUsuarioId(usuario.getId());
        List<Long> roleIds = roles.stream().map(Role::getId).collect(Collectors.toList());
        List<NotificacionTipoRole> permitidos = tipoRoleRepository.findByRoleIdIn(roleIds);

        List<NotificacionTipoRole> configsParaTipo = permitidos.stream()
                .filter(t -> t.getTipoNotificacion().equals(tipoNotificacion))
                .collect(Collectors.toList());

        if (configsParaTipo.isEmpty()) {
            return false;
        }

        boolean esObligatorio = configsParaTipo.stream().anyMatch(NotificacionTipoRole::getEsObligatorio);

        if (esObligatorio) {
            return false;
        }

        guardarPreferencia(usuario, tipoNotificacion, habilitado);
        return true;
    }

    private void guardarPreferencia(Usuario usuario, String tipoNotificacion, Boolean habilitado) {
        Optional<NotificacionPreferenciaUsuario> existente = preferenciaUsuarioRepository
                .findByUsuarioIdAndTipoNotificacion(usuario.getId(), tipoNotificacion);

        if (existente.isPresent()) {
            existente.get().setHabilitado(habilitado);
            preferenciaUsuarioRepository.save(existente.get());
        } else {
            NotificacionPreferenciaUsuario nueva = new NotificacionPreferenciaUsuario();
            nueva.setUsuario(usuario);
            nueva.setTipoNotificacion(tipoNotificacion);
            nueva.setHabilitado(habilitado);
            preferenciaUsuarioRepository.save(nueva);
        }
    }

    public boolean isNotificacionHabilitada(Long usuarioId, String tipoNotificacion) {
        Optional<NotificacionPreferenciaUsuario> pref = preferenciaUsuarioRepository
                .findByUsuarioIdAndTipoNotificacion(usuarioId, tipoNotificacion);

        if (pref.isPresent() && !pref.get().getHabilitado()) {
            return false;
        }
        return true;
    }

    /**
     * Si el tipo esta configurado por cargo, salen solo los del cargo (ver
     * {@link NotificacionCargoService}); si no, el mapa tipo → rol de siempre.
     */
    public List<Usuario> obtenerUsuariosPorTipoNotificacion(String tipoNotificacion) {
        if (notificacionCargoService.tieneConfiguracion(tipoNotificacion)) {
            List<Long> ids = notificacionCargoService.usuariosPorTipo(tipoNotificacion);
            return ids.isEmpty() ? new ArrayList<>() : usuarioRepository.findAllById(ids);
        }
        List<NotificacionTipoRole> configs = tipoRoleRepository.findByTipoNotificacion(tipoNotificacion);

        Set<Usuario> usuariosSet = new HashSet<>();

        for (NotificacionTipoRole config : configs) {
            List<UsuarioRole> usuarioRoles = usuarioRoleService.findByRoleId(config.getRole().getId());
            for (UsuarioRole ur : usuarioRoles) {
                if (ur.getUser() != null) {
                    usuariosSet.add(ur.getUser());
                }
            }
        }
        return new ArrayList<>(usuariosSet);
    }

    public Set<Long> getUsuariosConNotificacionDeshabilitada(String tipoNotificacion, List<Long> usuarioIds) {
        if (usuarioIds == null || usuarioIds.isEmpty()) {
            return Collections.emptySet();
        }
        List<NotificacionPreferenciaUsuario> prefs = preferenciaUsuarioRepository
                .findByTipoNotificacionAndUsuarioIdIn(tipoNotificacion, usuarioIds);

        return prefs.stream()
                .filter(p -> !p.getHabilitado())
                .map(p -> p.getUsuario().getId())
                .collect(Collectors.toSet());
    }
}
