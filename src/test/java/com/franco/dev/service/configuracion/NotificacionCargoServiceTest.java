package com.franco.dev.service.configuracion;

import com.franco.dev.domain.configuracion.NotificacionCargo;
import com.franco.dev.domain.empresarial.Cargo;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.repository.configuracion.NotificacionCargoRepository;
import com.franco.dev.repository.empresarial.CargoRepository;
import com.franco.dev.repository.personas.RoleRepository;
import com.franco.dev.repository.personas.UsuarioRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * Configuracion de avisos por cargo: solo los tipos del catalogo, sin
 * duplicados, y "tiene configuracion" es lo que decide si un tipo sale por
 * cargo.
 */
class NotificacionCargoServiceTest {

    private NotificacionCargoRepository repository;
    private CargoRepository cargoRepository;
    private RoleRepository roleRepository;
    private NotificacionCargoService service;
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        repository = mock(NotificacionCargoRepository.class);
        cargoRepository = mock(CargoRepository.class);
        roleRepository = mock(RoleRepository.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        service = new NotificacionCargoService(repository, cargoRepository, roleRepository,
                mock(UsuarioRepository.class), jdbcTemplate);
        Cargo cargo = new Cargo();
        cargo.setId(1L);
        when(cargoRepository.findById(1L)).thenReturn(Optional.of(cargo));
        when(repository.save(any(NotificacionCargo.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void agregar_tipoFueraDelCatalogo_falla() {
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.agregar(1L, "GASTO", null, 9L));
        assertTrue(e.getMessage().contains("no se puede asignar"), e.getMessage());
        verify(repository, never()).save(any());
    }

    /** El aviso de gasto para un cargo es GASTO_REALIZADO; GASTO sigue siendo el personal del responsable. */
    @Test
    void agregar_gastoRealizado_sePuedeAsignarAUnCargo() {
        assertEquals("GASTO_REALIZADO", service.agregar(1L, "GASTO_REALIZADO", null, 9L).getTipoNotificacion());
    }

    @Test
    void agregar_duplicado_falla() {
        when(repository.existeLinea(eq1(), eqRetiro(), isNull())).thenReturn(true);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.agregar(1L, "RETIRO", null, 9L));
        assertTrue(e.getMessage().contains("ya está asignada"), e.getMessage());
        verify(repository, never()).save(any());
    }

    @Test
    void agregar_cargoInexistente_falla() {
        assertThrows(GraphQLException.class, () -> service.agregar(2L, "RETIRO", null, 9L));
        verify(repository, never()).save(any());
    }

    @Test
    void agregar_ok_guardaSinRol() {
        NotificacionCargo guardada = service.agregar(1L, "RETIRO", null, 9L);
        ArgumentCaptor<NotificacionCargo> captor = ArgumentCaptor.forClass(NotificacionCargo.class);
        verify(repository).save(captor.capture());
        assertEquals("RETIRO", captor.getValue().getTipoNotificacion());
        assertEquals(1L, captor.getValue().getCargo().getId());
        assertNull(captor.getValue().getRole());
        assertSame(captor.getValue(), guardada);
    }

    @Test
    void agregar_conRol_guardaElRol() {
        Role role = new Role();
        role.setId(4L);
        when(roleRepository.findById(4L)).thenReturn(Optional.of(role));
        service.agregar(1L, "AJUSTE_STOCK", 4L, 9L);
        ArgumentCaptor<NotificacionCargo> captor = ArgumentCaptor.forClass(NotificacionCargo.class);
        verify(repository).save(captor.capture());
        assertEquals(4L, captor.getValue().getRole().getId());
    }

    @Test
    void salePorCargo_soloLosDelCatalogo() {
        assertTrue(NotificacionCargoService.salePorCargo("RETIRO"));
        assertFalse(NotificacionCargoService.salePorCargo("GASTO"));
        assertFalse(NotificacionCargoService.salePorCargo(null));
    }

    @Test
    void tiposPorUsuario_usaLaMismaReglaQueLosDestinatarios() {
        when(jdbcTemplate.queryForList(NotificacionCargoService.SQL_TIPOS_POR_USUARIO, String.class, 7L))
                .thenReturn(java.util.Collections.singletonList("RETIRO"));
        assertEquals(java.util.Collections.singletonList("RETIRO"), service.tiposPorUsuario(7L));
    }

    @Test
    void tieneConfiguracion_delegaEnRepo() {
        when(repository.existsByTipoNotificacion("RETIRO")).thenReturn(true);
        assertTrue(service.tieneConfiguracion("RETIRO"));
        assertFalse(service.tieneConfiguracion("AJUSTE_STOCK"));
    }

    @Test
    void catalogo_noIncluyeLasPersonales() {
        for (String personal : new String[]{"GASTO", "VENTA_CREDITO_CLIENTE", "LOGIN", "NUEVO_DISPOSITIVO",
                "RRHH_VALE_RESULTADO", "PERSONALIZADA", "MANUAL", "SISTEMA", "GENERAL"}) {
            assertFalse(NotificacionCargoService.TIPOS_ASIGNABLES.containsKey(personal), personal);
        }
        assertEquals(16, NotificacionCargoService.TIPOS_ASIGNABLES.size());
    }

    private static Long eq1() {
        return org.mockito.ArgumentMatchers.eq(1L);
    }

    private static String eqRetiro() {
        return org.mockito.ArgumentMatchers.eq("RETIRO");
    }
}
