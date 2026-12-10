package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.PreGasto;
import com.franco.dev.domain.financiero.enums.EstadoPreGasto;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.graphql.financiero.input.PreGastoDetalleFinanzasInput;
import com.franco.dev.graphql.financiero.input.PreGastoInput;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.financiero.PreGastoDetalleFinanzasService;
import com.franco.dev.service.financiero.PreGastoEnteValidationService;
import com.franco.dev.service.financiero.PreGastoService;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.PersonaService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Date;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * savePreGasto (issue #177). Los tres clientes (desktop, PWA, frc-mobile) solo la usan para CREAR y nunca mandan
 * estado ni datos de aprobacion. Con un id reescribia la solicitud entera con lo que mandara el cliente: cualquier
 * logueado podia dejarse un gasto AUTORIZADO salteando autorizarPreGasto (ANALISIS DE CAJA).
 */
@ExtendWith(MockitoExtension.class)
class PreGastoSaveSeguridadTest {

    @Mock private PreGastoService service;
    @Mock private PersonaService personaService;
    @Mock private SucursalService sucursalService;
    @Mock private MonedaService monedaService;
    @Mock private PreGastoDetalleFinanzasService preGastoDetalleFinanzasService;
    @Mock private PreGastoEnteValidationService preGastoEnteValidationService;
    @InjectMocks private PreGastoGraphQL resolver;

    @BeforeEach
    void armar() {
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(9L, "VENTA TOUCH"));
        lenient().when(sucursalService.findById(anyLong())).thenReturn(Optional.of(new Sucursal()));
        lenient().when(service.save(any())).thenAnswer(i -> {
            PreGasto p = i.getArgument(0);
            if (p.getId() == null) p.setId(77L);
            return p;
        });
        lenient().when(personaService.findById(anyLong())).thenAnswer(i -> {
            Persona p = new Persona();
            p.setId(i.getArgument(0));
            return Optional.of(p);
        });
        lenient().when(preGastoDetalleFinanzasService.findByPreGastoIdAndSucursalId(anyLong(), anyLong()))
                .thenReturn(Collections.emptyList());
        lenient().when(monedaService.findById(anyLong())).thenReturn(Optional.empty());
    }

    /** Lo que manda la PWA (construirPreGastoInput) al crear una solicitud. */
    private static PreGastoInput comoLaPwa() {
        PreGastoInput in = new PreGastoInput();
        in.setSucursalId(3L);
        in.setSucursalCajaId(3L);
        in.setFuncionarioId(15L);
        in.setTipoGastoId(null);
        in.setNivelUrgencia("NORMAL");
        in.setDescripcion("COMBUSTIBLE");
        PreGastoDetalleFinanzasInput f = new PreGastoDetalleFinanzasInput();
        f.setMonto(new BigDecimal("150000"));
        f.setMonedaId(1L);
        f.setFormaPago("EFECTIVO");
        in.setFinanzas(Collections.singletonList(f));
        return in;
    }

    private PreGasto guardadoPrimero() {
        ArgumentCaptor<PreGasto> c = ArgumentCaptor.forClass(PreGasto.class);
        verify(service, atLeastOnce()).save(c.capture());
        return c.getAllValues().get(0);
    }

    @Test
    void alta_comoHoy_igualQueAntes() {
        PreGasto p = resolver.savePreGasto(comoLaPwa());
        PreGasto g = guardadoPrimero();
        assertEquals(3L, g.getSucursalId());
        assertEquals(15L, g.getFuncionario().getId());
        assertEquals("COMBUSTIBLE", g.getDescripcion());
        assertEquals(new BigDecimal("150000"), p.getMontoSolicitado());
        assertNull(g.getEstado()); // lo pone PreGastoService.save: PENDIENTE
    }

    @Test
    void alta_ignoraEstadoYAutorizacionDelInput() {
        PreGastoInput in = comoLaPwa();
        in.setEstado(EstadoPreGasto.AUTORIZADO);
        in.setAutorizadoPorId(5L);
        in.setMontoRetirado(new BigDecimal("900000"));
        in.setMotivoRechazo("x");
        in.setCreadoEn(new Date(0));

        resolver.savePreGasto(in);

        PreGasto g = guardadoPrimero();
        assertNull(g.getEstado());
        assertNull(g.getAutorizadoPor());
        assertNull(g.getMontoRetirado());
        assertNull(g.getMotivoRechazo());
        assertNull(g.getCreadoEn());
    }

    @Test
    void conId_seRechazaSinGuardar() {
        PreGastoInput in = comoLaPwa();
        in.setId(1L);
        in.setEstado(EstadoPreGasto.AUTORIZADO);
        GraphQLException e = assertThrows(GraphQLException.class, () -> resolver.savePreGasto(in));
        assertTrue(e.getMessage().contains("no se edita"), e.getMessage());
        verifyNoInteractions(service, personaService, preGastoDetalleFinanzasService);
    }

    @Test
    void conId_tambienParaAdmin() {
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(1L, "ADMIN"));
        PreGastoInput in = comoLaPwa();
        in.setId(1L);
        assertThrows(GraphQLException.class, () -> resolver.savePreGasto(in));
        verifyNoInteractions(service);
    }
}
