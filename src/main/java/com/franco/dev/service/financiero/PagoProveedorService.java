package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.domain.financiero.Chequera;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoBancario;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.PagoSolicitudDetalle;
import com.franco.dev.domain.financiero.enums.*;
import com.franco.dev.domain.operaciones.Pago;
import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.enums.PagoEstado;
import com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.repository.financiero.CajaVirtualRepository;
import com.franco.dev.repository.financiero.MonedaRepository;
import com.franco.dev.service.operaciones.PagoService;
import com.franco.dev.service.operaciones.SolicitudPagoService;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * CPP — pago de solicitudes de pago (proveedor). SolicitudPago actúa como CPP (central-only) y es
 * la <b>única fuente de verdad</b> de la deuda (montoPagado/estado; sin ledger de proveedor).
 * <p>
 * Un pago es un <b>evento</b> ({@link Pago}) que agrupa varias notas y varias líneas (mixto:
 * caja mayor / cuenta bancaria / ajuste Fx). Los movimientos físicos se <b>consolidan</b> por
 * (fuente, caja/cuenta, moneda): un único MovimientoCajaVirtual/MovimientoBancario por grupo,
 * descripción "Pago a {proveedor}". Cada {@link PagoSolicitudDetalle} referencia el movimiento
 * consolidado y el evento (pagoId), lo que permite anular todo el evento de una sola vez.
 */
@Service
@AllArgsConstructor
public class PagoProveedorService {

    private static final BigDecimal TOLERANCIA = new BigDecimal("0.005");

    private final SolicitudPagoService solicitudPagoService;
    private final PagoService pagoService;
    private final TesoreriaService tesoreriaService;
    private final BancoLedgerService bancoLedgerService;
    private final ChequeGestionService chequeGestionService;
    private final com.franco.dev.repository.financiero.ChequeraRepository chequeraRepository;
    private final CajaVirtualRepository cajaVirtualRepository;
    private final MonedaRepository monedaRepository;
    private final com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository detalleRepository;
    private final TesoreriaSecurityService seguridad;
    private final com.franco.dev.repository.financiero.MovimientoBancarioRepository movimientoBancarioRepository;
    private final PreGastoService preGastoService;
    private final GastoTesoreriaService gastoTesoreriaService;
    // Sin ciclo: ValeService no conoce el motor de pago (el que sí lo usa es ValeTesoreriaService).
    private final com.franco.dev.service.rrhh.ValeService valeService;
    private final com.franco.dev.service.rrhh.LiquidacionSueldoService liquidacionSueldoService;
    private final com.franco.dev.service.rrhh.LiquidacionFinalService liquidacionFinalService;
    private final com.franco.dev.service.rrhh.AguinaldoService aguinaldoService;
    private final IdempotenciaService idempotenciaService;

    /** Nombre de la operacion en {@code financiero.operacion_idempotente}. */
    static final String OPERACION_PAGAR_MIXTO = "PAGAR_SOLICITUDES_MIXTO";

    /** Una línea de pago (pago mixto). Puede ser fuente AJUSTE (diferencia de cambio). */
    @Data
    public static class LineaPago {
        private FuentePago fuente;
        private Long cajaVirtualId;
        private Long cuentaBancariaId;
        private Long monedaId;
        private BigDecimal monto;          // monto de la línea en su moneda
        private BigDecimal cotizacion;     // hacia la moneda de la solicitud
        private BigDecimal montoSolicitud; // monto convertido a la moneda de la solicitud (magnitud)
        private Boolean descuento;         // ajuste Fx a favor (pagó de menos): suma a la deuda saldada
        private Boolean aumento;           // ajuste Fx en contra (pagó de más): resta de la deuda saldada
        // --- Fuente CHEQUE: 1 cheque físico por chequeRef (aunque el FIFO lo reparta entre notas) ---
        private Long chequeRef;                      // agrupa las partes de un mismo cheque
        private Long chequeraId;
        private Boolean diferido;
        private java.time.LocalDateTime fechaEmision; // fecha de emisión (fechaEntrega del cheque)
        private java.time.LocalDateTime fechaPago;    // vencimiento del cheque
        private String beneficiario;                  // default = nombre del proveedor
        private Boolean nominal;                       // true nominal, false al portador
    }

    /** Una línea de pago en lote desde la caja mayor (misma moneda, efectivo). */
    @Data
    public static class PagoLote {
        private Long solicitudId;
        private Long monedaId;
        private BigDecimal monto;
    }

    /** Una solicitud con su subset de líneas de pago (pago mixto multi-fuente). */
    @Data
    public static class SolicitudConLineas {
        private Long solicitudId;
        private List<LineaPago> lineas;
    }



    /**
     * Desglose de un evento de pago: que documentos se pagaron y cuanto se imputo a cada uno.
     *
     * <p>Es lo que responde la pregunta que el movimiento consolidado no puede contestar solo.
     * Se arma desde {@code PagoSolicitudDetalle}, que ya guarda una fila por documento y linea:
     * se agrupan por solicitud y se suman los {@code montoSolicitud}.</p>
     *
     * <p><b>Acotado por el ACL de cajas.</b> Las observaciones de una solicitud de RRHH traen el
     * nombre del funcionario y el concepto ("LIQUIDACION 2026-07 #123 - JUAN PEREZ"), asi que el
     * detalle expone sueldos. Solo se devuelven los items pagados desde una caja que el usuario
     * puede leer; los pagados 100% por banco o cheque no tienen caja y se muestran a quien ya
     * puede ver el evento. Sin este filtro alcanzaba con iterar pagoId — que es correlativo —
     * para leer la nomina entera.</p>
     */
    @Transactional(readOnly = true)
    public List<com.franco.dev.service.financiero.dto.DetallePagoItemDto> detalleDePago(Long pagoId) {
        java.util.List<Long> visibles = seguridad.cajasVisiblesIds();   // null = ve todas
        boolean acotado = seguridad.esSoloCaja();
        java.util.LinkedHashMap<Long, java.math.BigDecimal> imputadoPorSolicitud = new java.util.LinkedHashMap<>();
        for (com.franco.dev.domain.financiero.PagoSolicitudDetalle d
                : detalleRepository.findByPagoIdOrderByCreadoEnAsc(pagoId)) {
            if (Boolean.TRUE.equals(d.getAnulado())) continue;
            // El rol acotado no ve lo pagado por banco o cheque: no tiene caja que lo delimite.
            if (acotado && d.getCajaVirtualId() == null) continue;
            if (visibles != null && d.getCajaVirtualId() != null && !visibles.contains(d.getCajaVirtualId())) {
                continue;   // pagado desde una caja que este usuario no puede ver
            }
            java.math.BigDecimal aporte = d.getMontoSolicitud() != null ? d.getMontoSolicitud() : java.math.BigDecimal.ZERO;
            imputadoPorSolicitud.merge(d.getSolicitudPagoId(), aporte, java.math.BigDecimal::add);
        }
        List<com.franco.dev.service.financiero.dto.DetallePagoItemDto> out = new ArrayList<>();
        for (java.util.Map.Entry<Long, java.math.BigDecimal> e : imputadoPorSolicitud.entrySet()) {
            SolicitudPago sp = solicitudPagoService.findById(e.getKey()).orElse(null);
            if (sp == null) continue;
            // Ni lo que otro pagó desde su caja y no es suyo (un sueldo, la compra de otra sucursal).
            if (acotado && !pagableEnModoAcotado(sp)) continue;
            com.franco.dev.service.financiero.dto.DetallePagoItemDto i =
                    new com.franco.dev.service.financiero.dto.DetallePagoItemDto();
            i.setSolicitudPagoId(sp.getId());
            i.setTipo(sp.getTipo() != null ? sp.getTipo().name() : null);
            i.setDescripcion(sp.getObservaciones());
            i.setProveedorNombre(sp.getProveedor() != null && sp.getProveedor().getPersona() != null
                    ? sp.getProveedor().getPersona().getNombre() : null);
            if (sp.getMoneda() != null) {
                i.setMonedaDenominacion(sp.getMoneda().getDenominacion());
                i.setMonedaSimbolo(sp.getMoneda().getSimbolo());
                i.setDecimales(sp.getMoneda().getDecimales());
            }
            i.setMontoImputado(e.getValue());
            i.setMontoTotal(sp.getMontoTotal());
            i.setMontoPagado(sp.getMontoPagado());
            i.setEstado(sp.getEstado() != null ? sp.getEstado().name() : null);
            out.add(i);
        }
        return out;
    }

