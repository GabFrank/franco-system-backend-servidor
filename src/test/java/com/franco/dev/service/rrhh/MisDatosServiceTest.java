package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.graphql.rrhh.input.MisDatosMobileInput;
import com.franco.dev.repository.rrhh.FuncionarioUbicacionRepository;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.rrhh.dto.MisDatosMobileDto;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** #794: el funcionario completa sus propios datos; lo ya cargado que corrige RRHH no se pisa. */
class MisDatosServiceTest {

    private PersonaService personas;
    private FuncionarioUbicacionRepository ubicaciones;
    private MisDatosService service;
    private Persona p;
    private Funcionario f;

    @BeforeEach
    void setUp() {
        personas = mock(PersonaService.class);
        ubicaciones = mock(FuncionarioUbicacionRepository.class);
        when(personas.save(any())).thenAnswer(i -> i.getArgument(0));
        when(ubicaciones.findUrl(7L)).thenReturn(Optional.empty());
        service = new MisDatosService(personas, ubicaciones);
        p = new Persona();
        p.setId(3L);
        f = new Funcionario();
        f.setId(7L);
        f.setPersona(p);
    }

    private static MisDatosMobileInput todo() {
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setDocumento("4043581-2");
        in.setNacimiento("1990-05-20");
        in.setSexo("F");
        in.setDireccion("Calle 1");
        in.setTelefono("0981 123456");
        in.setUbicacionUrl("https://maps.app.goo.gl/AbC");
        return in;
    }

    @Test
    void completaTodoYNoQuedaNadaFaltando() {
        MisDatosMobileDto d = service.guardar(f, todo(), 1L);
        assertEquals("4043581", p.getDocumento());
        assertEquals(LocalDateTime.of(1990, 5, 20, 0, 0), p.getNacimiento());
        assertTrue(d.getFaltantes().isEmpty());
        verify(ubicaciones).guardar(7L, "https://maps.app.goo.gl/AbC", 1L);
    }

    @Test
    void reenviarLoMismoNoQuedaTrabado() {
        service.guardar(f, todo(), 1L);
        assertTrue(service.guardar(f, todo(), 1L).getFaltantes().isEmpty());
    }

    @Test
    void noTocaLoQueNoViene() {
        p.setTelefono("0981123456");
        p.setSexo("M");
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setDireccion("Calle 2");
        in.setSexo("  ");
        service.guardar(f, in, 1L);
        assertEquals("0981123456", p.getTelefono());
        assertEquals("M", p.getSexo());
        verify(ubicaciones, never()).guardar(any(), any(), any());
    }

    @Test
    void documentoNacimientoYTelefonoCargadosSoloLosCambiaRrhh() {
        p.setDocumento("111");
        p.setNacimiento(LocalDateTime.of(1980, 1, 1, 0, 0));
        p.setTelefono("0981123456");
        MisDatosMobileInput doc = new MisDatosMobileInput();
        doc.setDocumento("222");
        MisDatosMobileInput nac = new MisDatosMobileInput();
        nac.setNacimiento("1981-01-01");
        MisDatosMobileInput tel = new MisDatosMobileInput();
        tel.setTelefono("0999999999");
        tel.setDireccion("otra");
        assertThrows(GraphQLException.class, () -> service.guardar(f, doc, 1L));
        assertThrows(GraphQLException.class, () -> service.guardar(f, nac, 1L));
        assertThrows(GraphQLException.class, () -> service.guardar(f, tel, 1L));
        // Rechazado es rechazado: nada quedo asignado en la persona de la sesion.
        assertEquals("111", p.getDocumento());
        assertNull(p.getDireccion());
        verify(personas, never()).save(any());
    }

    @Test
    void elNacimientoFalsoSePuedeCorregir() {
        p.setNacimiento(LocalDateTime.of(1969, 12, 31, 21, 0));
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setNacimiento("1995-03-04");
        assertEquals("1995-03-04", service.guardar(f, in, 1L).getNacimiento());
    }

    @Test
    void sexoYDireccionCargadosLosCorrigeElFuncionario() {
        p.setSexo("M");
        p.setDireccion("VIEJA");
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setSexo("F");
        in.setDireccion("Nueva");
        service.guardar(f, in, 1L);
        assertEquals("F", p.getSexo());
        assertEquals("Nueva", p.getDireccion());
    }

    @Test
    void rechazaElDocumentoDeOtraPersona() {
        Persona otra = new Persona();
        otra.setId(99L);
        when(personas.findByDocumento("4043581")).thenReturn(otra);
        assertThrows(GraphQLException.class, () -> service.guardar(f, todo(), 1L));
        assertNull(p.getDocumento());
    }

    @Test
    void rechazaValoresInvalidos() {
        MisDatosMobileInput futuro = new MisDatosMobileInput();
        futuro.setNacimiento(LocalDate.now().plusDays(1).toString());
        MisDatosMobileInput basura = new MisDatosMobileInput();
        basura.setNacimiento("ayer");
        MisDatosMobileInput sexo = new MisDatosMobileInput();
        sexo.setSexo("X");
        MisDatosMobileInput tel = new MisDatosMobileInput();
        tel.setTelefono("123");
        MisDatosMobileInput url = new MisDatosMobileInput();
        url.setUbicacionUrl("https://otro.com/maps");
        MisDatosMobileInput gps = new MisDatosMobileInput();
        gps.setLatitud(0d);
        gps.setLongitud(0d);
        for (MisDatosMobileInput in : new MisDatosMobileInput[]{futuro, basura, sexo, tel, url, gps}) {
            assertThrows(GraphQLException.class, () -> service.guardar(f, in, 1L), in.toString());
        }
    }

    @Test
    void conGpsElEnlaceLoArmaElCentral() {
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setLatitud(-24.06);
        in.setLongitud(-54.3);
        in.setUbicacionUrl("https://otro.com");
        service.guardar(f, in, 1L);
        verify(ubicaciones).guardar(7L, "https://www.google.com/maps?q=-24.06,-54.3", 1L);
        verify(personas, never()).save(any());
    }
}
