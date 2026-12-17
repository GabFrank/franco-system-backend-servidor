package com.franco.dev.service.rrhh.builder;

import com.franco.dev.domain.personas.Persona;
import com.franco.dev.service.rrhh.builder.DatosFuncionario.Dato;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DatosFuncionarioTest {

    private static Persona completa() {
        Persona p = new Persona();
        p.setDocumento("4043581");
        p.setNacimiento(LocalDateTime.of(1990, 5, 20, 0, 0));
        p.setSexo("F");
        p.setDireccion("CALLE 1");
        p.setTelefono("0981123456");
        return p;
    }

    @Test
    void completaNoLeFaltaNada() {
        assertTrue(DatosFuncionario.faltantes(completa(), true).isEmpty());
    }

    @Test
    void sinPersonaOVaciaLeFaltaTodo() {
        List<Dato> todos = Arrays.asList(Dato.values());
        assertEquals(todos, DatosFuncionario.faltantes(null, false));
        Persona blancos = new Persona();
        blancos.setDocumento(" ");
        blancos.setSexo("");
        assertEquals(todos, DatosFuncionario.faltantes(blancos, false));
    }

    @Test
    void soloLaUbicacion() {
        assertEquals(Collections.singletonList(Dato.UBICACION), DatosFuncionario.faltantes(completa(), false));
    }

    @Test
    void elNacimientoDelInstanteCeroCuentaComoVacio() {
        assertTrue(DatosFuncionario.sinNacimiento(LocalDateTime.of(1969, 12, 31, 21, 0)));
        assertTrue(DatosFuncionario.sinNacimiento(LocalDateTime.of(1970, 1, 1, 0, 0)));
        assertFalse(DatosFuncionario.sinNacimiento(LocalDateTime.of(1970, 1, 2, 0, 0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://maps.app.goo.gl/AbC123",
            "https://goo.gl/maps/AbC123",
            "https://www.google.com/maps?q=-25.3,-57.6",
            "https://www.google.com.py/maps/place/Salto+del+Guair%C3%A1/@-24.05,-54.3,15z/data=!3m1!4b1",
            "https://maps.google.com/?q=-25.3,-57.6",
            " https://www.google.com/maps/@-25.3,-57.6,17z "})
    void aceptaEnlacesDeGoogleMaps(String url) {
        assertEquals(url.trim(), DatosFuncionario.urlDeMaps(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "mi casa", "javascript:alert(1)",
            "http://maps.app.goo.gl/AbC123",
            "https://google.com.otro.com/maps",
            "https://google.com@otro.com/maps",
            "https://otro.com/https://maps.app.goo.gl/x",
            "https://www.google.com/search?q=maps",
            "https://www.google.com/mapsfoo",
            "https://www.google.com/maps/../url?q=https://otro.com",
            "https://www.google.com/maps/%2e%2e/url?q=https://otro.com",
            "https://goo.gl/AbC123",
            "https://www.google.com/maps",
            "https://www.google.com/maps/",
            "https://maps.app.goo.gl",
            "https://goo.gl/maps/",
            "https://maps.google.com/url?q=https://otro.com",
            "https://www.google.com:8443/maps",
            "Mi casa https://maps.app.goo.gl/AbC123"})
    void rechazaLoDemas(String url) {
        assertNull(DatosFuncionario.urlDeMaps(url));
    }

    @Test
    void armaElEnlaceDelGps() {
        assertEquals("https://www.google.com/maps?q=-24.0612345,-54.3",
                DatosFuncionario.urlDeCoordenadas(-24.06123451, -54.3));
        assertEquals("https://www.google.com/maps?q=0.00001,1", DatosFuncionario.urlDeCoordenadas(0.00001, 1d));
        assertNotNull(DatosFuncionario.urlDeMaps(DatosFuncionario.urlDeCoordenadas(-24.06, -54.3)));
    }

    @Test
    void rechazaPosicionesInvalidas() {
        assertNull(DatosFuncionario.urlDeCoordenadas(0d, 0d));
        assertNull(DatosFuncionario.urlDeCoordenadas(-25d, null));
        assertNull(DatosFuncionario.urlDeCoordenadas(91d, 0d));
        assertNull(DatosFuncionario.urlDeCoordenadas(0d, 181d));
        assertNull(DatosFuncionario.urlDeCoordenadas(Double.NaN, 1d));
    }
}