    // ─────────────── Concepto del evento de pago: etiqueta + origen del movimiento ───────────────

    /**
     * Que se esta pagando en este evento. El dialogo agrupa por modo, asi que en la practica un
     * evento tiene un solo concepto; MIXTO existe por defensa (llamadas por API).
     */
    private enum ConceptoEvento { COMPRA, GASTO, VALE, LIQUIDACION, FINIQUITO, AGUINALDO, MIXTO }

    /**
     * Clasifica el evento por el tipo de sus solicitudes. Las de tipo RRHH se desambiguan
     * preguntandole a cada modulo cual es dueno de la obligacion: el tipo RRHH es uno solo para
     * vale, liquidacion, finiquito y aguinaldo.
     */
    private ConceptoEvento clasificar(List<SolicitudPago> sols) {
        ConceptoEvento unico = null;
        for (SolicitudPago sp : sols) {
            ConceptoEvento c;
            if (sp.getTipo() == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO) {
                c = ConceptoEvento.GASTO;
            } else if (sp.getTipo() == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH) {
                c = conceptoRrhh(sp.getId());
            } else {
                c = ConceptoEvento.COMPRA;
            }
            if (unico == null) unico = c;
            else if (unico != c) return ConceptoEvento.MIXTO;
        }
        return unico != null ? unico : ConceptoEvento.COMPRA;
    }

    /** Cual de los modulos de RRHH es dueno de la obligacion. Vale es el caso mas comun: se pregunta primero. */
    private ConceptoEvento conceptoRrhh(Long solicitudPagoId) {
        if (valeService.tieneSolicitud(solicitudPagoId)) return ConceptoEvento.VALE;
        if (liquidacionSueldoService.tieneSolicitud(solicitudPagoId)) return ConceptoEvento.LIQUIDACION;
        if (liquidacionFinalService.tieneSolicitud(solicitudPagoId)) return ConceptoEvento.FINIQUITO;
        if (aguinaldoService.tieneSolicitud(solicitudPagoId)) return ConceptoEvento.AGUINALDO;
        return ConceptoEvento.VALE;   // obligacion RRHH huerfana: se etiqueta como vale
    }

    /**
     * Responsable del movimiento del pago: el de las solicitudes, si todas tienen el mismo. Con
     * responsables distintos (o alguna sin él) el movimiento queda sin responsable: nombrar a uno
     * solo seria falso para los demas documentos del evento.
     */
    private static com.franco.dev.domain.personas.Funcionario responsableComun(List<SolicitudPago> sols) {
        com.franco.dev.domain.personas.Funcionario comun = null;
        for (SolicitudPago sp : sols) {
            com.franco.dev.domain.personas.Funcionario r = sp.getResponsable();
            if (r == null || r.getId() == null) return null;
            if (comun == null) comun = r;
            else if (!comun.getId().equals(r.getId())) return null;
        }
        return comun;
    }

    /** Origen del movimiento, para que el historial de caja diga el concepto real y no "Compra". */
    private OrigenMovimientoTipo origenDe(ConceptoEvento c) {
        switch (c) {
            case GASTO:       return OrigenMovimientoTipo.GASTO;
            case VALE:        return OrigenMovimientoTipo.RRHH_VALE;
            case LIQUIDACION: return OrigenMovimientoTipo.RRHH_LIQUIDACION_SUELDO;
            case FINIQUITO:   return OrigenMovimientoTipo.RRHH_LIQUIDACION_FINAL;
            case AGUINALDO:   return OrigenMovimientoTipo.RRHH_AGUINALDO;
            default:          return OrigenMovimientoTipo.PAGO_CPP;
        }
    }

    /**
     * Descripcion del movimiento consolidado.
     *
     * <p>Con un solo documento se muestra su descripcion especifica. Con varios <b>no</b> se
     * puede mostrar la de uno solo: seria informacion equivocada sobre un asiento que paga a
     * todos. En ese caso se etiqueta el evento y el desglose se consulta con el detalle del
     * pago (cada documento tiene su fila en {@code PagoSolicitudDetalle}).</p>
     */
    private String etiquetaDe(ConceptoEvento c, List<SolicitudPago> sols, boolean tieneProveedor, String provNombre) {
        int n = sols.size();
        if (n > 1) {
            switch (c) {
                case GASTO:       return "Pago consolidado de " + n + " gastos";
                case VALE:        return "Pago consolidado de " + n + " vales";
                case LIQUIDACION: return "Pago consolidado de " + n + " liquidaciones";
                case FINIQUITO:   return "Pago consolidado de " + n + " finiquitos";
                case AGUINALDO:   return "Pago consolidado de " + n + " aguinaldos";
                case COMPRA:      return (tieneProveedor ? "Pago a " + provNombre : "Pago a proveedor")
                                        + " (" + n + " notas)";
                default:          return "Pago consolidado de " + n + " documentos";
            }
        }
        SolicitudPago sp = sols.isEmpty() ? null : sols.get(0);
        if (sp == null) return tieneProveedor ? ("Pago a " + provNombre) : "Pago";
        if (c == ConceptoEvento.GASTO) {
            // Gasto: descripcion rica → "#id - categoria - beneficiario - descripcion".
            String cat = sp.getTipoGasto() != null ? sp.getTipoGasto().getDescripcion() : "Sin categoría";
            String benef = tieneProveedor ? provNombre : "—";
            String desc = sp.getObservaciones() != null ? sp.getObservaciones() : "";
            return "#" + sp.getId() + " - " + cat + " - " + benef + " - " + desc;
        }
        if (c != ConceptoEvento.COMPRA) {
            // RRHH: la observacion de la solicitud ya trae "VALE #id - FUNCIONARIO - MOTIVO",
            // "LIQUIDACION 2026-07 #id - FUNCIONARIO", etc.
            String desc = sp.getObservaciones();
            if (desc != null && !desc.trim().isEmpty()) return desc;
        }
        return tieneProveedor ? ("Pago a " + provNombre) : "Pago de gasto";
    }

    /** Aporte firmado a la deuda saldada: aumento resta, todo lo demás suma. */
    private static BigDecimal aporte(BigDecimal montoSolicitud, Boolean aumento) {
        return Boolean.TRUE.equals(aumento) ? montoSolicitud.negate() : montoSolicitud;
    }

    /** Grupo de consolidación de un movimiento físico. */
    private static class GrupoMov {
        FuentePago fuente;
        Long cajaVirtualId;
        Long cuentaBancariaId;
        Long monedaId;
        BigDecimal suma = BigDecimal.ZERO;
        Long movimientoId; // id del movimiento consolidado una vez posteado
    }

    private static String claveGrupo(LineaPago l) {
        Long ref = l.getFuente() == FuentePago.CAJA_MAYOR ? l.getCajaVirtualId() : l.getCuentaBancariaId();
        return l.getFuente() + "|" + ref + "|" + l.getMonedaId();
    }

    // ── Entradas públicas ──

