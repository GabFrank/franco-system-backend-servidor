package com.franco.dev.service.rrhh.builder;

import com.franco.dev.domain.general.Ciudad;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.service.rrhh.builder.DatosFuncionario.Dato;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DatosFuncionarioTest {

    private static Funcionario completo() {
        Persona p = new Persona();
        p.setDocumento("4043581");
        p.setNacimiento(LocalDateTime.of(1990, 5, 20, 0, 0));
        p.setSexo("F");
        p.setDireccion("CALLE 1");
        p.setCiudad(new Ciudad());
        p.setTelefono("0981123456");
        Funcionario f = new Funcionario();
        f.setPersona(p);
        f.setContactoEmergenciaNombre("MARIA");
        f.setContactoEmergenciaTelefono("0981654321");
        return f;
    }

    @Test
    void completoNoLeFaltaNada() {
        assertTrue(DatosFuncionario.faltantes(completo(), true, true).isEmpty());
    }

    @Test
    void sinFuncionarioOVacioLeFaltaTodo() {
        List<Dato> todos = Arrays.asList(Dato.values());
        assertEquals(todos, DatosFuncionario.faltantes(null, false, false));
        Persona blancos = new Persona();
        blancos.setDocumento(" ");
        blancos.setSexo("");
        Funcionario f = new Funcionario();
        f.setPersona(blancos);
        f.setContactoEmergenciaNombre(" ");
        assertEquals(todos, DatosFuncionario.faltantes(f, false, false));
    }

    @Test
    void soloUbicacionYFoto() {
        assertEquals(Collections.singletonList(Dato.UBICACION), DatosFuncionario.faltantes(completo(), false, true));
        assertEquals(Collections.singletonList(Dato.FOTO_PERFIL), DatosFuncionario.faltantes(completo(), true, false));
    }

    @Test
    void ciudadYEmergencia() {
        Funcionario f = completo();
        f.getPersona().setCiudad(null);
        f.setContactoEmergenciaTelefono(null);
        assertEquals(Arrays.asList(Dato.CIUDAD, Dato.EMERGENCIA_TELEFONO), DatosFuncionario.faltantes(f, true, true));
    }

    static byte[] jpeg(int ancho, int alto) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(ancho, alto, BufferedImage.TYPE_INT_RGB), "jpg", out);
        return out.toByteArray();
    }

    @Test
    void aceptaUnJpegConOSinPrefijo() throws IOException {
        byte[] foto = jpeg(10, 10);
        String b64 = Base64.getEncoder().encodeToString(foto);
        assertArrayEquals(foto, DatosFuncionario.fotoJpeg(b64));
        assertArrayEquals(foto, DatosFuncionario.fotoJpeg("data:image/jpeg;base64," + b64));
    }

    @Test
    void rechazaUnJpegQueDeclaraDimensionesEnormes() throws IOException {
        byte[] foto = jpeg(10, 10);
        // Encabezado SOF0 (FF C0): largo(2) precision(1) alto(2) ancho(2). La imagen sigue siendo de pocos bytes.
        for (int i = 0; i < foto.length - 8; i++) {
            if ((foto[i] & 0xFF) == 0xFF && (foto[i + 1] & 0xFF) == 0xC0) {
                foto[i + 5] = (byte) 0xC3; foto[i + 6] = 0x50;
                foto[i + 7] = (byte) 0xC3; foto[i + 8] = 0x50;
                break;
            }
        }
        String b64 = Base64.getEncoder().encodeToString(foto);
        assertEquals("La foto es demasiado grande",
                assertThrows(IllegalArgumentException.class, () -> DatosFuncionario.fotoJpeg(b64)).getMessage());
    }

    @Test
    void rechazaLoQueNoEsJpegOEsDemasiado() throws IOException {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", png);
        String largo = new String(new char[DatosFuncionario.MAX_FOTO_BYTES / 3 * 4 + 8]).replace('\0', 'A');
        for (String malo : new String[]{Base64.getEncoder().encodeToString(png.toByteArray()), "no es base64 %%", largo,
                Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2})}) {
            assertThrows(IllegalArgumentException.class, () -> DatosFuncionario.fotoJpeg(malo));
        }
    }

    @Test
    void elNacimientoDelInstanteCeroCuentaComoVacio() {
        assertTrue(DatosFuncionario.sinNacimiento(LocalDateTime.of(1969, 12, 31, 21, 0)));
        assertTrue(DatosFuncionario.sinNacimiento(LocalDateTime.of(1970, 1, 1, 0, 0)));
        assertFalse(DatosFuncionario.sinNacimiento(LocalDateTime.of(1970, 1, 2, 0, 0)));
    }

    @Test
    void armaElEnlaceDelGps() {
        assertEquals("https://www.google.com/maps?q=-24.0612345,-54.3",
                DatosFuncionario.urlDeCoordenadas(-24.06123451, -54.3));
        assertEquals("https://www.google.com/maps?q=0.00001,1", DatosFuncionario.urlDeCoordenadas(0.00001, 1d));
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
