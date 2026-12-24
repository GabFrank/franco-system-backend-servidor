package com.franco.dev.graphql.personas;

import com.franco.dev.domain.empresarial.Cargo;
import com.franco.dev.service.empresarial.CargoService;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.FuncionarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Cambiar el cargo es de RRHH GESTIONAR, igual que en saveFuncionario. */
class FuncionarioAsignarCargoGraphQLTest {

    @Mock private FuncionarioService service;
    @Mock private CargoService cargoService;
    @InjectMocks private FuncionarioGraphQL resolver;

    private final Cargo cargo = new Cargo();

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        cargo.setId(3L);
        when(cargoService.findById(3L)).thenReturn(Optional.of(cargo));
    }

    private void sesion(String... roles) {
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, roles));
    }

    @Test
    void conGestionar_asigna() {
        sesion("RRHH GESTIONAR");
        List<Long> ids = Arrays.asList(1L, 2L);
        when(service.asignarCargo(cargo, ids)).thenReturn(2);

        assertEquals(2, resolver.asignarCargoFuncionarios(3L, ids));
    }

    @Test
    void soloEditarFuncionarios_rechaza() {
        sesion("EDITAR FUNCIONARIOS");
        assertThrows(RuntimeException.class, () -> resolver.asignarCargoFuncionarios(3L, Arrays.asList(1L)));
        verify(service, never()).asignarCargo(any(), any());
    }

    @Test
    void cargoInexistente_rechaza() {
        sesion("RRHH GESTIONAR");
        when(cargoService.findById(99L)).thenReturn(Optional.empty());
        assertThrows(GraphQLException.class, () -> resolver.asignarCargoFuncionarios(99L, Arrays.asList(1L)));
        verify(service, never()).asignarCargo(any(), any());
    }
}