    /**
     * Pago mixto de varias solicitudes, todo como un único evento consolidado. Atómico.
     *
     * <p>Es la entrada genérica (compras, gastos): rechaza obligaciones de RRHH, que tienen sus propias reglas y
     * su rol (issue #302). Los hubs de RRHH y de vales usan {@link #pagarLoteMixtoObligacionesRrhh}.</p>
     */
    @Transactional
    public Pago pagarLoteMixto(List<SolicitudConLineas> pagos, Usuario usuario) {
        return pagarLoteMixto(pagos, usuario, null);
    }

    /**
     * Idem, con clave de idempotencia (issue #376): un pago <b>parcial</b> repetido pasa todas las guardas
     * del motor y volvia a mover la caja o el banco y a emitir cheques nuevos. Con la clave, el pedido
     * repetido devuelve el evento que creo el original. Clave nula = cliente viejo, sin cambios.
     */
    @Transactional
    public Pago pagarLoteMixto(List<SolicitudConLineas> pagos, Usuario usuario, String claveIdempotencia) {
        exigirPagoPermitidoEnModoAcotado(pagos);
        return idempotenciaService.ejecutar(claveIdempotencia, OPERACION_PAGAR_MIXTO, huellaDe(pagos), usuario,
                () -> {
                    exigirSinObligacionesRrhh(pagos == null ? null
                            : pagos.stream().map(SolicitudConLineas::getSolicitudId).collect(Collectors.toList()));
                    return procesarEvento(pagos, usuario);
                },
                Pago::getId,
                this::pagoYaRegistrado);
    }

    // ─────────────── Rol acotado (TESORERIA CAJA) ───────────────

    private static final List<SolicitudPagoEstado> PAGABLES =
            List.of(SolicitudPagoEstado.SOLICITADO, SolicitudPagoEstado.PARCIAL);

    /**
     * Lo que el rol acotado puede pagar: los gastos que cargó él mismo y las solicitudes de compra o de
     * gasto que tesorería asignó a una caja que él puede mover. Es la misma regla para listar, pagar, anular
     * y ver el detalle, para que lo que no aparece en su lista tampoco se alcance por id.
     */
    public boolean pagableEnModoAcotado(SolicitudPago sp) {
        Usuario actual = seguridad.currentUsuario();
        if (sp == null || actual == null) return false;
        com.franco.dev.domain.operaciones.enums.TipoSolicitudPago tipo = sp.getTipo();
        if (tipo == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH) return false;
        boolean gastoPropio = tipo == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO
                && sp.getUsuario() != null && actual.getId().equals(sp.getUsuario().getId());
        if (gastoPropio) return true;
        return sp.getCajaVirtualAsignadaId() != null && seguridad.puedeEscribirCaja(sp.getCajaVirtualAsignadaId());
    }

    /**
     * Tesorería cancela un gasto que ya no corresponde (#599): solicitud GASTO sin pagos, con motivo.
     * Toma el mismo lock que el pago, así cancelar y pagar a la vez no pueden pasar los dos. Las reglas de
     * estado y motivo viven en {@link SolicitudPagoService#cancelarGasto}; lanzan IllegalState/IllegalArgument.
     */
    @Transactional
    public SolicitudPago cancelarGasto(Long solicitudId, String motivo, Usuario usuario) {
        SolicitudPago sp = solicitudPagoService.getRepository().lockById(solicitudId)
                .orElseThrow(() -> new IllegalArgumentException("Solicitud de pago no encontrada: " + solicitudId));
        if (sp.getCajaVirtualAsignadaId() != null) seguridad.requireEscrituraCaja(sp.getCajaVirtualAsignadaId());
        // El tipo antes que los pagos: de una compra no se dice «el gasto tiene un pago sin anular».
        if (sp.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO) {
            throw new IllegalStateException("La solicitud " + sp.getNumeroSolicitud()
                    + " no es un gasto: se cancela desde su propio módulo.");
        }
        // montoPagado puede quedar desfasado de los detalles (datos arreglados a mano): con un detalle vivo,
        // anular ese pago después reabriría la solicitud cancelada.
        boolean detalleVivo = detalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(solicitudId).stream()
                .anyMatch(d -> !Boolean.TRUE.equals(d.getAnulado()));
        if (detalleVivo) {
            throw new IllegalStateException("El gasto " + sp.getNumeroSolicitud() + " tiene un pago sin anular."
                    + " Primero hay que anular el pago desde la caja mayor y después cancelarlo.");
        }
        String texto = solicitudPagoService.cancelarGasto(sp, motivo, usuario);
        // Defensa: sin pagos, el gasto espejo (si existe) ya quedó cancelado al anular el pago.
        gastoTesoreriaService.sincronizarDesdeSolicitudPago(sp);
        preGastoService.cancelarDesdeSolicitudPago(sp, texto, usuario);
        return sp;
    }

    /**
     * Asigna una solicitud pagable a una caja para que la pague su operador; {@code cajaVirtualId} nulo
     * quita la asignación. No mueve plata ni cambia el estado: solo decide quién la ve para pagar.
     */
    @Transactional
    public SolicitudPago asignarACaja(Long solicitudId, Long cajaVirtualId) {
        // Con lock, el mismo que toma el pago: asignar mientras otro la está pagando no puede pisar su save.
        SolicitudPago sp = solicitudPagoService.getRepository().lockById(solicitudId)
                .orElseThrow(() -> new GraphQLException("Solicitud de pago no encontrada: " + solicitudId));
        try {
            SolicitudPagoService.exigirNoConvenio(sp);
        } catch (IllegalStateException ex) {
            throw new GraphQLException(ex.getMessage());
        }
        if (sp.getTipo() == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH) {
            throw new GraphQLException("Una obligación de RRHH no se asigna a una caja: la paga tesorería.");
        }
        if (!PAGABLES.contains(sp.getEstado())) {
            throw new GraphQLException("Solo se asigna una solicitud lista para pagar; la #" + solicitudId
                    + " está " + sp.getEstado() + ".");
        }
        if (cajaVirtualId != null) {
            com.franco.dev.domain.financiero.CajaVirtual caja = cajaVirtualRepository.findById(cajaVirtualId)
                    .orElseThrow(() -> new GraphQLException("Caja no encontrada: " + cajaVirtualId));
            if (!Boolean.TRUE.equals(caja.getActivo())) {
                throw new GraphQLException("La caja " + caja.getNombre() + " está inactiva.");
            }
        }
        sp.setCajaVirtualAsignadaId(cajaVirtualId);
        return solicitudPagoService.save(sp);
    }

