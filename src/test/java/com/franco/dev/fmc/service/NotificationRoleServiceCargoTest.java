package com.franco.dev.fmc.service;

import com.franco.dev.domain.configuracion.NotificacionTipoRole;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.personas.UsuarioRole;
import com.franco.dev.graphql.configuracion.model.ConfiguracionNotificacionDto;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Los avisos del catalogo salen solo a los cargos que los tengan asignados:
 * tener un rol sin el cargo no alcanza, ni siquiera cuando el aviso todavia no
 * tiene ningun cargo. Los tipos fuera del catalogo siguen saliendo por rol.
 */
class NotificationRoleServiceCargoTest {

    private NotificacionCargoService cargoService;
    private RoleService roleService;
    private UsuarioRoleService usuarioRoleService;
    private NotificationRoleService roleResolver;
    private NotificacionPreferenciaService preferenciaService;
    private NotificacionTipoRoleRepository tipoRoleRepository;
    private UsuarioRepository usuarioRepository;
    private com.franco.dev.repository.configuracion.NotificacionPreferenciaUsuarioRepository preferenciaUsuarioRepository;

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
        ReflectionTestUtils.setField(roleResolver, "notificacionCargoService", cargoService);

        preferenciaService = new NotificacionPreferenciaService();
        ReflectionTestUtils.setField(preferenciaService, "tipoRoleRepository", tipoRoleRepository);
        ReflectionTestUtils.setField(preferenciaService, "usuarioRoleService", usuarioRoleService);
        ReflectionTestUtils.setField(preferenciaService, "notificacionCargoService", cargoService);
        ReflectionTestUtils.setField(preferenciaService, "usuarioRepository", usuarioRepository);
        preferenciaUsuarioRepository = mock(com.franco.dev.repository.configuracion.NotificacionPreferenciaUsuarioRepository.class);
        ReflectionTestUtils.setField(preferenciaService, "preferenciaUsuarioRepository", preferenciaUsuarioRepository);
        ReflectionTestUtils.setField(preferenciaService, "roleService", roleService);
        when(preferenciaUsuarioRepository.findByUsuarioIdAndTipoNotificacion(any(), anyString()))
                .thenReturn(Optional.empty());
    }

    // ---- Preferencias (#I1): quien recibe un tipo por cargo lo ve y lo puede apagar ----

    @Test
    void listado_tipoPorCargo_apareceAunqueSusRolesNoLoTengan() {
        when(roleService.findByUsuarioId(5L)).thenReturn(Collections.emptyList());
        when(tipoRoleRepository.findByRoleIdIn(anyList())).thenReturn(Collections.emptyList());
        when(cargoService.tiposPorUsuario(5L)).thenReturn(Collections.singletonList("AJUSTE_STOCK"));

        List<ConfiguracionNotificacionDto> conf = preferenciaService.obtenerConfiguracionesPorUsuario(usuario(5L));

        assertEquals(1, conf.size());
        assertEquals("AJUSTE_STOCK", conf.get(0).getTipo());
        assertEquals("Ajuste de stock", conf.get(0).getDescripcion());
        assertEquals(Boolean.TRUE, conf.get(0).getHabilitado());
        assertEquals(Boolean.FALSE, conf.get(0).getEsObligatorio());
    }

    @Test
    void listado_tipoConfiguradoPorCargo_sinElCargo_noAparecePorSuRol() {
        when(roleService.findByUsuarioId(5L)).thenReturn(Collections.singletonList(role(25L, "ADMIN")));
        NotificacionTipoRole porRol = new NotificacionTipoRole();
        porRol.setRole(role(25L, "ADMIN"));
        porRol.setTipoNotificacion("AJUSTE_STOCK");
        porRol.setEsObligatorio(false);
        when(tipoRoleRepository.findByRoleIdIn(anyList())).thenReturn(Collections.singletonList(porRol));
        when(cargoService.tiposPorUsuario(5L)).thenReturn(Collections.emptyList());

        assertTrue(preferenciaService.obtenerConfiguracionesPorUsuario(usuario(5L)).isEmpty());
    }

    @Test
    void actualizar_tipoPorCargo_permiteApagar() {
        when(roleService.findByUsuarioId(5L)).thenReturn(Collections.emptyList());
        when(tipoRoleRepository.findByRoleIdIn(anyList())).thenReturn(Collections.emptyList());
        when(cargoService.tiposPorUsuario(5L)).thenReturn(Collections.singletonList("AJUSTE_STOCK"));

        assertTrue(preferenciaService.actualizarPreferencia(usuario(5L), "AJUSTE_STOCK", false));
        verify(preferenciaUsuarioRepository).save(argThat(p -> Boolean.FALSE.equals(p.getHabilitado())
                && "AJUSTE_STOCK".equals(p.getTipoNotificacion())));
    }

    @Test
    void actualizar_tipoPorCargo_sinElCargo_rechaza() {
        when(roleService.findByUsuarioId(5L)).thenReturn(Collections.emptyList());
        when(tipoRoleRepository.findByRoleIdIn(anyList())).thenReturn(Collections.emptyList());
        when(cargoService.tiposPorUsuario(5L)).thenReturn(Collections.emptyList());

        assertFalse(preferenciaService.actualizarPreferencia(usuario(5L), "AJUSTE_STOCK", false));
        verify(preferenciaUsuarioRepository, never()).save(any());
    }

    @Test
    void conConfiguracion_usaCargoEIgnoraRoles() {
        when(cargoService.usuariosPorTipo("RETIRO")).thenReturn(Arrays.asList(5L, 7L));

        List<Long> ids = roleResolver.getUserIdsParaTipo("RETIRO");

        assertEquals(Arrays.asList(5L, 7L), ids);
        verify(roleService, never()).findByNombre(anyString());
    }

    @Test
    void sinCargoAsignado_noLeLlegaANadieAunqueTenganElRol() {
        for (String tipo : NotificacionCargoService.TIPOS_ASIGNABLES.keySet()) {
            when(cargoService.usuariosPorTipo(tipo)).thenReturn(Collections.emptyList());
            when(tipoRoleRepository.findByTipoNotificacion(tipo)).thenReturn(Collections.singletonList(porAdmin(tipo)));

            assertTrue(roleResolver.getUserIdsParaTipo(tipo).isEmpty(), tipo);
            assertTrue(preferenciaService.obtenerUsuariosPorTipoNotificacion(tipo).isEmpty(), tipo);
        }
    }

    private static NotificacionTipoRole porAdmin(String tipo) {
        NotificacionTipoRole config = new NotificacionTipoRole();
        config.setRole(role(25L, "ADMIN"));
        config.setTipoNotificacion(tipo);
        config.setEsObligatorio(false);
        return config;
    }

    @Test
    void listado_sinCargoAsignado_elRolNoAlcanzaParaVerlo() {
        when(roleService.findByUsuarioId(5L)).thenReturn(Collections.singletonList(role(25L, "ADMIN")));
        when(tipoRoleRepository.findByRoleIdIn(anyList()))
                .thenReturn(Arrays.asList(porAdmin("AJUSTE_STOCK"), porAdmin("GASTO")));
        when(cargoService.tiposPorUsuario(5L)).thenReturn(Collections.emptyList());

        List<ConfiguracionNotificacionDto> conf = preferenciaService.obtenerConfiguracionesPorUsuario(usuario(5L));

        assertEquals(Collections.singletonList("GASTO"),
                conf.stream().map(ConfiguracionNotificacionDto::getTipo).collect(Collectors.toList()));
    }

    @Test
    void preferencia_conConfiguracion_devuelveUsuariosDelCargo() {
        when(cargoService.usuariosPorTipo("RRHH_SOLICITUD")).thenReturn(Arrays.asList(5L, 7L));
        when(usuarioRepository.findAllById(Arrays.asList(5L, 7L))).thenReturn(Arrays.asList(usuario(5L), usuario(7L)));

        List<Usuario> usuarios = preferenciaService.obtenerUsuariosPorTipoNotificacion("RRHH_SOLICITUD");

        assertEquals(Arrays.asList(5L, 7L), ids(usuarios));
        verify(tipoRoleRepository, never()).findByTipoNotificacion(anyString());
    }

    @Test
    void preferencia_tipoFueraDelCatalogo_sigueSaliendoPorRol() {
        NotificacionTipoRole config = new NotificacionTipoRole();
        config.setRole(role(25L, "ADMIN"));
        when(tipoRoleRepository.findByTipoNotificacion("GASTO")).thenReturn(Collections.singletonList(config));

        List<Usuario> usuarios = preferenciaService.obtenerUsuariosPorTipoNotificacion("GASTO");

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
