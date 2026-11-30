package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.repository.personas.PersonaRepository;
import com.franco.dev.repository.personas.UsuarioRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;

/** Búsquedas de los buscadores acotados: por id, nombre, apodo o nickname, y por documento con el rol de buscar personas. */
@Service
@Transactional(readOnly = true)
public class PersonasResumenService {

    static final int MINIMO_TEXTO = 2;
    static final int MAXIMO_FILAS = 50;
    /** Sin texto se lista solo el principio (los diálogos abren con una lista). */
    static final int MAXIMO_SIN_TEXTO = 20;
    static final int MINIMO_DOCUMENTO = 6;
    /** Valor que ningún id ni documento tiene: deja afuera esa condición de la consulta. */
    private static final long SIN_ID = -1L;
    /** Ningún documento guardado tiene «•» (`PersonaService.save`). */
    private static final String SIN_DOCUMENTO = "•";

    private final UsuarioRepository usuarios;
    private final PersonaRepository personas;

    public PersonasResumenService(UsuarioRepository usuarios, PersonaRepository personas) {
        this.usuarios = usuarios;
        this.personas = personas;
    }

    public List<Usuario> buscarUsuarios(String texto, boolean porDocumento) {
        String t = limpiar(texto);
        if (t.length() < MINIMO_TEXTO) return Collections.emptyList();
        return usuarios.buscarResumen(id(t), like(t), documento(t, porDocumento), PageRequest.of(0, MAXIMO_FILAS));
    }

    public Page<Persona> buscarPersonas(String texto, Integer page, Integer size, boolean porDocumento) {
        String t = limpiar(texto);
        int p = page == null || page < 0 ? 0 : page;
        int s = size == null || size <= 0 ? 15 : Math.min(size, MAXIMO_FILAS);
        Pageable pageable = PageRequest.of(p, s);
        if (t.isEmpty()) {
            if (p > 0) return new PageImpl<>(Collections.emptyList(), pageable, 0);
            // Sin texto hay una sola página: el total es lo que vuelve, así el buscador no ofrece «siguiente».
            Pageable primera = PageRequest.of(0, Math.min(s, MAXIMO_SIN_TEXTO));
            List<Persona> contenido = personas.buscarResumen(SIN_ID, "%", SIN_DOCUMENTO, primera).getContent();
            return new PageImpl<>(contenido, primera, contenido.size());
        }
        if (t.length() < MINIMO_TEXTO) return new PageImpl<>(Collections.emptyList(), pageable, 0);
        return personas.buscarResumen(id(t), like(t), documento(t, porDocumento), pageable);
    }

    /** Los buscadores del desktop mandan «%» con el campo vacío: es lo mismo que sin texto. */
    static String limpiar(String texto) {
        String t = texto == null ? "" : texto.trim();
        return "%".equals(t) ? "" : t;
    }

    static long id(String t) {
        if (t.length() > 18 || !t.chars().allMatch(Character::isDigit)) return SIN_ID;
        return Long.parseLong(t);
    }

    /** Coincidencia parcial sin comodines del usuario: `%` y `_` valen literal (escape `!`). */
    static String like(String t) {
        String escapado = t.toUpperCase(java.util.Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return "%" + escapado + "%";
    }

    static String documento(String t, boolean porDocumento) {
        return porDocumento && t.length() >= MINIMO_DOCUMENTO ? t : SIN_DOCUMENTO;
    }
}