    /**
     * El rol acotado paga solo en efectivo, desde una caja que puede mover, y solo lo que le corresponde.
     * Se recorre todo el pedido antes de procesar la primera línea: un pago rechazado no deja nada asentado.
     */
    private void exigirPagoPermitidoEnModoAcotado(List<SolicitudConLineas> pagos) {
        if (pagos == null || !seguridad.pagaAcotado()) return;
        for (SolicitudConLineas p : pagos) {
            SolicitudPago sp = p.getSolicitudId() != null
                    ? solicitudPagoService.findById(p.getSolicitudId()).orElse(null) : null;
            if (!pagableEnModoAcotado(sp)) {
                throw new GraphQLException("No autorizado: la solicitud #" + p.getSolicitudId()
                        + " no está entre las que podés pagar con tu rol.");
            }
            if (p.getLineas() == null) continue;
            for (LineaPago l : p.getLineas()) {
                // Tampoco la línea de ajuste: salda deuda sin mover efectivo, y el motor no acota cuánto.
                if (l.getFuente() != FuentePago.CAJA_MAYOR) {
                    throw new GraphQLException("No autorizado: con tu rol solo podés pagar en efectivo desde tu caja.");
                }
                seguridad.requireEscrituraCaja(l.getCajaVirtualId());
                // En la moneda de la deuda y por lo que sale de la caja: sin cotización no hay cómo saldar
                // más deuda que el efectivo entregado.
                Long monedaDeuda = sp.getMoneda() != null ? sp.getMoneda().getId() : null;
                boolean otraMoneda = l.getMonedaId() != null && !l.getMonedaId().equals(monedaDeuda);
                boolean otroMonto = l.getMonto() == null || (l.getMontoSolicitud() != null
                        && l.getMontoSolicitud().subtract(l.getMonto()).abs().compareTo(TOLERANCIA) > 0);
                if (otraMoneda || otroMonto) {
                    throw new GraphQLException("No autorizado: con tu rol se paga en la moneda de la solicitud"
                            + " y por el monto que sale de la caja.");
                }
                // Lo asignado a una caja se paga desde esa caja, no desde otra que también pueda mover.
                if (sp.getCajaVirtualAsignadaId() != null
                        && !sp.getCajaVirtualAsignadaId().equals(l.getCajaVirtualId())) {
                    throw new GraphQLException("No autorizado: la solicitud #" + sp.getId()
                            + " se paga desde la caja a la que fue asignada.");
                }
            }
        }
    }

    /** Idem para anular: un pago propio, sin patas de banco ni de cheque, hecho desde cajas que puede mover. */
    private void exigirAnulacionPermitidaEnModoAcotado(List<PagoSolicitudDetalle> detalles) {
        if (!seguridad.pagaAcotado()) return;
        for (PagoSolicitudDetalle d : detalles) {
            if (d.getChequeId() != null || d.getMovimientoBancarioId() != null || d.getCuentaBancariaId() != null) {
                throw new GraphQLException("No autorizado: este pago tiene una parte por banco o cheque."
                        + " Lo anula tesorería.");
            }
            if (d.getCajaVirtualId() != null) seguridad.requireEscrituraCaja(d.getCajaVirtualId());
            if (!pagableEnModoAcotado(solicitudPagoService.findById(d.getSolicitudPagoId()).orElse(null))) {
                throw new GraphQLException("No autorizado: este pago incluye documentos que no podés pagar con tu rol.");
            }
        }
    }

    /**
     * El evento que creo el pedido original. Si despues se anulo no se devuelve como exito — el cliente lo
     * mostraria como un pago registrado — ni se vuelve a ejecutar: se rechaza diciendo que paso.
     */
    private Pago pagoYaRegistrado(Long pagoId) {
        Pago pago = pagoService.getRepository().findById(pagoId).orElse(null);
        if (pago != null && pago.getEstado() == PagoEstado.CANCELADO) {
            throw new GraphQLException("El pago #" + pagoId + " de este pedido ya se registró y después fue anulado."
                    + " Si corresponde pagarlo de nuevo, arme un pago nuevo.");
        }
        return pago;
    }

    /**
     * Huella del pedido: lo que define que se paga y con que. Sin {@code fechaEmision}, que el cliente
     * arma con la hora del momento de confirmar, y con {@code fechaPago} solo por su dia.
     */
    static String huellaDe(List<SolicitudConLineas> pagos) {
        HuellaPedido h = new HuellaPedido();
        if (pagos == null) return h.calcular();
        // chequeRef solo agrupa las partes de un mismo cheque: su valor sale de un contador del cliente que
        // sigue avanzando si el pago se rearma. Cuenta el agrupamiento, no el numero.
        Map<Long, Long> ordenDeCheque = new HashMap<>();
        long sinRef = 0;
        for (SolicitudConLineas p : pagos) {
            h.texto("S").id(p.getSolicitudId());
            if (p.getLineas() == null) continue;
            for (LineaPago l : p.getLineas()) {
                Long grupoCheque = null;
                if (l.getFuente() == FuentePago.CHEQUE) {
                    // Sin chequeRef cada linea es un cheque aparte, igual que en el motor.
                    grupoCheque = l.getChequeRef() != null
                            ? ordenDeCheque.computeIfAbsent(l.getChequeRef(), k -> (long) ordenDeCheque.size())
                            : Long.valueOf(--sinRef);
                }
                h.texto("L").texto(l.getFuente() != null ? l.getFuente().name() : null)
                        .id(l.getCajaVirtualId()).id(l.getCuentaBancariaId()).id(l.getMonedaId())
                        .numero(l.getMonto()).numero(l.getCotizacion()).numero(l.getMontoSolicitud())
                        .bandera(l.getDescuento()).bandera(l.getAumento())
                        .id(grupoCheque).id(l.getChequeraId()).bandera(l.getDiferido())
                        .dia(l.getFechaPago()).texto(l.getBeneficiario())
                        // Nulo = nominal, igual que al emitir el cheque.
                        .bandera(l.getNominal() == null || l.getNominal());
            }
        }
        return h.calcular();
    }

    /**
     * Pago de obligaciones de RRHH (liquidación, finiquito, aguinaldo, vale) con el mismo motor.
     *
     * <p><b>Solo para {@code PagoRrhhTesoreriaService} y {@code ValeTesoreriaService}</b>, que ya exigieron su rol
     * de RRHH y validaron el documento (pago entero, cuotas vigentes, obligación alineada). No lo llames desde un
     * resolver genérico: para eso está {@link #pagarLoteMixto}.</p>
     */
    @Transactional
    public Pago pagarLoteMixtoObligacionesRrhh(List<SolicitudConLineas> pagos, Usuario usuario) {
        return procesarEvento(pagos, usuario);
    }

    /** Pago de una sola solicitud (un evento con una nota). Rechaza obligaciones de RRHH (issue #302). */
    @Transactional
    public SolicitudPago pagar(Long solicitudId, List<LineaPago> lineas, Usuario usuario) {
        exigirSinObligacionesRrhh(java.util.Collections.singletonList(solicitudId));
        SolicitudConLineas s = new SolicitudConLineas();
        s.setSolicitudId(solicitudId);
        s.setLineas(lineas);
        procesarEvento(List.of(s), usuario);
        return solicitudPagoService.getRepository().findById(solicitudId).orElse(null);
    }

    /** Pago de varias solicitudes desde la caja mayor (efectivo), como un único evento consolidado. */
    @Transactional
    public Pago pagarLoteCajaMayor(Long cajaVirtualId, List<PagoLote> pagos, Usuario usuario) {
        if (cajaVirtualId == null) throw new GraphQLException("Caja mayor requerida");
        if (pagos == null || pagos.isEmpty()) throw new GraphQLException("Seleccione al menos una solicitud a pagar");
        exigirSinObligacionesRrhh(pagos.stream().map(PagoLote::getSolicitudId).collect(Collectors.toList()));
        List<SolicitudConLineas> ls = new ArrayList<>();
        for (PagoLote p : pagos) {
            if (p.getMonto() == null || p.getMonto().signum() <= 0) throw new GraphQLException("Monto a pagar inválido");
            LineaPago l = new LineaPago();
            l.setFuente(FuentePago.CAJA_MAYOR);
            l.setCajaVirtualId(cajaVirtualId);
            l.setMonedaId(p.getMonedaId());
            l.setMonto(p.getMonto());
            l.setMontoSolicitud(p.getMonto());
            SolicitudConLineas s = new SolicitudConLineas();
            s.setSolicitudId(p.getSolicitudId());
            s.setLineas(List.of(l));
            ls.add(s);
        }
        return procesarEvento(ls, usuario);
    }

