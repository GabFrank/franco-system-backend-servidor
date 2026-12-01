package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.repository.financiero.MovimientoCajaVirtualRepository;
import com.franco.dev.repository.financiero.PdvCajaRepository;
import com.franco.dev.repository.financiero.RetiroRepository;
import com.franco.dev.service.empresarial.SucursalService;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Ingreso a la caja mayor del efectivo de una caja del PDV que cerró sin retiros (la sucursal se quedó sin luz y el
 * cajero no pudo hacer el retiro). No se crea un {@code Retiro}: esa tabla la numera la filial y se replica, y uno
 * creado acá chocaría con su secuencia. Son movimientos INGRESO con origen {@code CAJA_SIN_RETIRO}, uno por
 * moneda; los activos son la marca de «ya ingresada», y al anularlos la caja vuelve a quedar libre.
 *
 * <p>Este ingreso y los tres caminos que acreditan un retiro (verificación, ingreso directo y poller) toman el mismo
 * advisory lock por caja ({@link #ingresoActivo}): nunca entran los dos. No se toma la fila de {@code pdv_caja}:
 * llega por replicación y un {@code FOR UPDATE} frenaría al apply worker.</p>
 */
@Service
@AllArgsConstructor
public class CajaSinRetiroService {

    static final String ESPERA_LOCK = "15s";
    static final int TOPE_OBSERVACION = 200;
    /** Gs, R$ y US$: las monedas del retiro, las únicas que muestra el aviso de lo ingresado. */
    static final List<Long> MONEDAS = java.util.Arrays.asList(1L, 2L, 3L);
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd/MM/yy HH:mm");

    private final PdvCajaRepository pdvCajaRepository;
    private final RetiroRepository retiroRepository;
    private final MovimientoCajaVirtualRepository movimientoRepository;
    private final CajaVirtualService cajaVirtualService;
    private final MonedaService monedaService;
    private final SucursalService sucursalService;
    private final TesoreriaService tesoreriaService;
    private final TesoreriaSecurityService seguridad;
    private final BloqueoTransaccionalService bloqueo;

    @Getter
    @Setter
    public static class MontoMoneda {
        private Long monedaId;
        private BigDecimal monto;
    }

    static String clave(Long cajaId, Long sucId) {
        return "caja-sin-retiro:" + sucId + ":" + cajaId;
    }

    /**
     * Las cajas con ese número que el diálogo tiene que mostrar: las cerradas sin retiros vigentes, y las que ya
     * tienen un ingreso activo aunque se hayan reabierto (si no, ese ingreso quedaría invisible y el retiro que
     * haga el cajero, trabado sin explicación). El rol acotado ve solo las sucursales de su caja destino.
     */
    @Transactional(readOnly = true)
    public List<CajaSinRetiroDto> buscar(Long cajaId, Long sucId, Long cajaVirtualDestinoId) {
        List<PdvCaja> cajas;
        if (seguridad.esSoloCaja()) {
            List<Long> operables = sucursalesDelAcotado(sucId, cajaVirtualDestinoId);
            if (operables.isEmpty()) return Collections.emptyList();
            cajas = pdvCajaRepository.findByIdEnSucursales(cajaId, operables);
        } else {
            cajas = pdvCajaRepository.findByIdEnSucursal(cajaId, sucId);
        }
        List<CajaSinRetiroDto> lista = new ArrayList<>();
        for (PdvCaja c : cajas) {
            List<MovimientoCajaVirtual> ingreso = ingresoDe(c.getId(), c.getSucursalId());
            if (ingreso.isEmpty() && (c.getFechaCierre() == null
                    || retiroRepository.existsVigenteDeCaja(c.getId(), c.getSucursalId()))) {
                continue;
            }
            lista.add(dto(c, ingreso));
        }
        return lista;
    }

    /**
     * Carga los montos que llegaron de una caja cerrada sin retiros: un INGRESO por moneda con monto, en orden de
     * moneda (el mismo en que {@code TesoreriaService.anular} los revierte). Solo TESORERIA GESTIONAR (lo exige el
     * resolver): es plata sin declaración del PDV.
     */
    @Transactional
    public List<MovimientoCajaVirtual> ingresar(Long cajaId, Long sucId, Long cajaVirtualId, List<MontoMoneda> montos,
                                                String observacion, Usuario usuario) {
        if (cajaId == null || sucId == null || cajaVirtualId == null) {
            throw new GraphQLException("Faltan la caja, la sucursal o la caja mayor.");
        }
        seguridad.requireEscrituraCaja(cajaVirtualId);
        TreeMap<Long, BigDecimal> porMoneda = montosValidos(montos);

        ingresoActivo(cajaId, sucId).ifPresent(texto -> {
            throw new GraphQLException(texto + ": para volver a cargarla, anulá ese ingreso desde la caja mayor.");
        });
        PdvCaja caja = pdvCajaRepository.findByIdAndSucursalId(cajaId, sucId);
        if (caja == null) {
            throw new GraphQLException("No existe la caja #" + cajaId + " en la sucursal " + sucId + ".");
        }
        if (caja.getFechaCierre() == null) {
            throw new GraphQLException("La caja #" + cajaId + " sigue abierta: el cajero todavía puede hacer el retiro.");
        }
        if (retiroRepository.existsVigenteDeCaja(cajaId, sucId)) {
            throw new GraphQLException("La caja #" + cajaId + " tiene retiros: procesalos desde la lista de flotantes.");
        }
        CajaVirtual cajaMayor = cajaVirtualService.findById(cajaVirtualId)
                .orElseThrow(() -> new GraphQLException("Caja mayor no encontrada: " + cajaVirtualId));

        String descripcion = "Caja #" + cajaId + " de " + nombreSucursal(sucId) + " sin retiro";
        String obs = observacion == null ? "" : observacion.trim();
        if (!obs.isEmpty()) {
            descripcion += " — " + (obs.length() > TOPE_OBSERVACION ? obs.substring(0, TOPE_OBSERVACION) : obs);
        }
        List<MovimientoCajaVirtual> posteados = new ArrayList<>();
        for (java.util.Map.Entry<Long, BigDecimal> e : porMoneda.entrySet()) {
            Moneda moneda = monedaService.findById(e.getKey()).get();
            MovimientoCajaVirtual mov = new MovimientoCajaVirtual();
            mov.setCajaVirtual(cajaMayor);
            mov.setTipoMovimiento(CajaVirtualTipoMovimiento.INGRESO);
            mov.setCantidad(e.getValue().doubleValue());
            mov.setMoneda(moneda);
            mov.setUsuario(usuario);
            mov.setDescripcion(descripcion);
            mov.setReferenciaId(cajaId);
            mov.setOrigenTipo(OrigenMovimientoTipo.CAJA_SIN_RETIRO);
            mov.setOrigenId(cajaId);
            mov.setOrigenSucursalId(sucId);
            posteados.add(tesoreriaService.registrar(mov));
        }
        return posteados;
    }

    /** Lo que agregan los caminos del retiro al texto de {@link #ingresoActivo}. */
    public static final String ANULAR_ANTES_DEL_RETIRO = ": anulá ese ingreso desde la caja mayor antes de procesar este retiro.";

    /**
     * Toma el lock de la caja (hasta el fin de la transacción) y, si ya tiene un ingreso sin retiro activo, devuelve
     * «La caja #N ya se ingresó sin retiro en X por Y el …» para el usuario. Lo llaman también los caminos del
     * retiro, después de tomar la fila del retiro.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<String> ingresoActivo(Long cajaId, Long sucId) {
        if (cajaId == null || sucId == null) return Optional.empty();
        bloqueo.tomar(clave(cajaId, sucId), ESPERA_LOCK);
        List<MovimientoCajaVirtual> ingreso = ingresoDe(cajaId, sucId);
        if (ingreso.isEmpty()) return Optional.empty();
        MovimientoCajaVirtual m = ingreso.get(0);
        return Optional.of("La caja #" + cajaId + " ya se ingresó sin retiro en "
                + (m.getCajaVirtual() != null ? m.getCajaVirtual().getNombre() : "una caja mayor")
                + " por " + nombreUsuario(m.getUsuario())
                + (m.getCreadoEn() != null ? " el " + m.getCreadoEn().format(FECHA) : ""));
    }

    private List<MovimientoCajaVirtual> ingresoDe(Long cajaId, Long sucId) {
        return movimientoRepository.findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue(
                OrigenMovimientoTipo.CAJA_SIN_RETIRO, cajaId, sucId);
    }

    /** Montos por moneda, en los decimales de la moneda. Las monedas en cero se saltean; todas en cero no. */
    private TreeMap<Long, BigDecimal> montosValidos(List<MontoMoneda> montos) {
        TreeMap<Long, BigDecimal> porMoneda = new TreeMap<>();
        java.util.Set<Long> vistas = new java.util.HashSet<>();
        for (MontoMoneda m : montos != null ? montos : Collections.<MontoMoneda>emptyList()) {
            if (m == null || m.getMonedaId() == null || m.getMonto() == null) continue;
            if (!MONEDAS.contains(m.getMonedaId())) {
                throw new GraphQLException("Solo se ingresan guaraníes, reales y dólares.");
            }
            Moneda moneda = monedaService.findById(m.getMonedaId())
                    .orElseThrow(() -> new GraphQLException("Moneda no encontrada: " + m.getMonedaId()));
            if (!vistas.add(moneda.getId())) {
                throw new GraphQLException("La moneda " + moneda.getDenominacion() + " está repetida.");
            }
            if (m.getMonto().signum() < 0) {
                throw new GraphQLException("El monto en " + moneda.getDenominacion() + " no puede ser negativo.");
            }
            int decimales = RetiroVerificacionService.decimalesDe(moneda);
            BigDecimal redondeado = m.getMonto().setScale(decimales, RoundingMode.HALF_UP);
            // El cliente manda Float: 30.299999999999997 es ruido, 1000,5 Gs es un error.
            if (m.getMonto().subtract(redondeado).abs().compareTo(new BigDecimal("0.000001")) >= 0) {
                throw new GraphQLException("El monto en " + moneda.getDenominacion() + " admite hasta "
                        + decimales + " decimales.");
            }
            if (redondeado.signum() > 0) porMoneda.put(moneda.getId(), redondeado);
        }
        if (porMoneda.isEmpty()) {
            throw new GraphQLException("Cargá el monto de al menos una moneda.");
        }
        return porMoneda;
    }

    /** Las sucursales del rol acotado, recortadas a la caja destino y al filtro (mismo criterio que los flotantes). */
    private List<Long> sucursalesDelAcotado(Long sucId, Long cajaVirtualDestinoId) {
        List<Long> operables = new ArrayList<>(seguridad.sucursalesOperablesIds());
        if (cajaVirtualDestinoId != null) operables.retainAll(seguridad.sucursalesDeCajaIds(cajaVirtualDestinoId));
        if (sucId != null) operables.retainAll(Collections.singletonList(sucId));
        return operables;
    }

    private CajaSinRetiroDto dto(PdvCaja c, List<MovimientoCajaVirtual> ingreso) {
        CajaSinRetiroDto d = new CajaSinRetiroDto();
        d.setCajaId(c.getId());
        d.setSucursalId(c.getSucursalId());
        d.setSucursalNombre(nombreSucursal(c.getSucursalId()));
        d.setCajero(c.getUsuario() != null ? nombreUsuario(c.getUsuario()) : null);
        d.setFechaCierre(c.getFechaCierre());
        d.setAbierta(c.getFechaCierre() == null);
        if (!ingreso.isEmpty()) {
            MovimientoCajaVirtual m = ingreso.get(0);
            d.setCajaVirtualNombre(m.getCajaVirtual() != null ? m.getCajaVirtual().getNombre() : null);
            d.setUsuario(nombreUsuario(m.getUsuario()));
            d.setIngresadoEn(m.getCreadoEn());
            for (MovimientoCajaVirtual mov : ingreso) {
                Long monedaId = mov.getMoneda() != null ? mov.getMoneda().getId() : null;
                // Monedas fijas 1/2/3, igual que el retiro.
                if (Long.valueOf(1L).equals(monedaId)) d.setMontoGs(suma(d.getMontoGs(), mov.getCantidad()));
                else if (Long.valueOf(2L).equals(monedaId)) d.setMontoRs(suma(d.getMontoRs(), mov.getCantidad()));
                else if (Long.valueOf(3L).equals(monedaId)) d.setMontoDs(suma(d.getMontoDs(), mov.getCantidad()));
            }
        }
        return d;
    }

    private static Double suma(Double a, Double b) {
        return b == null ? a : (a == null ? b : a + b);
    }

    private String nombreSucursal(Long sucId) {
        return sucursalService.findById(sucId)
                .map(com.franco.dev.domain.empresarial.Sucursal::getNombre)
                .orElse("Sucursal " + sucId);
    }

    private static String nombreUsuario(Usuario u) {
        if (u == null) return "el sistema";
        if (u.getPersona() != null && u.getPersona().getNombre() != null) return u.getPersona().getNombre();
        return u.getNickname();
    }
}
