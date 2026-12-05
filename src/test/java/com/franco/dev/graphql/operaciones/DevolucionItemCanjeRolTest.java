package com.franco.dev.graphql.operaciones;

import com.franco.dev.domain.operaciones.Devolucion;
import com.franco.dev.domain.operaciones.DevolucionItem;
import com.franco.dev.domain.operaciones.enums.DevolucionEstado;
import com.franco.dev.graphql.operaciones.input.DevolucionInput;
import com.franco.dev.graphql.operaciones.input.DevolucionItemInput;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.operaciones.DevolucionItemService;
import com.franco.dev.service.operaciones.DevolucionService;
import com.franco.dev.service.productos.PrecioSecurityFalso;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Los datos del canje de un item (cantidad, lote y vencimiento del reingreso) mueven stock al
 * pasar a CANJEADO: se cargan con la devolucion RETIRADA y con rol de transferencia. La carga en
 * PENDIENTE sigue sin rol, pero no los toma del cliente.
 */
class DevolucionItemCanjeRolTest {

    private DevolucionItemService itemService;
    private DevolucionService devolucionService;

    private DevolucionItemGraphQL resolver(String... roles) {
        DevolucionItemGraphQL r = new ObjenesisStd().newInstance(DevolucionItemGraphQL.class);
        itemService = mock(DevolucionItemService.class);
        devolucionService = mock(DevolucionService.class);
        when(itemService.save(any())).thenAnswer(i -> i.getArgument(0));
        ReflectionTestUtils.setField(r, "service", itemService);
        ReflectionTestUtils.setField(r, "devolucionService", devolucionService);
        ReflectionTestUtils.setField(r, "seg", new TesoreriaSecurityFalso(1L, roles));
        ReflectionTestUtils.setField(r, "precioSeg", new PrecioSecurityFalso(roles));
        return r;
    }

    private static DevolucionItem item(DevolucionEstado estado) {
        Devolucion d = new Devolucion();
        d.setId(5L);
        d.setEstado(estado);
        DevolucionItem item = new DevolucionItem();
        item.setId(7L);
        item.setDevolucion(d);
        item.setCantidad(10.0);
        item.setCantidadReingresada(4.0);
        item.setLoteReingreso("L-VIEJO");
        item.setVencimientoReingreso(LocalDate.of(2027, 1, 1));
        return item;
    }

    private static DevolucionItemInput inputConCanje(Long id) {
        DevolucionItemInput input = new DevolucionItemInput();
        input.setId(id);
        input.setDevolucionId(5L);
        input.setCantidad(10.0);
        input.setCantidadReingresada(9.0);
        input.setLoteReingreso("L-NUEVO");
        input.setVencimientoReingreso("2028-01-01T12:00:00Z");
        return input;
    }

    /** Mismo criterio que ControlRolMatrizTest.esRechazo (package-private alla). */
    private static boolean esRechazo(Throwable t) {
        return t instanceof graphql.GraphQLException && t.getMessage() != null
                && t.getMessage().startsWith("No autorizado");
    }

    private static Throwable error(Runnable r) {
        try {
            r.run();
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    @Test
    void canjeSinRolSeRechazaSinGuardar() {
        DevolucionItemGraphQL r = resolver();
        when(itemService.findById(7L)).thenReturn(Optional.of(item(DevolucionEstado.RETIRADO)));

        Throwable t = error(() -> r.saveDevolucionItem(inputConCanje(7L)));

        assertTrue(esRechazo(t), "sin rol no se rechazo: " + t);
        verify(itemService, never()).save(any());
    }

    @Test
    void canjeConRolDeTransferenciaOAdminGuarda() {
        for (String rol : new String[]{"VER TRANSFERENCIA", "CREAR TRANSFERENCIA", "ADMIN"}) {
            DevolucionItemGraphQL r = resolver(rol);
            when(itemService.findById(7L)).thenReturn(Optional.of(item(DevolucionEstado.RETIRADO)));

            DevolucionItem guardado = r.saveDevolucionItem(inputConCanje(7L));

            assertEquals(9.0, guardado.getCantidadReingresada(), rol);
            assertEquals("L-NUEVO", guardado.getLoteReingreso(), rol);
        }
    }

    @Test
    void editarEnPendienteSinRolNoTomaNiConservaElCanje() {
        DevolucionItemGraphQL r = resolver();
        when(itemService.findById(7L)).thenReturn(Optional.of(item(DevolucionEstado.PENDIENTE)));

        DevolucionItem guardado = r.saveDevolucionItem(inputConCanje(7L));

        assertNull(guardado.getCantidadReingresada());
        assertNull(guardado.getLoteReingreso());
        assertNull(guardado.getVencimientoReingreso());
        assertEquals(10.0, guardado.getCantidad()); // la carga sin rol sigue andando
    }

    @Test
    void altaEnPendienteSinRolNoTomaElCanje() {
        DevolucionItemGraphQL r = resolver();
        when(devolucionService.findById(5L)).thenReturn(Optional.of(item(DevolucionEstado.PENDIENTE).getDevolucion()));

        DevolucionItem guardado = r.saveDevolucionItem(inputConCanje(null));

        assertNull(guardado.getCantidadReingresada());
        assertNull(guardado.getVencimientoReingreso());
        verify(itemService).save(any());
    }

    @Test
    void saveDevolucionConItemRetiradoSinRolSeRechaza() {
        DevolucionItemGraphQL items = resolver();
        when(itemService.findById(7L)).thenReturn(Optional.of(item(DevolucionEstado.RETIRADO)));
        DevolucionGraphQL r = new ObjenesisStd().newInstance(DevolucionGraphQL.class);
        DevolucionService cabeceras = mock(DevolucionService.class);
        when(cabeceras.save(any())).thenAnswer(i -> {
            Devolucion d = i.getArgument(0);
            d.setId(99L);
            return d;
        });
        ReflectionTestUtils.setField(r, "service", cabeceras);
        ReflectionTestUtils.setField(r, "devolucionItemGraphQL", items);
        DevolucionInput input = new DevolucionInput();
        input.setItems(Collections.singletonList(inputConCanje(7L)));

        Throwable t = error(() -> r.saveDevolucion(input));

        assertTrue(esRechazo(t), "sin rol no se rechazo: " + t);
        verify(itemService, never()).save(any());
    }
}