    /**
     * Rechaza el pago genérico de obligaciones de RRHH (issue #302): por acá no corren las reglas de RRHH (pago
     * entero, cuotas vigentes, obligación alineada) ni se exige su rol. El mensaje no lleva montos ni datos del
     * funcionario. Los ids que no existen se dejan pasar: {@code procesarEvento} ya da su error.
     */
    private void exigirSinObligacionesRrhh(java.util.Collection<Long> solicitudIds) {
        if (solicitudIds == null) return;
        for (Long id : solicitudIds) {
            if (id == null) continue;
            // Proyeccion del tipo, no findById: la entidad no debe entrar al contexto antes del lockById del motor.
            if (solicitudPagoService.getRepository().findTipoById(id).orElse(null)
                    == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH) {
                throw new GraphQLException("La solicitud #" + id + " es una obligación de pago de RRHH: se paga desde"
                        + " su modo (vale, liquidación, finiquito o aguinaldo) en el diálogo de pagos.");
            }
        }
    }

    /** Solicitudes de pago de COMPRA pagables (SOLICITADO o PARCIAL) para el diálogo de compras.
     *  PENDIENTE es borrador y NO es pagable. Excluye GASTO y RRHH (cada uno tiene su modo, y RRHH sus reglas y su
     *  rol: issue #302). Filtra por proveedor si se indica. */
    public List<SolicitudPago> listarPendientes(Long proveedorId) {
        List<SolicitudPago> list;
        if (seguridad.esSoloCaja()) {
            // El rol acotado solo ve las compras asignadas a una caja que puede mover, filtradas en la consulta.
            List<Long> cajas = seguridad.cajasEscribiblesIds();
            if (cajas.isEmpty()) return java.util.Collections.emptyList();
            list = solicitudPagoService.getRepository().findAsignadasACajas(PAGABLES, cajas, true);
        } else {
            list = solicitudPagoService.getRepository()
                    .findByEstadoIn(List.of(SolicitudPagoEstado.SOLICITADO, SolicitudPagoEstado.PARCIAL))
                    .stream()
                    // Las deudas de la red de convenios (PRESTAMO, CONVENIO) se pagan desde la red (#746), no acá.
                    .filter(s -> s.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO
                            && s.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH
                            && s.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.PRESTAMO
                            && s.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.CONVENIO)
                    .collect(Collectors.toList());
        }
        if (proveedorId != null) {
            list = list.stream()
                    .filter(s -> s.getProveedor() != null && proveedorId.equals(s.getProveedor().getId()))
                    .collect(Collectors.toList());
        }
        return list;
    }

    /** Solicitudes de pago de GASTO pagables (SOLICITADO o PARCIAL) para el diálogo de gastos. */
    public List<SolicitudPago> listarGastosPendientes() {
        if (seguridad.esSoloCaja()) {
            // El rol acotado paga los gastos que cargó él: filtrado en la consulta, no en memoria.
            Usuario actual = seguridad.currentUsuario();
            if (actual == null) return java.util.Collections.emptyList();
            LinkedHashMap<Long, SolicitudPago> porId = new LinkedHashMap<>();
            for (SolicitudPago s : solicitudPagoService.getRepository().findByEstadoInAndTipoAndUsuario_Id(
                    PAGABLES, com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO, actual.getId())) {
                porId.put(s.getId(), s);
            }
            // Más los gastos que tesorería asignó a una de sus cajas.
            List<Long> cajas = seguridad.cajasEscribiblesIds();
            if (!cajas.isEmpty()) {
                for (SolicitudPago s : solicitudPagoService.getRepository().findAsignadasACajas(PAGABLES, cajas, false)) {
                    porId.putIfAbsent(s.getId(), s);
                }
            }
            return new ArrayList<>(porId.values());
        }
        return solicitudPagoService.getRepository()
                .findByEstadoIn(List.of(SolicitudPagoEstado.SOLICITADO, SolicitudPagoEstado.PARCIAL))
                .stream()
                .filter(s -> s.getTipo() == com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO)
                .collect(Collectors.toList());
    }

    // ── Núcleo: procesar un evento de pago consolidado ──

    private Pago procesarEvento(List<SolicitudConLineas> pagos, Usuario usuario) {
        return procesarEvento(pagos, usuario, false);
    }

    /**
     * Pago de una deuda con otra empresa de la red de convenios (#746 F2b). Es la única entrada que pasa el bloqueo
     * {@link SolicitudPagoService#exigirNoConvenio}: la llama solo el módulo de convenios, en la misma transacción en
     * la que registra el movimiento y encola el aviso a la otra empresa. Solo acepta solicitudes PRESTAMO o CONVENIO.
     */
    @Transactional
    public Pago pagarDeudaConvenio(Long solicitudId, List<LineaPago> lineas, Usuario usuario) {
        com.franco.dev.domain.operaciones.enums.TipoSolicitudPago tipo = solicitudPagoService.getRepository()
                .findTipoById(solicitudId).orElse(null);
        if (tipo != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.PRESTAMO
                && tipo != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.CONVENIO) {
            throw new GraphQLException("La solicitud #" + solicitudId + " no es una deuda de la red de convenios");
        }
        SolicitudConLineas s = new SolicitudConLineas();
        s.setSolicitudId(solicitudId);
        s.setLineas(lineas);
        return procesarEvento(List.of(s), usuario, true);
    }

