package com.franco.dev.graphql.activos;

import com.franco.dev.domain.activos.Inmueble;
import com.franco.dev.domain.activos.Mueble;
import com.franco.dev.domain.activos.Vehiculo;
import com.franco.dev.domain.activos.enums.TipoEnte;
import com.franco.dev.graphql.activos.input.InmuebleInput;
import com.franco.dev.graphql.activos.input.MuebleInput;
import com.franco.dev.graphql.activos.input.VehiculoInput;
import com.franco.dev.graphql.equipos.EquipoGraphQL;
import com.franco.dev.graphql.equipos.input.EquipoInput;
import com.franco.dev.service.activos.EnteService;
import com.franco.dev.service.activos.InmuebleService;
import com.franco.dev.service.activos.MuebleService;
import com.franco.dev.service.activos.VehiculoService;
import com.franco.dev.service.equipos.EquipoService;
import com.franco.dev.service.financiero.ActivoFinancieroSyncFacade;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * #721: guardar un vehiculo, mueble, inmueble o equipo no era atomico. El bien y su ente se
 * guardaban en una transaccion y el sync financiero en otra; si el sync fallaba, el bien quedaba
 * guardado, el usuario veia «No se pudo guardar» y reintentar desde el dialogo (con id null)
 * creaba otro bien. Ahora los tres pasos van en una sola transaccion: si el sync falla, se
 * deshace todo.
 */
class ActivoGuardadoAtomicoTest {

    @Mock private PlatformTransactionManager txManager;
    @Mock private TesoreriaSecurityService seg;
    @Mock private EnteService enteService;
    @Mock private ActivoFinancieroSyncFacade sync;
    @Mock private VehiculoService vehiculoService;
    @Mock private MuebleService muebleService;
    @Mock private InmuebleService inmuebleService;
    @Mock private EquipoService equipoService;

    @InjectMocks private VehiculoGraphQL vehiculoGraphQL;
    @InjectMocks private MuebleGraphQL muebleGraphQL;
    @InjectMocks private InmuebleGraphQL inmuebleGraphQL;
    @InjectMocks private EquipoGraphQL equipoGraphQL;

    private AutoCloseable mocks;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(vehiculoService.save(any())).thenAnswer(inv -> conId((Vehiculo) inv.getArgument(0)));
        when(muebleService.save(any())).thenAnswer(inv -> {
            Mueble m = inv.getArgument(0);
            m.setId(20L);
            return m;
        });
        when(inmuebleService.save(any())).thenAnswer(inv -> {
            Inmueble i = inv.getArgument(0);
            i.setId(30L);
            return i;
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    private static Vehiculo conId(Vehiculo v) {
        v.setId(10L);
        return v;
    }

    private void syncFalla() {
        doThrow(new RuntimeException("violates foreign key constraint moneda"))
                .when(sync).sync(any(), anyLong(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    private void seDeshizoTodo() {
        verify(txManager).rollback(any());
        verify(txManager, never()).commit(any());
    }

    @Test
    void vehiculoSiFallaElSyncSeDeshaceElGuardado() {
        syncFalla();
        VehiculoInput input = new VehiculoInput();
        input.setChapa("ABC123");
        input.setSituacionPago("PAGANDO");

        GraphQLException err = assertThrows(GraphQLException.class, () -> vehiculoGraphQL.saveVehiculo(input));

        assertTrue(err.getMessage().startsWith("No se pudo guardar el vehículo"));
        verify(vehiculoService).save(any());
        seDeshizoTodo();
    }

    @Test
    void vehiculoGuardaBienEnteYSyncDentroDeLaMismaTransaccion() {
        VehiculoInput input = new VehiculoInput();
        input.setChapa("ABC123");
        input.setSituacionPago("PAGANDO");

        Vehiculo guardado = vehiculoGraphQL.saveVehiculo(input);

        assertEquals(10L, guardado.getId());
        InOrder orden = inOrder(txManager, vehiculoService, enteService, sync);
        orden.verify(txManager).getTransaction(any());
        orden.verify(vehiculoService).save(any());
        orden.verify(enteService).ensureEnteForReferencia(eq(TipoEnte.VEHICULO), eq(10L), any(), any());
        orden.verify(sync).sync(eq(TipoEnte.VEHICULO), eq(10L), eq("PAGANDO"),
                any(), any(), any(), any(), any(), any(), any(), any(), any());
        orden.verify(txManager).commit(any());
        verify(txManager, never()).rollback(any());
    }

    @Test
    void muebleSiFallaElSyncSeDeshaceElGuardado() {
        syncFalla();
        MuebleInput input = new MuebleInput();
        input.setDescripcion("ESCRITORIO");
        input.setSituacionPago("PAGANDO");

        GraphQLException err = assertThrows(GraphQLException.class, () -> muebleGraphQL.saveMueble(input));

        assertTrue(err.getMessage().startsWith("No se pudo guardar el mueble"));
        verify(muebleService).save(any());
        seDeshizoTodo();
    }

    @Test
    void inmuebleSiFallaElSyncSeDeshaceElGuardado() {
        syncFalla();
        InmuebleInput input = new InmuebleInput();
        input.setNombreAsignado("DEPOSITO");
        input.setSituacionPago("PAGANDO");

        GraphQLException err = assertThrows(GraphQLException.class, () -> inmuebleGraphQL.saveInmueble(input));

        assertTrue(err.getMessage().startsWith("No se pudo guardar el inmueble"));
        verify(inmuebleService).save(any());
        seDeshizoTodo();
    }

    @Test
    void equipoSiFallaElSyncSeDeshaceElGuardado() {
        when(equipoService.guardarDesdeInput(any())).thenThrow(new RuntimeException("monto invalido"));

        GraphQLException err = assertThrows(GraphQLException.class,
                () -> equipoGraphQL.saveEquipo(new EquipoInput()));

        assertTrue(err.getMessage().startsWith("No se pudo guardar el equipo"));
        seDeshizoTodo();
    }

    @Test
    void siFallaElCommitTambienLlegaComoNoSePudoGuardar() {
        doThrow(new org.springframework.transaction.TransactionSystemException("commit"))
                .when(txManager).commit(any());
        VehiculoInput input = new VehiculoInput();
        input.setChapa("ABC123");

        GraphQLException err = assertThrows(GraphQLException.class, () -> vehiculoGraphQL.saveVehiculo(input));

        assertTrue(err.getMessage().startsWith("No se pudo guardar el vehículo"));
    }
}
