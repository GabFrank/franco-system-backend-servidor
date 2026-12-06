package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.graphql.financiero.input.VentaCreditoInput;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.financiero.VentaCreditoService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** #717: los dos finalizar piden COBRAR CONVENIO y ya no tapan el error real. */
class VentaCreditoFinalizarTest {

    private final VentaCreditoService service = mock(VentaCreditoService.class);

    private VentaCreditoGraphQL resolver(String... roles) {
        VentaCreditoGraphQL r = new ObjenesisStd().newInstance(VentaCreditoGraphQL.class);
        ReflectionTestUtils.setField(r, "seg", new TesoreriaSecurityFalso(1L, roles));
        ReflectionTestUtils.setField(r, "service", service);
        return r;
    }

    private static VentaCreditoInput input(long id, long sucursalId) {
        VentaCreditoInput in = new VentaCreditoInput();
        in.setId(id);
        in.setSucursalId(sucursalId);
        return in;
    }

    @Test
    void verUsuariosYaNoAlcanzaParaCobrarTodo() {
        VentaCreditoGraphQL r = resolver("VER USUARIOS");
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> r.finalizarVentaCreditos(Collections.singletonList(input(1L, 2L))));
        assertTrue(e.getMessage().contains("COBRAR CONVENIO"), e.getMessage());
        verifyNoInteractions(service);
    }

    @Test
    void conCobrarConvenioFinalizaLaVentaIndividual() {
        VentaCredito vc = new VentaCredito();
        vc.setEstado(EstadoVentaCredito.ABIERTO);
        when(service.findByIdAndSucursalId(1L, 2L)).thenReturn(vc);
        assertTrue(resolver("COBRAR CONVENIO").finalizarVentaCredito(1L, 2L));
        assertEquals(EstadoVentaCredito.FINALIZADO, vc.getEstado());
        assertNotNull(vc.getFechaCobro());
        verify(service).save(vc);
    }

    @Test
    void ventaInexistenteDiceNoEncontrada() {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> resolver("COBRAR CONVENIO").finalizarVentaCredito(1L, 2L));
        assertEquals("Venta credito no encontrada", e.getMessage());
    }

    @Test
    void elErrorAlGuardarLlegaConSuMotivo() {
        when(service.findByIdAndSucursalId(1L, 2L)).thenReturn(new VentaCredito());
        when(service.save(any())).thenThrow(new RuntimeException("envoltorio", new IllegalStateException("sin conexion")));
        GraphQLException uno = assertThrows(GraphQLException.class,
                () -> resolver("COBRAR CONVENIO").finalizarVentaCredito(1L, 2L));
        assertEquals("No se pudo finalizar la venta: sin conexion", uno.getMessage());
        GraphQLException varios = assertThrows(GraphQLException.class,
                () -> resolver("COBRAR CONVENIO").finalizarVentaCreditos(Collections.singletonList(input(1L, 2L))));
        assertEquals("No se pudo finalizar las ventas: sin conexion", varios.getMessage());
    }
}