    private Pago procesarEvento(List<SolicitudConLineas> pagos, Usuario usuario, boolean desdeConvenio) {
        if (pagos == null || pagos.isEmpty()) throw new GraphQLException("Seleccione al menos una solicitud a pagar");

        // 1) Lock + validación + tope por solicitud (serializa pagos parciales concurrentes).
        LinkedHashMap<Long, SolicitudPago> spById = new LinkedHashMap<>();
        Map<Long, BigDecimal> aplicadoById = new HashMap<>();
        Proveedor proveedor = null;
        for (SolicitudConLineas p : pagos) {
            SolicitudPago sp = solicitudPagoService.getRepository().lockById(p.getSolicitudId()).orElse(null);
            if (sp == null) throw new GraphQLException("Solicitud de pago no encontrada: " + p.getSolicitudId());
            if (!desdeConvenio) {
                try {
                    SolicitudPagoService.exigirNoConvenio(sp);
                } catch (IllegalStateException ex) {
                    throw new GraphQLException(ex.getMessage());
                }
            }
            if (sp.getEstado() == SolicitudPagoEstado.CONCLUIDO || sp.getEstado() == SolicitudPagoEstado.CANCELADO) {
                throw new GraphQLException("La solicitud #" + sp.getId() + " ya está " + sp.getEstado());
            }
            if (spById.containsKey(sp.getId())) throw new GraphQLException("La solicitud #" + sp.getId() + " está repetida en el pago");
            if (proveedor != null && sp.getProveedor() != null && proveedor.getId() != null
                    && !proveedor.getId().equals(sp.getProveedor().getId())) {
                throw new GraphQLException("Todas las notas del pago deben ser del mismo proveedor");
            }
            if (p.getLineas() == null || p.getLineas().isEmpty()) throw new GraphQLException("Debe indicar al menos una línea de pago");

            BigDecimal total = (sp.getMontoTotal() != null ? sp.getMontoTotal() : BigDecimal.ZERO);
            BigDecimal pagado = sp.getMontoPagado() != null ? sp.getMontoPagado() : BigDecimal.ZERO;
            BigDecimal restante = total.subtract(pagado);
            BigDecimal aplicado = BigDecimal.ZERO;
            for (LineaPago l : p.getLineas()) {
                BigDecimal montoSol = l.getMontoSolicitud() != null ? l.getMontoSolicitud() : l.getMonto();
                if (montoSol == null || montoSol.signum() <= 0) throw new GraphQLException("Monto de línea inválido");
                // El monto aplicado a la deuda debe corresponder al físico movido: montoSolicitud ≈ monto × cotización.
                if (l.getFuente() != FuentePago.AJUSTE) {
                    BigDecimal cotiz = l.getCotizacion() != null ? l.getCotizacion() : BigDecimal.ONE;
                    BigDecimal monto = l.getMonto() != null ? l.getMonto() : BigDecimal.ZERO;
                    BigDecimal esperado = monto.multiply(cotiz);
                    BigDecimal permitido = cotiz.abs().max(BigDecimal.ONE); // ~1 unidad de la línea, por redondeo cross-rate
                    if (montoSol.subtract(esperado).abs().compareTo(permitido) > 0) {
                        throw new GraphQLException("Línea de pago inconsistente: el monto aplicado no corresponde al monto × cotización");
                    }
                }
                aplicado = aplicado.add(aporte(montoSol, l.getAumento()));
            }
            if (aplicado.subtract(restante).compareTo(TOLERANCIA) > 0) {
                throw new GraphQLException("El pago excede el saldo de la solicitud #" + sp.getId() + " (" + restante + ")");
            }
            spById.put(sp.getId(), sp);
            aplicadoById.put(sp.getId(), aplicado);
            if (proveedor == null && sp.getProveedor() != null) proveedor = sp.getProveedor();
        }

        // 2) Cabecera del evento de pago.
        Pago pago = new Pago();
        pago.setUsuario(usuario);
        pago.setCreadoEn(LocalDateTime.now());
        pago.setEstado(PagoEstado.CONCLUIDO);
        pago.setProgramado(false);
        pago = pagoService.save(pago);

        // 3) Consolidar líneas físicas por (fuente, caja/cuenta, moneda) y postear un movimiento por grupo.
        boolean tieneProveedor = proveedor != null && proveedor.getPersona() != null && proveedor.getPersona().getNombre() != null;
        String provNombre = tieneProveedor ? proveedor.getPersona().getNombre() : "proveedor";
        List<SolicitudPago> sols = new ArrayList<>(spById.values());
        ConceptoEvento concepto = clasificar(sols);
        String etiquetaPago = etiquetaDe(concepto, sols, tieneProveedor, provNombre);
        OrigenMovimientoTipo origenPago = origenDe(concepto);
        com.franco.dev.domain.personas.Funcionario responsablePago = responsableComun(sols);
        LinkedHashMap<String, GrupoMov> grupos = new LinkedHashMap<>();
        for (SolicitudConLineas p : pagos) {
            for (LineaPago l : p.getLineas()) {
                // AJUSTE no mueve efectivo; CHEQUE emite 1 cheque por línea (no se consolida).
                if (l.getFuente() == FuentePago.AJUSTE || l.getFuente() == FuentePago.CHEQUE) continue;
                GrupoMov g = grupos.computeIfAbsent(claveGrupo(l), k -> {
                    GrupoMov ng = new GrupoMov();
                    ng.fuente = l.getFuente();
                    ng.cajaVirtualId = l.getCajaVirtualId();
                    ng.cuentaBancariaId = l.getCuentaBancariaId();
                    ng.monedaId = l.getMonedaId();
                    return ng;
                });
                g.suma = g.suma.add(l.getMonto() != null ? l.getMonto() : BigDecimal.ZERO);
            }
        }
        // Orden canónico de lock: primero las cajas (por id), después las cuentas bancarias (por
        // id). Hasta acá los grupos se posteaban en el orden en que el cliente mandó las líneas,
        // así que dos pagos simultáneos sobre la misma caja y la misma cuenta podían tomarlas en
        // sentido contrario y trabarse — los dos locks son SELECT FOR UPDATE, que espera.
        // Es el mismo orden que usa OperacionFinancieraService: el orden tiene que ser único
        // entre todos los flujos que lockean caja y banco, no dentro de cada uno.
        List<GrupoMov> gruposOrdenados = new ArrayList<>(grupos.values());
        gruposOrdenados.sort((x, y) -> {
            int tipoX = x.fuente == FuentePago.CAJA_MAYOR ? 0 : 1;
            int tipoY = y.fuente == FuentePago.CAJA_MAYOR ? 0 : 1;
            if (tipoX != tipoY) return Integer.compare(tipoX, tipoY);
            Long idX = tipoX == 0 ? x.cajaVirtualId : x.cuentaBancariaId;
            Long idY = tipoY == 0 ? y.cajaVirtualId : y.cuentaBancariaId;
            return Long.compare(idX != null ? idX : 0L, idY != null ? idY : 0L);
        });
        for (GrupoMov g : gruposOrdenados) {
            if (g.suma.signum() <= 0) throw new GraphQLException("Monto de línea inválido");
            if (g.fuente == FuentePago.CAJA_MAYOR) {
                Moneda moneda = g.monedaId != null ? monedaRepository.findById(g.monedaId).orElse(null) : null;
                CajaVirtual caja = cajaVirtualRepository.findById(g.cajaVirtualId)
                        .orElseThrow(() -> new GraphQLException("Caja mayor no encontrada"));
                MovimientoCajaVirtual m = new MovimientoCajaVirtual();
                m.setCajaVirtual(caja);
                m.setTipoMovimiento(CajaVirtualTipoMovimiento.PAGO_PROVEEDOR);
                m.setCantidad(g.suma.doubleValue());
                m.setMoneda(moneda);
                m.setUsuario(usuario);
                m.setResponsable(responsablePago);
                m.setDescripcion(etiquetaPago);
                m.setReferenciaId(pago.getId());
                m.setOrigenTipo(origenPago);
                m.setOrigenId(pago.getId());
                g.movimientoId = tesoreriaService.registrar(m).getId();
            } else if (g.fuente == FuentePago.CUENTA_BANCARIA) {
                MovimientoBancario mb = bancoLedgerService.registrar(g.cuentaBancariaId, MovimientoBancarioTipo.SALIDA_MANUAL,
                        g.suma, etiquetaPago, origenPago.name(), pago.getId(), usuario);
                g.movimientoId = mb != null ? mb.getId() : null;
            } else {
                throw new GraphQLException("Fuente de pago no soportada para movimiento consolidado");
            }
        }

        // 3b) Emitir cheques: 1 cheque por chequeRef (total = Σ de sus partes), aunque el FIFO lo reparta entre notas.
        java.util.IdentityHashMap<LineaPago, Long> refDeLinea = new java.util.IdentityHashMap<>();
        Map<Long, BigDecimal> sumaChequeRef = new LinkedHashMap<>();
        Map<Long, LineaPago> primeraLineaCheque = new LinkedHashMap<>();
        long synthRef = -1;
        for (SolicitudConLineas p : pagos) {
            for (LineaPago l : p.getLineas()) {
                if (l.getFuente() != FuentePago.CHEQUE) continue;
                Long ref = l.getChequeRef() != null ? l.getChequeRef() : synthRef--;
                refDeLinea.put(l, ref);
                sumaChequeRef.merge(ref, l.getMonto() != null ? l.getMonto() : BigDecimal.ZERO, BigDecimal::add);
                primeraLineaCheque.putIfAbsent(ref, l);
            }
        }
        Map<Long, Cheque> chequePorRef = new LinkedHashMap<>();
        for (Map.Entry<Long, LineaPago> e : primeraLineaCheque.entrySet()) {
            chequePorRef.put(e.getKey(), emitirCheque(e.getValue(), sumaChequeRef.get(e.getKey()), provNombre, etiquetaPago, usuario,
                    proveedor));
        }

        // 4) Detalles (uno por línea) apuntando al movimiento consolidado + evento, y saldar cada solicitud.
        for (SolicitudConLineas p : pagos) {
            SolicitudPago sp = spById.get(p.getSolicitudId());
            for (LineaPago l : p.getLineas()) {
                PagoSolicitudDetalle det = new PagoSolicitudDetalle();
                det.setSolicitudPagoId(sp.getId());
                det.setPagoId(pago.getId());
                det.setFuente(l.getFuente());
                det.setCajaVirtualId(l.getCajaVirtualId());
                det.setCuentaBancariaId(l.getCuentaBancariaId());
                det.setMonedaId(l.getMonedaId());
                det.setCotizacion(l.getCotizacion());
                det.setMontoSolicitud(l.getMontoSolicitud());
                det.setUsuario(usuario);
                det.setAnulado(false);
                det.setDescuento(Boolean.TRUE.equals(l.getDescuento()));
                det.setAumento(Boolean.TRUE.equals(l.getAumento()));

                if (l.getFuente() == FuentePago.AJUSTE) {
                    det.setMonto(l.getMonto() != null ? l.getMonto() : BigDecimal.ZERO);
                } else if (l.getFuente() == FuentePago.CHEQUE) {
                    det.setMonto(l.getMonto());
                    if (det.getMontoSolicitud() == null) det.setMontoSolicitud(l.getMonto());
                    Cheque cheque = chequePorRef.get(refDeLinea.get(l));
                    if (cheque != null) {
                        det.setChequeId(cheque.getId());
                        det.setMovimientoBancarioId(cheque.getMovimientoBancarioId()); // no null solo si contado
                    }
                } else {
                    det.setMonto(l.getMonto());
                    if (det.getMontoSolicitud() == null) det.setMontoSolicitud(l.getMonto());
                    GrupoMov g = grupos.get(claveGrupo(l));
                    if (l.getFuente() == FuentePago.CAJA_MAYOR) det.setMovimientoCajaVirtualId(g.movimientoId);
                    else det.setMovimientoBancarioId(g.movimientoId);
                }
                detalleRepository.save(det);
            }

            BigDecimal total = (sp.getMontoTotal() != null ? sp.getMontoTotal() : BigDecimal.ZERO);
            BigDecimal pagado = sp.getMontoPagado() != null ? sp.getMontoPagado() : BigDecimal.ZERO;
            BigDecimal nuevoPagado = pagado.add(aplicadoById.get(sp.getId()));
            sp.setMontoPagado(nuevoPagado);
            sp.setPago(pago);
            boolean concluido = nuevoPagado.subtract(total).abs().compareTo(TOLERANCIA) <= 0
                    || nuevoPagado.compareTo(total) >= 0;
            if (concluido && desdeConvenio) {
                // Una deuda de la red no tiene notas de recepción, y actualizarEstado la rechaza (exigirNoConvenio).
                sp.setEstado(SolicitudPagoEstado.CONCLUIDO);
                solicitudPagoService.save(sp);
            } else if (concluido) {
                // Persistir monto/pago y delegar la transición a CONCLUIDO en el servicio, que
                // además marca las notas de recepción como pagadas (marcarNotasComoPagadas).
                // La rama PARCIAL NO pasa por actualizarEstado: PARCIAL→PARCIAL no es transición válida.
                solicitudPagoService.save(sp);
                solicitudPagoService.actualizarEstado(sp.getId(), SolicitudPagoEstado.CONCLUIDO);
            } else {
                sp.setEstado(SolicitudPagoEstado.PARCIAL);
                solicitudPagoService.save(sp);
            }
            // Si el gasto vino de un PreGasto (workflow de aprobación), sincronizar su estado.
            preGastoService.sincronizarDesdeSolicitudPago(sp);
            // Un gasto pagado desde la caja mayor se materializa en financiero.gasto (sucursal 0),
            // que es lo que leen el gráfico por categoría y la lista de gastos.
            gastoTesoreriaService.sincronizarDesdeSolicitudPago(sp);
            // Si la obligación era de un vale de RRHH, dejarlo CONFIRMADO (es lo que mira la
            // liquidación para descontarlo del sueldo).
            valeService.sincronizarDesdeSolicitudPago(sp);
            // Idem para los demas conceptos de RRHH pagables desde el hub de la caja
            // (liquidacion mensual, finiquito, aguinaldo). Cada uno resuelve por su propio
            // solicitud_pago_id y no hace nada si la obligacion no es suya.
            liquidacionSueldoService.sincronizarDesdeSolicitudPago(sp);
            liquidacionFinalService.sincronizarDesdeSolicitudPago(sp);
            aguinaldoService.sincronizarDesdeSolicitudPago(sp);
        }

        // PagoService.save fuerza ABIERTO en el alta; marcar el evento como CONCLUIDO ya con id.
        pago.setEstado(PagoEstado.CONCLUIDO);
        return pagoService.save(pago);
    }

