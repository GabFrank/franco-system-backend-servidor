package com.franco.dev.service.rrhh.builder;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;

/**
 * Datos que el propio funcionario tiene que tener cargados para pedir un vale (#794), y como se valida lo que manda
 * la app. Sin Spring ni JPA, para probarlo aislado.
 */
public final class DatosFuncionario {

    public enum Dato {
        DOCUMENTO("Documento"),
        NACIMIENTO("Nacimiento"),
        SEXO("Sexo"),
        DIRECCION("Dirección"),
        CIUDAD("Ciudad"),
        TELEFONO("Teléfono"),
        EMERGENCIA_NOMBRE("Contacto de emergencia"),
        EMERGENCIA_TELEFONO("Teléfono de emergencia"),
        FOTO_PERFIL("Foto de perfil"),
        UBICACION("Ubicación del domicilio");

        private final String etiqueta;

        Dato(String etiqueta) {
            this.etiqueta = etiqueta;
        }

        public String getEtiqueta() {
            return etiqueta;
        }
    }

    /** La app manda ~800 px en JPEG (~150 KB); esto deja margen sin dejar pasar cualquier cosa. */
    public static final int MAX_FOTO_BYTES = 1_500_000;
    public static final int MAX_FOTO_LADO = 2000;
    /** Como la marcacion: con mas margen el punto puede caer en otra cuadra. */
    public static final double MAX_PRECISION_GPS_M = 80;

    private DatosFuncionario() {
    }

    public static List<Dato> faltantes(Funcionario f, boolean tieneUbicacion, boolean tieneFoto) {
        Persona p = f != null ? f.getPersona() : null;
        List<Dato> r = new ArrayList<>();
        if (p == null || vacio(p.getDocumento())) r.add(Dato.DOCUMENTO);
        if (p == null || sinNacimiento(p.getNacimiento())) r.add(Dato.NACIMIENTO);
        if (p == null || vacio(p.getSexo())) r.add(Dato.SEXO);
        if (p == null || vacio(p.getDireccion())) r.add(Dato.DIRECCION);
        if (p == null || p.getCiudad() == null) r.add(Dato.CIUDAD);
        if (p == null || vacio(p.getTelefono())) r.add(Dato.TELEFONO);
        if (f == null || vacio(f.getContactoEmergenciaNombre())) r.add(Dato.EMERGENCIA_NOMBRE);
        if (f == null || vacio(f.getContactoEmergenciaTelefono())) r.add(Dato.EMERGENCIA_TELEFONO);
        if (!tieneFoto) r.add(Dato.FOTO_PERFIL);
        if (!tieneUbicacion) r.add(Dato.UBICACION);
        return r;
    }

    /**
     * El preregistro sin fecha guardo el instante cero: 31/12/1969 o 01/01/1970 segun el huso.
     * shortcut: quien nacio de verdad uno de esos dos dias figura siempre sin fecha; si aparece un caso, guardar
     * que la fecha fue confirmada.
     */
    public static boolean sinNacimiento(LocalDateTime nacimiento) {
        if (nacimiento == null) return true;
        LocalDate dia = nacimiento.toLocalDate();
        return dia.equals(LocalDate.of(1969, 12, 31)) || dia.equals(LocalDate.of(1970, 1, 1));
    }

    /** El enlace para una posicion del GPS, o null si no es una posicion. El (0,0) es un cliente sin GPS. */
    public static String urlDeCoordenadas(Double latitud, Double longitud) {
        if (latitud == null || longitud == null || latitud.isNaN() || longitud.isNaN()
                || Math.abs(latitud) > 90 || Math.abs(longitud) > 180
                || (latitud == 0 && longitud == 0)) return null;
        return "https://www.google.com/maps?q=" + decimal(latitud) + "," + decimal(longitud);
    }

    /**
     * Los bytes de la foto si es un JPEG razonable, o un mensaje de rechazo en la excepcion. El largo se mide antes de
     * decodificar y las dimensiones se leen del encabezado, sin armar la imagen: un JPEG chico puede declarar un
     * tamaño que no entra en memoria.
     */
    public static byte[] fotoJpeg(String base64) {
        String datos = base64.contains(",") ? base64.substring(base64.indexOf(',') + 1) : base64;
        datos = datos.trim();
        if (datos.length() > (MAX_FOTO_BYTES / 3 + 1) * 4) throw new IllegalArgumentException("La foto es demasiado grande");
        byte[] bytes;
        try {
            bytes = Base64.getMimeDecoder().decode(datos);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("La foto no se pudo leer");
        }
        if (bytes.length < 3 || (bytes[0] & 0xFF) != 0xFF || (bytes[1] & 0xFF) != 0xD8 || (bytes[2] & 0xFF) != 0xFF)
            throw new IllegalArgumentException("La foto tiene que ser una imagen JPEG");
        int ancho, alto;
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> lectores = ImageIO.getImageReaders(in);
            if (!lectores.hasNext()) throw new IllegalArgumentException("La foto no se pudo leer");
            ImageReader lector = lectores.next();
            try {
                lector.setInput(in, true, true);
                ancho = lector.getWidth(0);
                alto = lector.getHeight(0);
            } finally {
                lector.dispose();
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("La foto no se pudo leer");
        }
        if (ancho <= 0 || alto <= 0 || ancho > MAX_FOTO_LADO || alto > MAX_FOTO_LADO)
            throw new IllegalArgumentException("La foto es demasiado grande");
        return bytes;
    }

    /** Sin notacion cientifica y con 7 decimales, que es mas de lo que mide un GPS. */
    private static String decimal(double v) {
        return BigDecimal.valueOf(v).setScale(7, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static boolean vacio(String s) {
        return s == null || s.trim().isEmpty();
    }
}
