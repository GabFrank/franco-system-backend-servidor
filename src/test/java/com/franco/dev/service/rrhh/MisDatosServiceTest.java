package com.franco.dev.service.rrhh;

import com.franco.dev.domain.general.Ciudad;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.FuncionarioDocumento;
import com.franco.dev.domain.rrhh.enums.FuncionarioDocumentoTipo;
import com.franco.dev.graphql.rrhh.input.MisDatosMobileInput;
import com.franco.dev.repository.general.CiudadRepository;
import com.franco.dev.repository.rrhh.FuncionarioDocumentoRepository;
import com.franco.dev.repository.rrhh.FuncionarioUbicacionRepository;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.rrhh.dto.MisDatosMobileDto;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** #794: el funcionario completa sus propios datos; lo ya cargado que corrige RRHH no se pisa. */
class MisDatosServiceTest {

    private static final FuncionarioDocumentoTipo FOTO = FuncionarioDocumentoTipo.FOTO_PERFIL;

    private PersonaService personas;
    private FuncionarioUbicacionRepository ubicaciones;
    private CiudadRepository ciudades;
    private FuncionarioDocumentoRepository documentos;
    private FuncionarioDocumentoService archivos;
    private JdbcTemplate jdbc;
    private MisDatosService service;
    private Persona p;
    private Funcionario f;
    private Usuario u;
    private Ciudad ciudad;
    private static String foto;