    /** Emite un cheque físico (total = suma de sus partes). Diferido reserva saldo; contado debita. */
    private Cheque emitirCheque(LineaPago l, BigDecimal total, String provNombre, String etiquetaPago, Usuario usuario,
                                com.franco.dev.domain.personas.Proveedor proveedor) {
        if (l.getChequeraId() == null) throw new GraphQLException("La forma de pago con cheque requiere una chequera");
        Chequera chequera = chequeraRepository.findById(l.getChequeraId())
                .orElseThrow(() -> new GraphQLException("Chequera no encontrada"));
        Cheque cheque = new Cheque();
        cheque.setChequera(chequera);
        if (l.getMonedaId() != null) cheque.setMoneda(monedaRepository.findById(l.getMonedaId()).orElse(null));
        cheque.setTotal(total != null ? total.doubleValue() : 0.0);
        cheque.setDiferido(Boolean.TRUE.equals(l.getDiferido()));
        cheque.setFechaPago(l.getFechaPago());
        cheque.setFechaEntrega(l.getFechaEmision() != null ? l.getFechaEmision() : java.time.LocalDateTime.now());
        cheque.setBeneficiario(l.getBeneficiario() != null ? l.getBeneficiario() : provNombre);
        cheque.setNominal(l.getNominal() != null ? l.getNominal() : Boolean.TRUE);
        cheque.setConcepto(etiquetaPago);
        // A quién se le pagó, para el tablero de cheques (issue #601). Null en los pagos sin proveedor (RRHH, gastos).
        cheque.setProveedor(proveedor);
        return chequeGestionService.emitir(cheque, usuario);
    }

    // ── Anulación por evento ──

    /**
     * Anula un evento de pago completo: revierte cada movimiento consolidado una sola vez,
     * marca todos sus detalles como anulados y reabre todas sus solicitudes. Atómico.
     */
    @Transactional
    public Pago anularPagoCpp(Long pagoId, String motivo, Usuario usuario) {
        return anularPagoCpp(pagoId, motivo, null, usuario);
    }

    /** {@code anulacionCheque}: motivo de la lista para todos los cheques del pago (#807); null = como antes. */
    @Transactional
    public Pago anularPagoCpp(Long pagoId, String motivo,
                              com.franco.dev.graphql.financiero.input.AnulacionChequeInput anulacionCheque, Usuario usuario) {
        return anularPago(pagoId, motivo, anulacionCheque, usuario, false);
    }

    /**
     * Anula el pago de una deuda de la red de convenios (#746 F2b). Solo la llama el módulo de convenios cuando la
     * otra empresa confirmó la anulación: por las pantallas comunes ese pago no se anula, porque la otra empresa
     * quedaría con el cobro y acá volvería la plata.
     */
    @Transactional
    public Pago anularPagoConvenio(Long pagoId, String motivo) {
        return anularPago(pagoId, motivo, null, null, true);
    }

