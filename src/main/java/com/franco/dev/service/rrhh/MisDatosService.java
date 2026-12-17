package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.graphql.rrhh.input.MisDatosMobileInput;
import com.franco.dev.repository.rrhh.FuncionarioUbicacionRepository;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.rrhh.builder.DatosFuncionario;
import com.franco.dev.service.rrhh.dto.MisDatosMobileDto;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Los datos que el funcionario completa por su cuenta en la app (#794). Quien llama resuelve el funcionario
 * desde la sesion: este servicio no recibe ids del cliente.
 */
@Service
@AllArgsConstructor
public class MisDatosService {

    private static final int MIN_DIGITOS_TELEFONO = 6;
    private static final int MAX_TELEFONO = 30;
    private static final int MAX_DIRECCION = 300;

    private final PersonaService personaService;
    private final FuncionarioUbicacionRepository ubicacionRepository;

    @Transactional(readOnly = true)
    public List<DatosFuncionario.Dato> faltantes(Funcionario f) {
        return DatosFuncionario.faltantes(f.getPersona(), ubicacionRepository.findUrl(f.getId()).isPresent());
    }

    @Transactional(readOnly = true)
    public MisDatosMobileDto datos(Funcionario f) {
        return dto(f.getPersona(), ubicacionRepository.findUrl(f.getId()).orElse(null));
    }

    @Transactional(readOnly = true)
    public String ubicacionUrl(Long funcionarioId) {
        return ubicacionRepository.findUrl(funcionarioId).orElse(null);
    }

    /**
     * Guarda lo que viene con valor. Documento, nacimiento y telefono ya cargados los corrige RRHH; mandar el
     * mismo valor se acepta, para que reintentar despues de un corte no quede trabado.
     */
    @Transactional
    public MisDatosMobileDto guardar(Funcionario f, MisDatosMobileInput in, Long usuarioId) {
        Persona p = f.getPersona();
        // Primero se valida todo: la persona esta en la sesion de Hibernate y asignarla ya la modifica.
        String documento = documentoNuevo(p, in.getDocumento());
        LocalDate nacimiento = nacimientoNuevo(p, in.getNacimiento());
        String telefono = telefonoNuevo(p, in.getTelefono());
        String sexo = limpio(in.getSexo());
        if (sexo != null && !sexo.equals("M") && !sexo.equals("F"))
            throw new GraphQLException("El sexo tiene que ser M o F");
        String direccion = limpio(in.getDireccion());
        if (direccion != null && direccion.length() > MAX_DIRECCION)
            throw new GraphQLException("La dirección es demasiado larga");
        String url = urlNueva(in);

        if (documento != null) p.setDocumento(documento);
        if (nacimiento != null) p.setNacimiento(nacimiento.atStartOfDay());
        if (telefono != null) p.setTelefono(telefono);
        if (sexo != null) p.setSexo(sexo);
        if (direccion != null) p.setDireccion(direccion);
        if (documento != null || nacimiento != null || telefono != null || sexo != null || direccion != null)
            p = personaService.save(p);
        if (url != null) ubicacionRepository.guardar(f.getId(), url, usuarioId);
        return dto(p, url != null ? url : ubicacionRepository.findUrl(f.getId()).orElse(null));
    }

    private String documentoNuevo(Persona p, String valor) {
        String doc = PersonaService.sinDv(limpio(valor));
        if (doc == null) return null;
        if (limpio(p.getDocumento()) != null) {
            if (doc.equals(PersonaService.sinDv(p.getDocumento().trim()))) return null;
            throw soloRrhh("documento");
        }
        Persona otra = personaService.findByDocumento(doc);
        if (otra != null && !otra.getId().equals(p.getId()))
            throw new GraphQLException("Ese documento ya está cargado en el sistema. Avisá a RRHH.");
        return doc;
    }

    private LocalDate nacimientoNuevo(Persona p, String valor) {
        String texto = limpio(valor);
        if (texto == null) return null;
        LocalDate dia;
        try {
            dia = LocalDate.parse(texto);
        } catch (DateTimeParseException e) {
            throw new GraphQLException("La fecha de nacimiento no es válida");
        }
        if (!DatosFuncionario.sinNacimiento(p.getNacimiento())) {
            if (dia.equals(p.getNacimiento().toLocalDate())) return null;
            throw soloRrhh("fecha de nacimiento");
        }
        if (!dia.isBefore(LocalDate.now()) || dia.getYear() < 1900)
            throw new GraphQLException("La fecha de nacimiento no es válida");
        return dia;
    }

    private String telefonoNuevo(Persona p, String valor) {
        String tel = limpio(valor);
        if (tel == null) return null;
        String actual = limpio(p.getTelefono());
        if (actual != null) {
            if (tel.equals(actual)) return null;
            throw soloRrhh("teléfono");
        }
        if (tel.length() > MAX_TELEFONO || tel.replaceAll("\\D", "").length() < MIN_DIGITOS_TELEFONO)
            throw new GraphQLException("El teléfono no es válido");
        return tel;
    }

    private String urlNueva(MisDatosMobileInput in) {
        if (in.getLatitud() != null || in.getLongitud() != null) {
            String url = DatosFuncionario.urlDeCoordenadas(in.getLatitud(), in.getLongitud());
            if (url == null) throw new GraphQLException("La ubicación del GPS no es válida");
            return url;
        }
        if (limpio(in.getUbicacionUrl()) == null) return null;
        String url = DatosFuncionario.urlDeMaps(in.getUbicacionUrl());
        if (url == null)
            throw new GraphQLException("El enlace no es de Google Maps. Compartí tu domicilio desde Google Maps y pegá ese enlace.");
        return url;
    }

    private static GraphQLException soloRrhh(String dato) {
        return new GraphQLException("Ya tenés " + dato + " en el sistema: si hay que corregirlo, avisá a RRHH");
    }

    private static MisDatosMobileDto dto(Persona p, String url) {
        MisDatosMobileDto d = new MisDatosMobileDto();
        d.setDocumento(limpio(p.getDocumento()));
        d.setNacimiento(DatosFuncionario.sinNacimiento(p.getNacimiento())
                ? null : p.getNacimiento().toLocalDate().toString());
        d.setSexo(limpio(p.getSexo()) != null ? p.getSexo().trim().toUpperCase(Locale.ROOT) : null);
        d.setDireccion(limpio(p.getDireccion()));
        d.setTelefono(limpio(p.getTelefono()));
        d.setUbicacionUrl(url);
        d.setFaltantes(DatosFuncionario.faltantes(p, url != null).stream().map(Enum::name).collect(Collectors.toList()));
        return d;
    }

    private static String limpio(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
