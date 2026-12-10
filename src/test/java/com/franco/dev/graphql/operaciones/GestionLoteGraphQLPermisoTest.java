package com.franco.dev.graphql.operaciones;

import com.franco.dev.graphql.operaciones.input.AjusteStockLoteInput;
import com.franco.dev.graphql.operaciones.input.ReasignarLoteInput;
import com.franco.dev.service.operaciones.AjusteStockLoteService;
import com.franco.dev.service.operaciones.InventarioSecurityFalso;
import com.franco.dev.service.operaciones.InventarioSecurityService;
import com.franco.dev.service.operaciones.LoteService;
import com.franco.dev.service.operaciones.ReasignacionLoteService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Gestion de lotes (issue #177): las mismas acciones que el desktop muestra solo con EDITAR PRODUCTOS
 * (list-producto y lotes-producto-dialog) exigen ese rol en el central, igual que ajustarStockLote
 * y cambiarEstadoLote. La version en lista del ajuste lo salteaba.
 */
@ExtendWith(MockitoExtension.class)
class GestionLoteGraphQLPermisoTest {

    @Mock private LoteService loteService;
    @Mock private AjusteStockLoteService ajusteStockLoteService;
    @Mock private ReasignacionLoteService reasignacionLoteService;
    @Mock private UsuarioService usuarioService;
    @InjectMocks private MovimientoStockLoteGraphQL graphQL;

    private void roles(String... roles) {
        ReflectionTestUtils.setField(graphQL, "seg", new InventarioSecurityFalso(roles));
    }

    private List<Executable> lasSeis() {
        return List.of(
                () -> graphQL.reasignarLote(new ReasignarLoteInput()),
                () -> graphQL.archivarLote(1L, "motivo", null),
                () -> graphQL.desarchivarLote(1L),
                () -> graphQL.eliminarLote(1L, "motivo", null),
                () -> graphQL.restaurarLote(1L),
                () -> graphQL.ajustarStockLoteLista(Collections.singletonList(new AjusteStockLoteInput())));
    }

    @Test
    void sinRol_rechaza_yNoTocaNingunServicio() {
        roles("VER PRODUCTOS", "PARTICIPAR DEL INVENTARIO");
        for (Executable e : lasSeis()) {
            assertThrows(GraphQLException.class, e);
        }
        verifyNoInteractions(loteService, ajusteStockLoteService, reasignacionLoteService, usuarioService);
    }

    @Test
    void conEditarProductos_pasa() {
        roles(InventarioSecurityService.EDITAR_PRODUCTOS);
        for (Executable e : lasSeis()) {
            assertDoesNotThrow(e);
        }
    }

    @Test
    void rolAdmin_pasa() {
        roles(InventarioSecurityService.ADMIN);
        for (Executable e : lasSeis()) {
            assertDoesNotThrow(e);
        }
    }
}