    @BeforeEach
    void setUp() throws IOException {
        personas = mock(PersonaService.class);
        ubicaciones = mock(FuncionarioUbicacionRepository.class);
        ciudades = mock(CiudadRepository.class);
        documentos = mock(FuncionarioDocumentoRepository.class);
        archivos = mock(FuncionarioDocumentoService.class);
        jdbc = mock(JdbcTemplate.class);
        when(personas.save(any())).thenAnswer(i -> i.getArgument(0));
        when(ubicaciones.findUrl(7L)).thenReturn(Optional.empty());
        when(documentos.findFirstByFuncionarioIdAndTipoAndAnuladoFalseOrderByFechaSubidaDesc(7L, FOTO))
                .thenReturn(Optional.empty());
        when(archivos.guardarArchivo(eq(7L), eq("FOTO_PERFIL"), eq("jpg"), any(byte[].class))).thenReturn("7_FOTO.jpg");
        ciudad = new Ciudad();
        ciudad.setId(5L);
        when(ciudades.findById(5L)).thenReturn(Optional.of(ciudad));
        service = new MisDatosService(personas, ubicaciones, ciudades, documentos, archivos, jdbc);
        p = new Persona();
        p.setId(3L);
        p.setDocumento("4043581");
        f = new Funcionario();
        f.setId(7L);
        f.setPersona(p);
        u = new Usuario();
        u.setId(1L);
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "jpg", jpg);
        foto = Base64.getEncoder().encodeToString(jpg.toByteArray());
    }

    private static MisDatosMobileInput todo() {
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setNacimiento("1990-05-20");
        in.setSexo("F");
        in.setDireccion("Calle 1");
        in.setCiudadId(5L);
        in.setTelefono("0981 123456");
        in.setEmail("Ana@Correo.com");
        in.setContactoEmergenciaNombre("Maria");
        in.setContactoEmergenciaTelefono("0981 654321");
        in.setFotoBase64(foto);
        in.setLatitud(-24.06);
        in.setLongitud(-54.3);
        in.setOrigenUbicacion("GPS");
        in.setPrecision(12d);
        return in;
    }

    @Test
    void completaTodoYNoQuedaNadaFaltando() {
        MisDatosMobileDto d = service.guardar(f, todo(), u);
        assertEquals(LocalDateTime.of(1990, 5, 20, 0, 0), p.getNacimiento());
        assertSame(ciudad, p.getCiudad());
        assertEquals("ana@correo.com", p.getEmail());
        assertTrue(d.getFaltantes().isEmpty(), d.getFaltantes().toString());
        assertEquals("MARIA", d.getContactoEmergenciaNombre());
        verify(ubicaciones).guardar(7L, "https://www.google.com/maps?q=-24.06,-54.3", "GPS", 12d, 1L);
        verify(jdbc).update(startsWith("update personas.funcionario set contacto_emergencia_nombre"),
                eq("MARIA"), eq("0981 654321"), eq(7L));
        // El funcionario de la sesion no se toca: guardarlo entero pisaria el legajo.
        assertNull(f.getContactoEmergenciaNombre());
        ArgumentCaptor<FuncionarioDocumento> doc = ArgumentCaptor.forClass(FuncionarioDocumento.class);
        verify(archivos).save(doc.capture());
        assertEquals(FOTO, doc.getValue().getTipo());
        assertEquals("image/jpeg", doc.getValue().getMimeType());
        assertEquals("7_FOTO.jpg", doc.getValue().getNombreArchivo());
        assertEquals("CARGADA DESDE LA APP", doc.getValue().getObservacion());
    }

    @Test
    void reenviarLoMismoConFotoNoQuedaTrabado() {
        service.guardar(f, todo(), u);
        when(documentos.findFirstByFuncionarioIdAndTipoAndAnuladoFalseOrderByFechaSubidaDesc(7L, FOTO))
                .thenReturn(Optional.of(new FuncionarioDocumento()));
        when(ubicaciones.findUrl(7L)).thenReturn(Optional.of("https://www.google.com/maps?q=-24.06,-54.3"));
        assertTrue(service.guardar(f, todo(), u).getFaltantes().isEmpty());
        verify(archivos, times(1)).save(any());
        verify(archivos, times(1)).guardarArchivo(any(), any(), any(), any(byte[].class));
    }

    @Test
    void noTocaLoQueNoViene() {
        p.setTelefono("0981123456");
        p.setSexo("M");
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setDireccion("Calle 2");
        in.setSexo("  ");
        service.guardar(f, in, u);
        assertEquals("0981123456", p.getTelefono());
        assertEquals("M", p.getSexo());
        verify(ubicaciones, never()).guardar(any(), any(), any(), any(), any());
        verifyNoInteractions(jdbc, archivos);
    }

    @Test
    void nacimientoYTelefonoCargadosSoloLosCambiaRrhh() {
        p.setNacimiento(LocalDateTime.of(1980, 1, 1, 0, 0));
        p.setTelefono("0981123456");
        MisDatosMobileInput nac = new MisDatosMobileInput();
        nac.setNacimiento("1981-01-01");
        MisDatosMobileInput tel = new MisDatosMobileInput();
        tel.setTelefono("0999999999");
        tel.setDireccion("otra");
        assertThrows(GraphQLException.class, () -> service.guardar(f, nac, u));
        assertThrows(GraphQLException.class, () -> service.guardar(f, tel, u));
        // Rechazado es rechazado: nada quedo asignado en la persona de la sesion.
        assertEquals("0981123456", p.getTelefono());
        assertNull(p.getDireccion());
        verify(personas, never()).save(any());
    }

    @Test
    void elCorreoDeLaCuentaSeCargaUnaSolaVez() {
        u.setEmail("cuenta@correo.com");
        MisDatosMobileInput otro = new MisDatosMobileInput();
        otro.setEmail("otro@correo.com");
        assertThrows(GraphQLException.class, () -> service.guardar(f, otro, u));
        MisDatosMobileInput mismo = new MisDatosMobileInput();
        mismo.setEmail("CUENTA@correo.com");
        assertEquals("cuenta@correo.com", service.guardar(f, mismo, u).getEmail());
        assertNull(p.getEmail());

        u.setEmail(null);
        p.setEmail("persona@correo.com");
        assertThrows(GraphQLException.class, () -> service.guardar(f, otro, u));
    }

    @Test
    void elNacimientoFalsoSePuedeCorregir() {
        p.setNacimiento(LocalDateTime.of(1969, 12, 31, 21, 0));
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setNacimiento("1995-03-04");
        assertEquals("1995-03-04", service.guardar(f, in, u).getNacimiento());
    }

    @Test
    void sexoDireccionCiudadYEmergenciaLosCorrigeElFuncionario() {
        p.setSexo("M");
        p.setDireccion("VIEJA");
        p.setCiudad(new Ciudad());
        f.setContactoEmergenciaNombre("PEDRO");
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setSexo("F");
        in.setDireccion("Nueva");
        in.setCiudadId(5L);
        in.setContactoEmergenciaNombre("Juana");
        MisDatosMobileDto d = service.guardar(f, in, u);
        assertEquals("F", p.getSexo());
        assertEquals("Nueva", p.getDireccion());
        assertSame(ciudad, p.getCiudad());
        assertEquals("JUANA", d.getContactoEmergenciaNombre());
    }

    @Test
    void conElMapaNoLlevaPrecision() {
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setLatitud(-24.06);
        in.setLongitud(-54.3);
        in.setOrigenUbicacion("MAPA");
        in.setPrecision(500d);
        service.guardar(f, in, u);
        verify(ubicaciones).guardar(7L, "https://www.google.com/maps?q=-24.06,-54.3", "MAPA", null, 1L);
        verify(personas, never()).save(any());
    }

    @Test
    void rechazaValoresInvalidos() {
        MisDatosMobileInput futuro = new MisDatosMobileInput();
        futuro.setNacimiento(LocalDate.now().minusYears(5).toString());
        MisDatosMobileInput basura = new MisDatosMobileInput();
        basura.setNacimiento("ayer");
        MisDatosMobileInput sexo = new MisDatosMobileInput();
        sexo.setSexo("X");
        MisDatosMobileInput tel = new MisDatosMobileInput();
        tel.setTelefono("123");
        MisDatosMobileInput ciudadNo = new MisDatosMobileInput();
        ciudadNo.setCiudadId(99L);
        MisDatosMobileInput correo = new MisDatosMobileInput();
        correo.setEmail("ana@");
        MisDatosMobileInput emergenciaTel = new MisDatosMobileInput();
        emergenciaTel.setContactoEmergenciaTelefono("12");
        MisDatosMobileInput emergenciaNombre = new MisDatosMobileInput();
        emergenciaNombre.setContactoEmergenciaNombre(new String(new char[151]).replace('\0', 'A'));
        MisDatosMobileInput sinOrigen = gps(null, 10d);
        MisDatosMobileInput sinPrecision = gps("GPS", null);
        MisDatosMobileInput lejos = gps("GPS", 120d);
        MisDatosMobileInput cero = gps("MAPA", null);
        cero.setLatitud(0d);
        cero.setLongitud(0d);
        MisDatosMobileInput fotoMala = new MisDatosMobileInput();
        fotoMala.setFotoBase64("no es una foto");
        for (MisDatosMobileInput in : new MisDatosMobileInput[]{futuro, basura, sexo, tel, ciudadNo, correo,
                emergenciaTel, emergenciaNombre, sinOrigen, sinPrecision, lejos, cero, fotoMala}) {
            assertThrows(GraphQLException.class, () -> service.guardar(f, in, u), in.toString());
        }
        verifyNoInteractions(jdbc, archivos);
    }

    @Test
    void unaFotoRechazadaNoDejaNadaAsignado() {
        MisDatosMobileInput in = todo();
        in.setFotoBase64("no es una foto");
        assertThrows(GraphQLException.class, () -> service.guardar(f, in, u));
        assertNull(p.getCiudad());
        assertNull(p.getEmail());
        verify(personas, never()).save(any());
        verifyNoInteractions(jdbc, archivos);
    }

    private static MisDatosMobileInput gps(String origen, Double precision) {
        MisDatosMobileInput in = new MisDatosMobileInput();
        in.setLatitud(-24.06);
        in.setLongitud(-54.3);
        in.setOrigenUbicacion(origen);
        in.setPrecision(precision);
        return in;
    }
}
