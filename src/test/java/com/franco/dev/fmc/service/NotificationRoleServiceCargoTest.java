package com.franco.dev.fmc.service;

import com.franco.dev.domain.configuracion.NotificacionTipoRole;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.personas.UsuarioRole;
import com.franco.dev.repository.configuracion.NotificacionTipoRoleRepository;
import com.franco.dev.repository.personas.UsuarioRepository;
import com.franco.dev.service.configuracion.NotificacionCargoService;
import com.franco.dev.service.configuracion.NotificacionPreferenciaService;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioRoleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Un tipo configurado por cargo sale solo a los del cargo (los roles viejos
 * no cuentan); sin configuracion, los destinatarios siguen saliendo por rol.
 */
class NotificationRoleServiceCargoTest {

    private NotificacionCargoService cargoService;
    private RoleService roleService;
    private UsuarioRoleService usuarioRoleService;
    private NotificationRoleService roleResolver;
    private NotificacionPreferenciaService preferenciaService;
    private NotificacionTipoRoleRepository tipoRoleRepository;
    private UsuarioRepository usuarioRepository;

    @BeforeEach
    void setUp() {
        cargoService = mock(NotificacionCargoService.class);
        roleService = mock(RoleService.class);
        usuarioRoleService = mock(UsuarioRoleService.class);
        tipoRoleRepository = mock(NotificacionTipoRoleRepository.class);
        usuarioRepository = mock(UsuarioRepository.class);

        Role admin = role(25L, "ADMIN");
        when(roleService.findByNombre("ADMIN")).thenReturn(admin);
        when(usuarioRoleService.findByRoleId(25L)).thenReturn(Arrays.asList(usuarioRole(1L), usuarioRole(2L)));

        roleResolver = new NotificationRoleService();
        ReflectionTestUtils.setField(roleResolver, "roleService", roleService);
        ReflectionTestUtils.setField(roleResolver, "usuarioRoleService", usuarioRoleService);
        ReflectionTestUtils.setField(roleResolver, "notificacionCargoService", cargoService);

        preferenciaService = new NotificacionPreferenciaService();
        ReflectionTestUtils.setField(preferenciaService, "tipoRoleRepository", tipoRoleRepository);
        ReflectionTestUtils.setField(preferenciaService, "usuarioRoleService", usuarioRoleService);
        ReflectionTestUtils.setField(preferenciaService, "notificacionCargoService", cargoService);
        ReflectionTestUtils.setField(preferenciaService, "usuarioRepository", usuarioRepository);
    }

    @Test
    void conConfiguracion_usaCargoEIgnoraRoles() {
        when(cargoService.tieneConfiguracion("RETIRO")).thenReturn(true);
        when(cargoService.usuariosPorTipo("RETIRO")).thenReturn(Arrays.asList(5L, 7L));

        List<Long> ids = roleResolver.getUserIdsParaTipo("RETIRO", Collections.singletonList("ADMIN"));

        assertEquals(Arrays.asList(5L, 7L), ids);
        verify(roleService, never()).findByNombre(anyString());
    }

    @Test
    void sinConfiguracion_usaRoles() {
        when(cargoService.tieneConfiguracion("RETIRO")).thenReturn(false);

        List<Long> ids = roleResolver.getUserIdsParaTipo("RETIRO", Collections.singletonList("ADMIN"));

        assertEquals(new HashSet<>(Arrays.asList(1L, 2L)), new HashSet<>(ids));
        verify(cargoService, never()).usuariosPorTipo(anyString());
    }

    @Test
    void preferencia_conConfiguracion_devuelveUsuariosDelCargo() {
        when(cargoService.tieneConfiguracion("RRHH_SOLICITUD")).thenReturn(true);
        when(cargoService.usuariosPorTipo("RRHH_SOLICITUD")).thenReturn(Arrays.asList(5L, 7L));
        when(usuarioRepository.findAllById(Arrays.asList(5L, 7L))).thenReturn(Arrays.asList(usuario(5L), usuario(7L)));

        List<Usuario> usuarios = preferenciaService.obtenerUsuariosPorTipoNotificacion("RRHH_SOLICITUD");

        assertEquals(Arrays.asList(5L, 7L), ids(usuarios));
        verify(tipoRoleRepository, never()).findByTipoNotificacion(anyString());
    }

    @Test
    void preferencia_sinConfiguracion_usaNotificacionTipoRole() {
        when(cargoService.tieneConfiguracion("RRHH_SOLICITUD")).thenReturn(false);
        NotificacionTipoRole config = new NotificacionTipoRole();
        config.setRole(role(25L, "ADMIN"));
        when(tipoRoleRepository.findByTipoNotificacion("RRHH_SOLICITUD")).thenReturn(Collections.singletonList(config));

        List<Usuario> usuarios = preferenciaService.obtenerUsuariosPorTipoNotificacion("RRHH_SOLICITUD");

        assertEquals(new HashSet<>(Arrays.asList(1L, 2L)), new HashSet<>(ids(usuarios)));
    }

    private static List<Long> ids(List<Usuario> usuarios) {
        return usuarios.stream().map(Usuario::getId).collect(Collectors.toList());
    }

    private static Role role(Long id, String nombre) {
        Role r = new Role();
        r.setId(id);
        r.setNombre(nombre);
        return r;
    }

    private static Usuario usuario(Long id) {
        Usuario u = new Usuario();
        u.setId(id);
        return u;
    }

    private static UsuarioRole usuarioRole(Long usuarioId) {
        UsuarioRole ur = new UsuarioRole();
        ur.setUser(usuario(usuarioId));
        return ur;
    }
}
