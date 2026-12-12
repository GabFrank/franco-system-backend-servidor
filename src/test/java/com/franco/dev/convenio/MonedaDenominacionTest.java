package com.franco.dev.convenio;

import com.franco.dev.domain.financiero.Moneda;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Moneda por denominación cuando la base no tiene codigo_iso (Bodega en producción) (#746 F2b). */
class MonedaDenominacionTest {

    private static Moneda m(long id, String den, String iso) {
        Moneda x = new Moneda();
        x.setId(id);
        x.setDenominacion(den);
        x.setCodigoIso(iso);
        return x;
    }

    private static final List<Moneda> BODEGA = Arrays.asList(
            m(1, "GUARANI", null), m(2, "DOLAR", null), m(3, "REAL", null), m(4, "PESO ARG", null));

    @Test
    void cadaIsoEncuentraSuDenominacion() {
        assertEquals(1L, DeudaEmpresaService.porDenominacion(BODEGA, "PYG").getId());
        assertEquals(2L, DeudaEmpresaService.porDenominacion(BODEGA, "usd").getId());
        assertEquals(3L, DeudaEmpresaService.porDenominacion(BODEGA, "BRL").getId());
        assertEquals(4L, DeudaEmpresaService.porDenominacion(BODEGA, " ARS ").getId());
    }

    @Test
    void espaciosYMayusculasEnLaDenominacionNoImportan() {
        assertEquals(9L, DeudaEmpresaService.porDenominacion(Collections.singletonList(m(9, " dolar ", "")), "USD").getId());
    }

    @Test
    void isoDesconocidoOSinCoincidenciaDevuelveNull() {
        assertNull(DeudaEmpresaService.porDenominacion(BODEGA, "EUR"));
        assertNull(DeudaEmpresaService.porDenominacion(Collections.singletonList(m(1, "GUARANI", null)), "USD"));
        assertNull(DeudaEmpresaService.porDenominacion(BODEGA, null));
    }

    @Test
    void unaMonedaConCodigoIsoNoEntraEnLaBusquedaPorNombre() {
        // Si tuviera codigo_iso la habría encontrado la búsqueda principal; acá no se mezcla.
        assertNull(DeudaEmpresaService.porDenominacion(Collections.singletonList(m(5, "DOLAR", "USD")), "USD"));
    }

    @Test
    void dosMonedasConLaMismaDenominacionEsErrorPermanente() {
        List<Moneda> dobles = Arrays.asList(m(1, "DOLAR", null), m(7, "Dolar", null));
        ConvenioErrorPermanente e = assertThrows(ConvenioErrorPermanente.class,
                () -> DeudaEmpresaService.porDenominacion(dobles, "USD"));
        assertTrue(ConvenioErrorPermanente.es(e.getMessage()));
        assertTrue(e.getMessage().contains("codigo_iso USD"));
    }
}