    private Pago anularPago(Long pagoId, String motivo,
                            com.franco.dev.graphql.financiero.input.AnulacionChequeInput anulacionCheque, Usuario usuario,
                            boolean desdeConvenio) {
        ChequeGestionService.validarAnulacionCheque(anulacionCheque);
        // Con lock: el pago se puede anular desde su fila de caja y desde su fila de banco. Sin el,
        // dos anulaciones simultaneas pasan las dos el chequeo de CANCELADO y cada una postea su
        // contra-movimiento (TesoreriaService.revertir no mira si el original ya esta revertido).
        Pago pago = pagoService.getRepository().lockById(pagoId)
                .orElseThrow(() -> new GraphQLException("Pago no encontrado: " + pagoId));
        // El acceso a las cajas va antes del estado y del límite, igual que en TesoreriaService.revertir. Con todos
        // los detalles, también los anulados: los de un pago ya anulado lo están todos. Banco y cheque no tienen caja.
        List<PagoSolicitudDetalle> todos = detalleRepository.findByPagoIdOrderByCreadoEnAsc(pagoId);
        todos.stream().filter(d -> d.getMovimientoCajaVirtualId() != null).map(PagoSolicitudDetalle::getCajaVirtualId)
                .distinct().sorted(java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
                .forEach(seguridad::requireEscrituraCaja);
        // El estado se relee despues del lock: AnulacionPagoRrhhService ya cargo el pago en esta misma
        // transaccion antes de llegar aca, y en ese caso lockById devuelve la instancia vieja.
        PagoEstado estado = pagoService.getRepository().findEstadoById(pagoId).orElse(pago.getEstado());
        if (estado == PagoEstado.CANCELADO) throw new GraphQLException("El pago ya está anulado");
        // Límite de antigüedad sobre la fecha del pago, antes de tocar nada. Las reversas miden cada
        // movimiento, pero el débito de un cheque nace al cobrarlo: un pago viejo con un cheque cobrado
        // hace poco pasaba, y uno con un diferido sin cobrar no postea ninguna reversa (issue #370).
        tesoreriaService.requireDentroDelLimiteDeAnulacion(pago.getCreadoEn(), "El pago #" + pagoId);

        List<PagoSolicitudDetalle> detalles = todos
                .stream().filter(d -> !Boolean.TRUE.equals(d.getAnulado())).collect(Collectors.toList());
        if (detalles.isEmpty()) throw new GraphQLException("El pago no tiene detalles activos para anular");
        // Un gasto cancelado con un pago vivo solo sale de datos tocados a mano: anular lo reabriría en silencio (y a
        // su PreGasto). Solo gastos: hasta 2026-09 se cancelaban compras PARCIAL sin revertir, y esos pagos se siguen
        // anulando como antes. Sin lock: cancelarGasto rechaza mientras haya detalles vivos (#599). Sin cargar la
        // entidad: si quedara en el contexto, el lockById de abajo la devolvería sin refrescar (saldo viejo).
        List<String> canceladas = solicitudPagoService.getRepository().findNumerosByIdInAndTipoAndEstado(
                detalles.stream().map(PagoSolicitudDetalle::getSolicitudPagoId).collect(Collectors.toSet()),
                com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.GASTO, SolicitudPagoEstado.CANCELADO);
        if (!canceladas.isEmpty()) {
            throw new GraphQLException("El gasto " + canceladas.get(0) + " de este pago está cancelado y el pago"
                    + " sigue vigente: avisá a sistemas antes de anularlo.");
        }
        java.util.Set<Long> idsSolicitudes = detalles.stream().map(PagoSolicitudDetalle::getSolicitudPagoId)
                .collect(Collectors.toSet());
        boolean deConvenio = !solicitudPagoService.getRepository().findNumerosByIdInAndTipoIn(idsSolicitudes,
                List.of(com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.PRESTAMO,
                        com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.CONVENIO)).isEmpty();
        if (deConvenio && !desdeConvenio) {
            throw new GraphQLException("Este pago es de una deuda con otra empresa de la red de convenios: se anula"
                    + " desde la red, para que las dos empresas queden iguales.");
        }
        if (!desdeConvenio) exigirAnulacionPermitidaEnModoAcotado(detalles);
        String razon = (motivo != null && !motivo.trim().isEmpty()) ? motivo : "Anulación pago #" + pagoId;

        // Revertir cada movimiento consolidado una sola vez (varios detalles comparten el mismo movimiento).
        Set<Long> cajaRevertidas = new HashSet<>();
        Set<Long> bancoRevertidas = new HashSet<>();
        Map<Long, BigDecimal> revertidoPorSolicitud = new HashMap<>();
        for (PagoSolicitudDetalle d : detalles) {
            if (d.getChequeId() != null) {
                // Cheque: diferido libera la reserva; contado revierte su movimiento bancario (no bloquea).
                chequeGestionService.anularPorPago(d.getChequeId(), razon, anulacionCheque, usuario);
            } else if (d.getMovimientoCajaVirtualId() != null && cajaRevertidas.add(d.getMovimientoCajaVirtualId())) {
                tesoreriaService.revertir(tesoreriaService.findMovimiento(d.getMovimientoCajaVirtualId()), razon, usuario);
            } else if (d.getMovimientoBancarioId() != null && bancoRevertidas.add(d.getMovimientoBancarioId())) {
                movimientoBancarioRepository.findById(d.getMovimientoBancarioId())
                        .ifPresent(mb -> bancoLedgerService.revertir(mb, razon, usuario));
            }
            d.setAnulado(true);
            detalleRepository.save(d);
            BigDecimal montoSol = d.getMontoSolicitud() != null ? d.getMontoSolicitud() : d.getMonto();
            revertidoPorSolicitud.merge(d.getSolicitudPagoId(), aporte(montoSol, d.getAumento()), BigDecimal::add);
        }

        // Reabrir cada solicitud afectada.
        for (Map.Entry<Long, BigDecimal> e : revertidoPorSolicitud.entrySet()) {
            SolicitudPago sp = solicitudPagoService.getRepository().lockById(e.getKey()).orElse(null);
            if (sp == null) continue;
            BigDecimal nuevoPagado = (sp.getMontoPagado() != null ? sp.getMontoPagado() : BigDecimal.ZERO).subtract(e.getValue());
            if (nuevoPagado.signum() < 0) nuevoPagado = BigDecimal.ZERO;
            sp.setMontoPagado(nuevoPagado);
            // Al anular el pago vuelve a SOLICITADO (estaba validada), no a PENDIENTE (borrador).
            sp.setEstado(nuevoPagado.signum() <= 0 ? SolicitudPagoEstado.SOLICITADO : SolicitudPagoEstado.PARCIAL);
            solicitudPagoService.save(sp);
            // El pago se revierte: las notas de recepción dejan de estar pagadas
            // (inverso de marcarNotasComoPagadas, aplicado al reabrir la solicitud).
            solicitudPagoService.desmarcarNotasComoPagadas(sp.getId());
            // Si es un gasto con PreGasto, revertir su estado (PAGADO → ENVIADO_A_TESORERIA).
            preGastoService.sincronizarDesdeSolicitudPago(sp);
            // El gasto materializado queda cancelado: deja de sumar en el gráfico y en la lista.
            gastoTesoreriaService.sincronizarDesdeSolicitudPago(sp);
            // Si era el pago de un vale, vuelve a quedar pendiente de entrega (CONFIRMADO → SOLICITADO).
            valeService.sincronizarDesdeSolicitudPago(sp);
            // Idem para los demas conceptos de RRHH pagables desde el hub de la caja
            // (liquidacion mensual, finiquito, aguinaldo). Cada uno resuelve por su propio
            // solicitud_pago_id y no hace nada si la obligacion no es suya.
            liquidacionSueldoService.sincronizarDesdeSolicitudPago(sp);
            liquidacionFinalService.sincronizarDesdeSolicitudPago(sp);
            aguinaldoService.sincronizarDesdeSolicitudPago(sp);
        }

        pago.setEstado(PagoEstado.CANCELADO);
        return pagoService.save(pago);
    }
}
