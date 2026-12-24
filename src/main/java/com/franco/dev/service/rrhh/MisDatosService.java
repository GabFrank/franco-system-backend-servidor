package com.franco.dev.service.rrhh;

import com.franco.dev.domain.general.Ciudad;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.FuncionarioDocumento;
import com.franco.dev.domain.rrhh.FuncionarioUbicacion;
import com.franco.dev.domain.rrhh.enums.FuncionarioDocumentoTipo;
import com.franco.dev.graphql.rrhh.input.MisDatosMobileInput;
import com.franco.dev.repository.general.CiudadRepository;
import com.franco.dev.repository.rrhh.FuncionarioDocumentoRepository;
import com.franco.dev.repository.rrhh.FuncionarioUbicacionRepository;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.rrhh.builder.DatosFuncionario;
import com.franco.dev.service.rrhh.dto.MisDatosMobileDto;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Los datos que el funcionario completa por su cuenta en la app (#794). Quien llama resuelve el funcionario
 * desde la sesion: este servicio no recibe ids del cliente.
 */
@Slf4j
@Service
@AllArgsConstructor
public class MisDatosService {

    private static final int MIN_DIGITOS_TELEFONO = 6;
    /** Edad minima para trabajar: mas cerca de hoy es un error al elegir el año, y despues solo lo corrige RRHH. */
    private static final int MIN_EDAD = 14;
    private static final int MAX_TELEFONO = 30;
    private static final int MAX_DIRECCION = 300;
    private static final int MAX_EMAIL = 150;
    /** Topes de las columnas de funcionario (V169.0). */
    private static final int MAX_EMERGENCIA_NOMBRE = 150;
    private static final int MAX_EMERGENCIA_TELEFONO = 50;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final String OBSERVACION_FOTO = "CARGADA DESDE LA APP";

    private final PersonaService personaService;
    private final FuncionarioUbicacionRepository ubicacionRepository;
    private final CiudadRepository ciudadRepository;
    private final FuncionarioDocumentoRepository documentoRepository;
    private final FuncionarioDocumentoService documentoService;
    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public List<DatosFuncionario.Dato> faltantes(Funcionario f) {
        return DatosFuncionario.faltantes(f, ubicacionRepository.findUrl(f.getId()).isPresent(), tieneFoto(f.getId()));
    }

    @Transactional(readOnly = true)
    public MisDatosMobileDto datos(Funcionario f, Usuario u) {
        return dto(f, u, ubicacionRepository.findUrl(f.getId()).orElse(null), tieneFoto(f.getId()));
    }

    @Transactional(readOnly = true)
    public FuncionarioUbicacion ubicacion(Long funcionarioId) {
        return ubicacionRepository.findByFuncionarioId(funcionarioId).orElse(null);
    }

    /** La foto de perfil propia como data URI, o null. */
    @Transactional(readOnly = true)
    public String miFoto(Funcionario f) {
        return fotoVigente(f.getId()).map(d -> documentoService.getContenidoBase64(d.getId())).orElse(null);
    }

    /**
     * Guarda lo que viene con valor. Nacimiento, telefono y correo ya cargados los corrige RRHH; mandar el mismo valor
     * se acepta, para que reintentar despues de un corte no quede trabado. El documento lo carga siempre RRHH:
     * identifica a la persona en todo el sistema y aca nadie lo verificaria. La foto, una vez cargada, tambien.
     */
    @Transactional
    public MisDatosMobileDto guardar(Funcionario f, MisDatosMobileInput in, Usuario u) {
        Persona p = f.getPersona();
        // Primero se valida todo: la persona esta en la sesion de Hibernate y asignarla ya la modifica.
        LocalDate nacimiento = nacimientoNuevo(p, in.getNacimiento());
        String telefono = telefonoNuevo(p, in.getTelefono());
        String sexo = limpio(in.getSexo());
        if (sexo != null && !sexo.equals("M") && !sexo.equals("F"))
            throw new GraphQLException("El sexo tiene que ser M o F");
        String direccion = limpio(in.getDireccion());
        if (direccion != null && direccion.length() > MAX_DIRECCION)
            throw new GraphQLException("La dirección es demasiado larga");
        Ciudad ciudad = in.getCiudadId() == null ? null : ciudadRepository.findById(in.getCiudadId())
                .orElseThrow(() -> new GraphQLException("La ciudad no existe"));
        String email = emailNuevo(p, u, in.getEmail());
        String emergenciaNombre = limpio(in.getContactoEmergenciaNombre());
        if (emergenciaNombre != null && emergenciaNombre.length() > MAX_EMERGENCIA_NOMBRE)
            throw new GraphQLException("El nombre del contacto de emergencia es demasiado largo");
        String emergenciaTelefono = limpio(in.getContactoEmergenciaTelefono());
        if (emergenciaTelefono != null && (emergenciaTelefono.length() > MAX_EMERGENCIA_TELEFONO
                || emergenciaTelefono.replaceAll("\\D", "").length() < MIN_DIGITOS_TELEFONO))
            throw new GraphQLException("El teléfono de emergencia no es válido");
        Ubicacion ubicacion = ubicacionNueva(in);
        byte[] foto = null;
        if (limpio(in.getFotoBase64()) != null) {
            try {
                foto = DatosFuncionario.fotoJpeg(in.getFotoBase64());
            } catch (IllegalArgumentException e) {
                throw new GraphQLException(e.getMessage());
            }
        }

        if (nacimiento != null) p.setNacimiento(nacimiento.atStartOfDay());
        if (telefono != null) p.setTelefono(telefono);
        if (sexo != null) p.setSexo(sexo);
        if (direccion != null) p.setDireccion(direccion);
        if (ciudad != null) p.setCiudad(ciudad);
        if (email != null) p.setEmail(email);
        if (nacimiento != null || telefono != null || sexo != null || direccion != null || ciudad != null
                || email != null)
            p = personaService.save(p);

        // Solo esas dos columnas: guardar el funcionario entero pisaria lo que RRHH este editando del legajo.
        Funcionario vista = copiaEmergencia(f, p);
        if (emergenciaNombre != null || emergenciaTelefono != null) {
            String nombre = emergenciaNombre != null ? emergenciaNombre.toUpperCase(Locale.ROOT) : null;
            jdbc.update("update personas.funcionario set contacto_emergencia_nombre = coalesce(?, contacto_emergencia_nombre),"
                    + " contacto_emergencia_telefono = coalesce(?, contacto_emergencia_telefono) where id = ?",
                    nombre, emergenciaTelefono, f.getId());
            if (nombre != null) vista.setContactoEmergenciaNombre(nombre);
            if (emergenciaTelefono != null) vista.setContactoEmergenciaTelefono(emergenciaTelefono);
        }

        String url = ubicacionRepository.findUrl(f.getId()).orElse(null);
        if (ubicacion != null) {
            if (url != null && !url.equals(ubicacion.url))
                log.info("Funcionario {} cambia su ubicacion: antes {}", f.getId(), url);
            ubicacionRepository.guardar(f.getId(), ubicacion.url, ubicacion.origen, ubicacion.precision,
                    u != null ? u.getId() : null);
            url = ubicacion.url;
        }

        boolean conFoto = foto != null ? guardarFoto(f, foto) : tieneFoto(f.getId());
        return dto(vista, u, url, conFoto);
    }

    /** Siempre termina con una foto cargada: si ya habia una (otra pestaña, un reenvio tras un corte) no se cambia. */
    private boolean guardarFoto(Funcionario f, byte[] foto) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtext('rrhh-foto-perfil'), ?::int)", Object.class,
                f.getId().intValue());
        if (tieneFoto(f.getId())) return true;
        String archivo = documentoService.guardarArchivo(f.getId(), FuncionarioDocumentoTipo.FOTO_PERFIL.name(),
                "jpg", foto);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) documentoService.borrarArchivo(archivo);
                }
            });
        }
        FuncionarioDocumento d = new FuncionarioDocumento();
        d.setFuncionario(f);
        d.setTipo(FuncionarioDocumentoTipo.FOTO_PERFIL);
        d.setNombreArchivo(archivo);
        d.setRutaRelativa("rrhh/funcionario-documentos/" + archivo);
        d.setMimeType("image/jpeg");
        d.setTamanoBytes((long) foto.length);
        d.setObservacion(OBSERVACION_FOTO);
        documentoService.save(d);
        return true;
    }

    private boolean tieneFoto(Long funcionarioId) {
        return fotoVigente(funcionarioId).isPresent();
    }

    private Optional<FuncionarioDocumento> fotoVigente(Long funcionarioId) {
        return documentoRepository.findFirstByFuncionarioIdAndTipoAndAnuladoFalseOrderByFechaSubidaDesc(
                funcionarioId, FuncionarioDocumentoTipo.FOTO_PERFIL);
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
        if (dia.isAfter(LocalDate.now().minusYears(MIN_EDAD)) || dia.getYear() < 1900)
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

    /** El correo es el de la cuenta: a ese llega el codigo para recuperar la contraseña. Se carga una vez. */
    private String emailNuevo(Persona p, Usuario u, String valor) {
        String email = limpio(valor);
        if (email == null) return null;
        email = email.toLowerCase(Locale.ROOT);
        String actual = emailDeLaCuenta(p, u);
        if (actual != null) {
            if (email.equalsIgnoreCase(actual)) return null;
            throw soloRrhh("correo");
        }
        if (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches())
            throw new GraphQLException("El correo no es válido");
        return email;
    }

    private static String emailDeLaCuenta(Persona p, Usuario u) {
        String delUsuario = u != null ? limpio(u.getEmail()) : null;
        return delUsuario != null ? delUsuario : limpio(p.getEmail());
    }

    private static final class Ubicacion {
        final String url;
        final String origen;
        final Double precision;

        Ubicacion(String url, String origen, Double precision) {
            this.url = url;
            this.origen = origen;
            this.precision = precision;
        }
    }

    /** Solo coordenadas: del GPS en la casa o de un punto marcado en el mapa de la app. El enlace lo arma el central. */
    private Ubicacion ubicacionNueva(MisDatosMobileInput in) {
        if (in.getLatitud() == null && in.getLongitud() == null) return null;
        String url = DatosFuncionario.urlDeCoordenadas(in.getLatitud(), in.getLongitud());
        if (url == null) throw new GraphQLException("La ubicación no es válida");
        String origen = limpio(in.getOrigenUbicacion());
        if ("MAPA".equals(origen)) return new Ubicacion(url, origen, null);
        if (!"GPS".equals(origen)) throw new GraphQLException("Falta indicar cómo se tomó la ubicación");
        Double precision = in.getPrecision();
        if (precision == null || precision.isNaN() || precision < 0)
            throw new GraphQLException("La ubicación del GPS no trae su margen de error");
        if (precision > DatosFuncionario.MAX_PRECISION_GPS_M)
            throw new GraphQLException("El GPS marcó con un margen de " + Math.round(precision)
                    + " m. Esperá unos segundos, mejor cerca de una ventana o afuera, y volvé a intentar.");
        return new Ubicacion(url, origen, precision);
    }

    private static Funcionario copiaEmergencia(Funcionario f, Persona p) {
        Funcionario v = new Funcionario();
        v.setId(f.getId());
        v.setPersona(p);
        v.setContactoEmergenciaNombre(f.getContactoEmergenciaNombre());
        v.setContactoEmergenciaTelefono(f.getContactoEmergenciaTelefono());
        return v;
    }

    private static GraphQLException soloRrhh(String dato) {
        return new GraphQLException("Ya tenés " + dato + " en el sistema: si hay que corregirlo, avisá a RRHH");
    }

    private static MisDatosMobileDto dto(Funcionario f, Usuario u, String url, boolean tieneFoto) {
        Persona p = f.getPersona();
        MisDatosMobileDto d = new MisDatosMobileDto();
        d.setDocumento(limpio(p.getDocumento()));
        d.setNacimiento(DatosFuncionario.sinNacimiento(p.getNacimiento())
                ? null : p.getNacimiento().toLocalDate().toString());
        d.setSexo(limpio(p.getSexo()) != null ? p.getSexo().trim().toUpperCase(Locale.ROOT) : null);
        d.setDireccion(limpio(p.getDireccion()));
        d.setCiudad(p.getCiudad());
        d.setTelefono(limpio(p.getTelefono()));
        d.setEmail(emailDeLaCuenta(p, u));
        d.setContactoEmergenciaNombre(limpio(f.getContactoEmergenciaNombre()));
        d.setContactoEmergenciaTelefono(limpio(f.getContactoEmergenciaTelefono()));
        d.setTieneFoto(tieneFoto);
        d.setUbicacionUrl(url);
        d.setFaltantes(DatosFuncionario.faltantes(f, url != null, tieneFoto).stream().map(Enum::name)
                .collect(Collectors.toList()));
        return d;
    }

    private static String limpio(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
