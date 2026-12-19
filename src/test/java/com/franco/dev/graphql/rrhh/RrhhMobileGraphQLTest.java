package com.franco.dev.graphql.rrhh;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.Vale;
import com.franco.dev.graphql.rrhh.input.MisDatosMobileInput;
import com.franco.dev.service.financiero.AltaIdempotenteService;
import com.franco.dev.service.rrhh.RrhhMobileService;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

/** El autoservicio (#794) trabaja sobre la persona de la sesion, no sobre el usuarioId que manda el cliente. */
class RrhhMobileGraphQLTest {

    private static final BigDecimal MONTO = BigDecimal.valueOf(1000);

    @Mock private RrhhMobileService service;
    @Mock private RrhhSecurityService seg;
    @Mock private AltaIdempotenteService altaIdempotente;
    @InjectMocks private RrhhMobileGraphQL resolver;

    private AutoCloseable mocks;
    private final Usuario sesion = new Usuario();

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        sesion.setId(7L);
        when(seg.currentUsuario()).thenReturn(sesion);
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    @Test
    void elValeEsDeLaSesionYLlevaLaClave() {
        Vale vale = new Vale();
        when(service.solicitarVale(7L, 2L, MONTO, true)).thenReturn(vale);
        when(altaIdempotente.valeMobile(any(), any(), any(), any()))
                .thenAnswer(i -> ((Supplier<?>) i.getArgument(3)).get());

        assertSame(vale, resolver.solicitarValeMobile(99L, 2L, MONTO, true, "clave"));
        verify(altaIdempotente).valeMobile(eq("clave"), any(), same(sesion), any());
    }

    @Test
    void cadaDatoDelPedidoCambiaLaHuella() {
        resolver.solicitarValeMobile(99L, 2L, MONTO, true, "c");
        resolver.solicitarValeMobile(99L, 3L, MONTO, true, "c");
        resolver.solicitarValeMobile(99L, 2L, BigDecimal.TEN, true, "c");
        resolver.solicitarValeMobile(99L, 2L, MONTO, false, "c");
        ArgumentCaptor<String> huellas = ArgumentCaptor.forClass(String.class);
        verify(altaIdempotente, times(4)).valeMobile(any(), huellas.capture(), any(), any());
        Set<String> distintas = new HashSet<>(huellas.getAllValues());
        assertEquals(4, distintas.size());
    }

    @Test
    void misDatosSonLosDeLaSesion() {
        MisDatosMobileInput in = new MisDatosMobileInput();
        resolver.misDatosMobile();
        resolver.guardarMisDatosMobile(in);
        resolver.miFotoPerfilMobile();
        verify(service).miFotoPerfil(7L);
        verify(service).misDatos(7L);
        verify(service).guardarMisDatos(7L, in);
    }
}
