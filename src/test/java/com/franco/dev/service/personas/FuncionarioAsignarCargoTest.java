package com.franco.dev.service.personas;

import com.franco.dev.domain.empresarial.Cargo;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.repository.personas.FuncionarioRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

/**
 * Asignar un cargo a varios funcionarios a la vez (lista de Cargos): solo cambia
 * el cargo, todos o ninguno.
 */
class FuncionarioAsignarCargoTest {

    private FuncionarioRepository repository;
    private FuncionarioService service;
    private final Cargo cargo = new Cargo();

    @BeforeEach
    void setUp() {
        repository = mock(FuncionarioRepository.class);
        service = new FuncionarioService(repository, mock(UsuarioService.class), mock(ClienteService.class),
                mock(org.springframework.context.ApplicationEventPublisher.class));
        cargo.setId(3L);
        when(repository.saveAll(anyIterable())).thenAnswer(i -> i.getArgument(0));
    }

    private static Funcionario funcionario(Long id, Long cargoId) {
        Funcionario f = new Funcionario();
        f.setId(id);
        f.setActivo(true);
        if (cargoId != null) {
            Cargo c = new Cargo();
            c.setId(cargoId);
            f.setCargo(c);
        }
        return f;
    }

    @Test
    void asignaElCargoYCuentaSoloLosQueCambian() {
        Funcionario sinCargo = funcionario(1L, null);
        Funcionario otroCargo = funcionario(2L, 9L);
        Funcionario yaLoTiene = funcionario(4L, 3L);
        when(repository.findAllById(any())).thenReturn(Arrays.asList(sinCargo, otroCargo, yaLoTiene));

        int cambiados = service.asignarCargo(cargo, Arrays.asList(1L, 2L, 4L, 2L));

        assertEquals(2, cambiados);
        assertSame(cargo, sinCargo.getCargo());
        assertSame(cargo, otroCargo.getCargo());
        assertEquals(Boolean.TRUE, otroCargo.getActivo());
        verify(repository).saveAll(argThat(l -> {
            java.util.List<Funcionario> lista = new java.util.ArrayList<>();
            l.forEach(lista::add);
            return lista.size() == 2 && lista.contains(sinCargo) && lista.contains(otroCargo);
        }));
    }

    @Test
    void unIdInexistente_noGuardaNada() {
        when(repository.findAllById(any())).thenReturn(Collections.singletonList(funcionario(1L, null)));

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.asignarCargo(cargo, Arrays.asList(1L, 77L)));

        assertTrue(e.getMessage().contains("77"));
        verify(repository, never()).saveAll(any());
        verify(repository, never()).save(any());
    }

    @Test
    void listaVacia_noHaceNada() {
        assertEquals(0, service.asignarCargo(cargo, Collections.emptyList()));
        verifyNoInteractions(repository);
    }
}
