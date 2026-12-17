package com.franco.dev.service.rrhh.builder;

import com.franco.dev.domain.personas.Persona;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Datos que el propio funcionario tiene que tener cargados para pedir un vale (#794), y que enlaces de
 * Google Maps se aceptan como domicilio. Sin Spring ni JPA, para probarlo aislado.
 */
public final class DatosFuncionario {

    public enum Dato {
        DOCUMENTO("Documento"),
        NACIMIENTO("Nacimiento"),
        SEXO("Sexo"),
        DIRECCION("Dirección"),
        TELEFONO("Teléfono"),
        UBICACION("Ubicación del domicilio");

        private final String etiqueta;

        Dato(String etiqueta) {
            this.etiqueta = etiqueta;
        }

        public String getEtiqueta() {
            return etiqueta;
        }
    }

    private static final int MAX_URL = 2000;

    private DatosFuncionario() {
    }

    public static List<Dato> faltantes(Persona p, boolean tieneUbicacion) {
        List<Dato> r = new ArrayList<>();
        if (p == null || vacio(p.getDocumento())) r.add(Dato.DOCUMENTO);
        if (p == null || sinNacimiento(p.getNacimiento())) r.add(Dato.NACIMIENTO);
        if (p == null || vacio(p.getSexo())) r.add(Dato.SEXO);
        if (p == null || vacio(p.getDireccion())) r.add(Dato.DIRECCION);
        if (p == null || vacio(p.getTelefono())) r.add(Dato.TELEFONO);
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

    /** El enlace limpio si es de Google Maps, o null. No se abre: solo se mira la direccion. */
    public static String urlDeMaps(String texto) {
        if (vacio(texto) || texto.trim().length() > MAX_URL) return null;
        URI u;
        try {
            u = new URI(texto.trim());
        } catch (URISyntaxException e) {
            return null;
        }
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null
                || u.getUserInfo() != null || u.getPort() != -1) return null;
        // Ya decodificada: el navegador resuelve «..» y «%2e%2e», y con eso se sale de /maps.
        String ruta = u.getPath() == null ? "" : u.getPath();
        if (Arrays.asList(ruta.split("/")).contains("..")) return null;
        String host = u.getHost().toLowerCase(Locale.ROOT);
        boolean enMaps = ruta.equals("/maps") || ruta.startsWith("/maps/");
        // Sin codigo, lugar ni busqueda es la portada de Google Maps, no un domicilio.
        if (u.getRawQuery() == null && ruta.replaceFirst("^/maps(?=/|$)", "").replace("/", "").isEmpty()) return null;
        boolean ok = host.equals("maps.app.goo.gl")
                // En la raiz hay otras rutas, como /url, que redirigen a cualquier sitio.
                || ((enMaps || ruta.isEmpty() || ruta.equals("/")) && host.matches("maps\\.google\\.com(\\.(py|br))?"))
                || (enMaps && (host.equals("goo.gl") || host.matches("(www\\.)?google\\.com(\\.(py|br))?")));
        return ok ? texto.trim() : null;
    }

    /** El enlace para una posicion del GPS, o null si no es una posicion. El (0,0) es un cliente sin GPS. */
    public static String urlDeCoordenadas(Double latitud, Double longitud) {
        if (latitud == null || longitud == null || latitud.isNaN() || longitud.isNaN()
                || Math.abs(latitud) > 90 || Math.abs(longitud) > 180
                || (latitud == 0 && longitud == 0)) return null;
        return "https://www.google.com/maps?q=" + decimal(latitud) + "," + decimal(longitud);
    }

    /** Sin notacion cientifica y con 7 decimales, que es mas de lo que mide un GPS. */
    private static String decimal(double v) {
        return BigDecimal.valueOf(v).setScale(7, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static boolean vacio(String s) {
        return s == null || s.trim().isEmpty();
    }
}
