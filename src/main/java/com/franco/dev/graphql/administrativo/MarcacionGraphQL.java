package com.franco.dev.graphql.administrativo;

import com.franco.dev.domain.administrativo.enums.TipoMarcacion;
import com.franco.dev.domain.administrativo.enums.Turno;

import com.franco.dev.domain.administrativo.Marcacion;
import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.graphql.administrativo.input.MarcacionInput;
import com.franco.dev.service.administrativo.MarcacionService;
import com.franco.dev.service.administrativo.helper.DistanciaMarcacion;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.impresion.ImpresionService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphqlErrorException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

@Component
public class MarcacionGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private com.franco.dev.service.rrhh.RrhhSecurityService seg;

    private static final Logger log = LoggerFactory.getLogger(MarcacionGraphQL.class);

    /** Cuantas veces se intenta guardar una marcacion que choca con otra transaccion. */
    static final int INTENTOS_GUARDADO = 5;

    /**
     * Techo de la espera antes del segundo intento; crece con cada uno. La espera real se sortea
     * por debajo de ese techo, y el sorteo es lo que importa: con una espera fija, las que
     * chocaron juntas reintentan juntas y vuelven a chocar. Medido contra una base real con 4
     * marcaciones simultaneas (MarcacionReintentoConcurrenteIT): con 3 intentos y espera fija, 4
     * de 24 se quedaban sin guardar.
     */
    static final long ESPERA_REINTENTO_MS = 120;

    static final String MENSAJE_CHOQUE =
            "No se pudo registrar la marcación porque se estaba guardando otra al mismo tiempo. Volvé a intentar.";

    /** Lo que Postgres cancela para que la aplicacion reintente: fallo de serializacion y deadlock. */
    private static final String SQLSTATE_SERIALIZACION = "40001";
    private static final String SQLSTATE_DEADLOCK = "40P01";

    @Autowired
    private MarcacionService service;

    @Autowired
    private UsuarioService usuarioService;

    @Autowired
    private SucursalService sucursalService;

    @Autowired
    private ImpresionService impresionService;

    @Autowired
    private com.franco.dev.service.administrativo.JornadaService jornadaService;

    /**
     * Sin rol RRHH, «Marcar horario» (PC compartida, cualquier funcionario elegido) solo lee las marcaciones de
     * otro desde hace este numero de dias: le alcanzan las de ayer y hoy para saber si la entrada esta abierta.
     * Un dia de margen por el huso: el desktop manda el inicio de ayer en UTC.
     */
    static final int DIAS_LECTURA_SIN_ROL = 2;

    /** Tope del PDF de jornadas: sin limite caia en la tabla entera (#714). */
    static final int DIAS_MAXIMOS_REPORTE = 366;

    public Optional<Marcacion> marcacion(Long id, Long sucursalId) {
        Optional<Marcacion> m = service.findById(new EmbebedPrimaryKey(id, sucursalId));
        seg.requireVerOPropio(m.map(Marcacion::getUsuario).map(u -> u.getId()).orElse(null));
        return m;
    }

    public Page<Marcacion> marcaciones(String fechaInicio, String fechaFin, Integer page, Integer size) {
        seg.requireVer();
        if (page == null)
            page = 0;
        if (size == null)
            size = 10;
        if (fechaInicio != null && fechaFin != null) {
            return service.findByFechaRange(fechaInicio, fechaFin, page, size);
        }
        return service.findAllPaged(page, size);
    }

    public Page<Marcacion> marcacionesPorUsuario(Long usuarioId, String fechaInicio, String fechaFin, Integer page,
            Integer size) {
        protegerLecturaDeOtro(usuarioId, fechaInicio, fechaFin);
        if (page == null)
            page = 0;
        if (size == null)
            size = 10;
        if (fechaInicio != null && fechaFin != null) {
            return service.findByUsuarioIdAndFechaRange(usuarioId, fechaInicio, fechaFin, page, size);
        }
        return service.findByUsuarioId(usuarioId, page, size);
    }

    /**
     * Las propias y las de quien tenga rol RRHH, sin limite. Las de otro funcionario sin rol, solo un rango
     * reciente: es lo que pide «Marcar horario» del desktop, que marca a cualquiera desde una PC compartida.
     */
    void protegerLecturaDeOtro(Long usuarioId, String fechaInicio, String fechaFin) {
        if (seg.esUsuarioActual(usuarioId) || seg.hasAnyRole(com.franco.dev.service.rrhh.RrhhSecurityService.TODOS)) {
            return;
        }
        LocalDate inicio = fecha(fechaInicio);
        LocalDate fin = fecha(fechaFin);
        LocalDate desde = LocalDate.now().minusDays(DIAS_LECTURA_SIN_ROL);
        if (inicio == null || fin == null || inicio.isBefore(desde) || fin.isBefore(inicio)) {
            seg.requireVer();
        }
    }

    /** El dia de un texto ISO ({@code yyyy-MM-dd} con hora o sin ella), o null si no se entiende. */
    static LocalDate fecha(String valor) {
        if (valor == null || valor.length() < 10) return null;
        try {
            return LocalDate.parse(valor.substring(0, 10));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /**
     * Guarda la marcacion, reintentando si choca con otra transaccion.
     *
     * MarcacionService.save corre en SERIALIZABLE y lee max(id) adentro: dos marcaciones casi
     * simultaneas —aunque sean de sucursales distintas— hacen que Postgres cancele una con
     * SQLState 40001 y "the transaction might succeed if retried". Nadie reintentaba, y a quien
     * marcaba le salia el texto de Hibernate (bodega, 06/10/2026 08:00:48).
     *
     * El reintento va aca y no sobre el servicio porque tiene que envolver a la transaccion, y
     * este metodo no es transaccional. Cada intento arma la entidad de nuevo desde el input: ver
     * {@link #guardar}.
     */
    public Marcacion saveMarcacion(MarcacionInput marcacion) {
        protegerMarcacion(marcacion);
        validarDistancia(marcacion);
        for (int intento = 1; ; intento++) {
            try {
                return guardar(marcacion);
            } catch (RuntimeException ex) {
                if (!esChoqueDeTransacciones(ex)) {
                    throw ex;
                }
                if (intento >= INTENTOS_GUARDADO) {
                    log.error("Marcación no guardada tras {} intentos por choque de transacciones. usuario={} sucursal={}",
                            intento, marcacion.getUsuarioId(), marcacion.getSucursalId(), ex);
                    throw errorDeChoque(ex);
                }
                log.warn("Choque de transacciones al guardar marcación, reintentando ({}/{}). usuario={} sucursal={}",
                        intento, INTENTOS_GUARDADO, marcacion.getUsuarioId(), marcacion.getSucursalId());
                if (!esperar(ThreadLocalRandom.current().nextLong(10, ESPERA_REINTENTO_MS * intento))) {
                    throw errorDeChoque(ex);
                }
            }
        }
    }

    /**
     * Sin RRHH GESTIONAR no se sobrescribe una marcacion (un id, exista o no) y la hora la pone el
     * servidor: los clientes ya mandan la hora del servidor, asi que solo se pierde la latencia. Una
     * tolerancia dejaria borrar justo la tardanza. Va una vez, antes de los reintentos.
     */
    private void protegerMarcacion(MarcacionInput m) {
        if (m == null || seg.hasAnyRole(com.franco.dev.service.rrhh.RrhhSecurityService.GESTIONAR)) return;
        if (m.getId() != null) seg.requireAnyRole(com.franco.dev.service.rrhh.RrhhSecurityService.GESTIONAR);
        // sin tipo, el servicio lo infiere de fechaSalida: inferirlo antes de anularla
        if (m.getTipo() == null && m.getFechaSalida() != null) m.setTipo(TipoMarcacion.SALIDA);
        m.setFechaEntrada(null);
        m.setFechaSalida(null);
    }

    /**
     * Mas de {@link DistanciaMarcacion#DISTANCIA_MAXIMA_M} metros de la sucursal no se marca.
     *
     * La distancia la calcula el servidor con la latitud y longitud recibidas, y es la que se
     * guarda: el {@code distanciaSucursalMetros} del cliente no se cree.
     *
     * Fuera de la regla: la edicion de una marcacion existente (con id, solo RRHH GESTIONAR) y el
     * desktop, que no manda GPS ni metodoRegistro. Una marcacion con metodoRegistro --todas las de
     * la PWA-- sin ubicacion se rechaza: si no, alcanzaba con no mandarla.
     */
    void validarDistancia(MarcacionInput m) {
        if (m == null || m.getId() != null) return;
        boolean conPosicion = DistanciaMarcacion.tienePosicion(m.getLatitud(), m.getLongitud());
        if (!conPosicion) {
            if (m.getMetodoRegistro() != null) {
                throw rechazo("No se recibió la ubicación del teléfono. Activá la ubicación y volvé a intentar.");
            }
            return;
        }

        Long sucursalId = m.getSucursalId() != null ? m.getSucursalId()
                : m.getSucursalEntradaId() != null ? m.getSucursalEntradaId() : m.getSucursalSalidaId();
        com.franco.dev.domain.empresarial.Sucursal sucursal =
                sucursalId == null ? null : sucursalService.findById(sucursalId).orElse(null);
        if (sucursal == null) {
            throw rechazo("No se indicó en qué sucursal se marca.");
        }
        double[] coords = DistanciaMarcacion.coordenadas(sucursal.getLocalizacion());
        if (coords == null) {
            throw rechazo("La sucursal " + sucursal.getNombre()
                    + " no tiene la ubicación cargada, así que no se puede verificar la distancia.");
        }

        int metros = DistanciaMarcacion.metros(coords[0], coords[1],
                m.getLatitud().doubleValue(), m.getLongitud().doubleValue());
        m.setDistanciaSucursalMetros(metros);
        if (DistanciaMarcacion.estaLejos(metros)) {
            log.info("Marcación rechazada por distancia: usuario={} sucursal={} metros={} precision={}",
                    m.getUsuarioId(), sucursalId, metros, m.getPrecisionGps());
            throw rechazo("Estás a " + metros + " m de " + sucursal.getNombre() + ". Solo se puede marcar a "
                    + DistanciaMarcacion.DISTANCIA_MAXIMA_M + " m o menos.");
        }
    }

    private static GraphqlErrorException rechazo(String mensaje) {
        return GraphqlErrorException.newErrorException().message(mensaje).build();
    }

    /**
     * Si en la cadena de causas hay un fallo de serializacion o un deadlock de Postgres.
     *
     * Se mira el SQLState y no la clase de Spring: ConcurrencyFailureException tambien cubre el
     * lock timeout y el bloqueo optimista, que no son este caso. Y se recorre la cadena porque
     * el fallo llega envuelto distinto segun donde salte: MarcacionService.procesarJornada lo
     * mete en un RuntimeException, y en el commit viene dentro de TransactionSystemException.
     */
    static boolean esChoqueDeTransacciones(Throwable ex) {
        int saltos = 0;
        for (Throwable causa = ex; causa != null && saltos < 20; causa = causa.getCause(), saltos++) {
            if (causa instanceof SQLException) {
                String estado = ((SQLException) causa).getSQLState();
                if (SQLSTATE_SERIALIZACION.equals(estado) || SQLSTATE_DEADLOCK.equals(estado)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Error listo para mostrar: GraphqlExceptionHandler desanida los GraphQLError, asi que llega
     * al cliente sin el prefijo "Exception while fetching data".
     */
    private static GraphqlErrorException errorDeChoque(RuntimeException causa) {
        return GraphqlErrorException.newErrorException().message(MENSAJE_CHOQUE).cause(causa).build();
    }

    /** Devuelve false si el hilo fue interrumpido: ahi no se reintenta. */
    private static boolean esperar(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException interrupcion) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Arma la entidad desde el input y la guarda. Un intento.
     *
     * Se arma de cero en cada intento, y no es un detalle: el intento fallido deja la entidad
     * con el id que calculo, MarcacionService.prepararMarcacion solo asigna id si viene nulo, y
     * guardar con un id ya puesto es un merge. Reusar el objeto mandaria un id viejo que otra
     * transaccion pudo haber ocupado, y pisaria la marcacion de otra persona.
     */
    private Marcacion guardar(MarcacionInput marcacion) {
        Marcacion e = new Marcacion();
        if (marcacion.getId() != null && marcacion.getSucursalId() != null) {
            Optional<Marcacion> existing = service
                    .findById(new EmbebedPrimaryKey(marcacion.getId(), marcacion.getSucursalId()));
            if (existing.isPresent()) {
                e = existing.get();
            } else {
                e.setId(marcacion.getId());
                e.setSucursalId(marcacion.getSucursalId());
            }
        } else {
            if (marcacion.getId() != null)
                e.setId(marcacion.getId());
            if (marcacion.getSucursalId() != null)
                e.setSucursalId(marcacion.getSucursalId());
        }
        if (marcacion.getDeviceId() != null)
            e.setDeviceId(marcacion.getDeviceId());
        if (marcacion.getDeviceInfo() != null)
            e.setDeviceInfo(marcacion.getDeviceInfo());
        if (marcacion.getCodigo() != null)
            e.setCodigo(marcacion.getCodigo());
        if (marcacion.getTipo() != null)
            e.setTipo(marcacion.getTipo());

        if (marcacion.getUsuarioId() != null) {
            e.setUsuario(usuarioService.findById(marcacion.getUsuarioId()).orElse(null));
        }

        if (marcacion.getSucursalEntradaId() != null) {
            e.setSucursalEntrada(sucursalService.findById(marcacion.getSucursalEntradaId()).orElse(null));
        } else if (marcacion.getSucursalId() != null) {
            e.setSucursalEntrada(sucursalService.findById(marcacion.getSucursalId()).orElse(null));
        }

        if (marcacion.getSucursalSalidaId() != null) {
            e.setSucursalSalida(sucursalService.findById(marcacion.getSucursalSalidaId()).orElse(null));
        } else if (marcacion.getSucursalId() != null
                && marcacion.getTipo() == com.franco.dev.domain.administrativo.enums.TipoMarcacion.SALIDA) {
            e.setSucursalSalida(sucursalService.findById(marcacion.getSucursalId()).orElse(null));
        }

        DateTimeFormatter formatter = DateTimeFormatter.ISO_DATE_TIME;
        if (marcacion.getFechaEntrada() != null) {
            e.setFechaEntrada(LocalDateTime.parse(marcacion.getFechaEntrada(), formatter));
        }
        if (marcacion.getFechaSalida() != null) {
            e.setFechaSalida(LocalDateTime.parse(marcacion.getFechaSalida(), formatter));
        }

        if (marcacion.getEsSalidaAlmuerzo() != null) {
            e.setEsSalidaAlmuerzo(marcacion.getEsSalidaAlmuerzo());
        }

        if (marcacion.getLatitud() != null)
            e.setLatitud(marcacion.getLatitud());
        if (marcacion.getLongitud() != null)
            e.setLongitud(marcacion.getLongitud());
        if (marcacion.getPrecisionGps() != null)
            e.setPrecisionGps(marcacion.getPrecisionGps());
        if (marcacion.getDistanciaSucursalMetros() != null)
            e.setDistanciaSucursalMetros(marcacion.getDistanciaSucursalMetros());

        // Como se identifico a la persona. Se copian solo si vinieron, igual que el resto:
        // el desktop llama a este mismo metodo y no los manda.
        if (marcacion.getMetodoRegistro() != null)
            e.setMetodoRegistro(marcacion.getMetodoRegistro());
        if (marcacion.getSimilitudFacial() != null)
            e.setSimilitudFacial(marcacion.getSimilitudFacial());
        if (marcacion.getMargenSegundoCandidato() != null)
            e.setMargenSegundoCandidato(marcacion.getMargenSegundoCandidato());

        return service.save(e);
    }

    public Marcacion reprocesarJornadaDeMarcacion(Long id, Long sucursalId) {
        seg.requireAnyRole(com.franco.dev.service.rrhh.RrhhSecurityService.GESTIONAR);
        return service.reprocesarJornadaDeMarcacion(id, sucursalId);
    }

    public String imprimirReporteMarcaciones(Long usuarioId, String fechaInicio, String fechaFin,
            Long usuarioResponsableId, Turno turno, Long sucursalEntradaId, Long sucursalSalidaId) {
        seg.requireVer();
        LocalDate inicio = fecha(fechaInicio);
        LocalDate fin = fecha(fechaFin);
        if (inicio == null || fin == null || fin.isBefore(inicio)) {
            throw rechazo("Elegí el rango de fechas del reporte.");
        }
        if (ChronoUnit.DAYS.between(inicio, fin) > DIAS_MAXIMOS_REPORTE) {
            throw rechazo("El reporte abarca como máximo " + DIAS_MAXIMOS_REPORTE + " días.");
        }
        // El responsable es quien lo pide: el usuarioResponsableId del cliente se ignora.
        com.franco.dev.domain.personas.Usuario usuarioReporte = seg.currentUsuario();

        // La misma consulta que la lista de la pantalla: el PDF imprime lo que se ve filtrado (#802).
        List<com.franco.dev.domain.administrativo.Jornada> jornadaList = jornadaService.findTodasDelHistorial(
                usuarioId, fechaInicio, fechaFin, turno, sucursalEntradaId, sucursalSalidaId);

        return impresionService.imprimirMarcaciones(jornadaList, fechaInicio, fechaFin, usuarioReporte);
    }

}
