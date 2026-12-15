package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.ConfiguracionMonedaModulo;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.enums.ModuloMoneda;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/** #745: qué moneda de salida pide un reporte y con qué datos de costeo. */
class MonedaDeSalidaServiceTest {

    private static final LocalDateTime DESDE = LocalDateTime.of(2026, 12, 2, 0, 0);

    private MonedaService monedaService;
    private MonedaModuloLector lector;
    private CotizacionService cotizacionService;
    private MonedaDeSalidaService service;
    private Moneda guarani;
    private Moneda dolar;

    @BeforeEach
    void setUp() {
        monedaService = mock(MonedaService.class);
        lector = mock(MonedaModuloLector.class);
        cotizacionService = mock(CotizacionService.class);
        service = new MonedaDeSalidaService(monedaService, lector, cotizacionService, null);

        guarani = new Moneda();
        guarani.setId(1L);
        guarani.setDenominacion("GUARANI");
        guarani.setCodigoIso("PYG");
        dolar = MonedaDeSalidaTest.dolar();

        when(monedaService.findById(1L)).thenReturn(Optional.of(guarani));
        when(monedaService.findById(3L)).thenReturn(Optional.of(dolar));
        when(monedaService.findById(99L)).thenReturn(Optional.empty());
        when(lector.empresa()).thenReturn(guarani);
        when(lector.filaGlobal(eq(ModuloMoneda.COSTOS), isNull())).thenReturn(Optional.empty());
    }

    @Test
    void sinMonedaOLaDeLaEmpresaEsElReporteDeSiempre() {
        assertFalse(service.resolver(null).isPresent());
        assertFalse(service.resolver(1L).isPresent());
        verifyNoInteractions(cotizacionService);
    }

    @Test
    void monedaInexistenteAvisa() {
        assertThrows(GraphQLException.class, () -> service.resolver(99L));
    }

    @Test
    void sinCosteoEnEsaMonedaConvierteConLaCotizacionDeCadaVenta() {
        when(lector.filaGlobal(eq(ModuloMoneda.COSTOS), isNull())).thenReturn(Optional.of(fila(guarani, null)));

        MonedaDeSalida s = service.resolver(3L).orElseThrow(AssertionError::new);

        assertEquals(3L, s.getMonedaId());
        assertEquals(MonedaDeSalida.SIN_COSTEO, s.getCosteoDesde());
        assertEquals(0, s.getPartida().signum());
    }

    @Test
    void conCosteoEnEsaMonedaUsaSuVigenciaYLaPartidaGuardada() {
        when(lector.filaGlobal(eq(ModuloMoneda.COSTOS), isNull()))
                .thenReturn(Optional.of(fila(dolar, new BigDecimal("7650"))));

        MonedaDeSalida s = service.resolver(3L).orElseThrow(AssertionError::new);

        assertEquals(DESDE, s.getCosteoDesde());
        assertEquals(0, new BigDecimal("7650").compareTo(s.getPartida()));
        verifyNoInteractions(cotizacionService);
    }

    @Test
    void sinPartidaGuardadaTomaLaDeComprasDeLaVigencia() {
        when(lector.filaGlobal(eq(ModuloMoneda.COSTOS), isNull())).thenReturn(Optional.of(fila(dolar, null)));
        when(cotizacionService.paraCompra(dolar, DESDE)).thenReturn(Optional.of(new BigDecimal("7600")));

        MonedaDeSalida s = service.resolver(3L).orElseThrow(AssertionError::new);

        assertEquals(0, new BigDecimal("7600").compareTo(s.getPartida()));
    }

    @Test
    void empresaQueNoEsGuaraniNoConvierte() {
        Moneda real = new Moneda();
        real.setId(2L);
        real.setDenominacion("REAL");
        real.setCodigoIso("BRL");
        when(lector.empresa()).thenReturn(real);

        assertThrows(GraphQLException.class, () -> service.resolver(3L));
    }

    private static ConfiguracionMonedaModulo fila(Moneda moneda, BigDecimal partida) {
        ConfiguracionMonedaModulo f = new ConfiguracionMonedaModulo();
        f.setModulo(ModuloMoneda.COSTOS);
        f.setMoneda(moneda);
        f.setVigenteDesde(DESDE);
        f.setCotizacionPartida(partida);
        return f;
    }
}
