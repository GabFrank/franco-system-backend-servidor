package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.domain.financiero.ChequeEdicion;
import com.franco.dev.domain.financiero.Chequera;
import com.franco.dev.domain.financiero.PagoSolicitudDetalle;
import com.franco.dev.domain.financiero.enums.ConflictoNumeroCheque;
import com.franco.dev.domain.financiero.enums.EstadoCheque;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.financiero.input.AnulacionChequeInput;
import com.franco.dev.graphql.financiero.input.EdicionChequeInput;
import com.franco.dev.repository.financiero.ChequeEdicionRepository;
import com.franco.dev.repository.financiero.ChequeRepository;
import com.franco.dev.repository.financiero.ChequeraNumeroInutilizadoRepository;
import com.franco.dev.repository.financiero.ChequeraRepository;
import com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository;
import com.franco.dev.repository.personas.ProveedorRepository;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;

/**
 * Corrige un cheque mal cargado sin anularlo (issue #786): número, monto, beneficiario, proveedor, concepto y fechas.
 * Cada dato cambiado queda en {@code cheque_edicion}.
 *
 * <ul>
 *   <li>Anulado: no se edita.</li>
 *   <li>Cobrado: ya pasó por el banco; solo número, beneficiario, proveedor y concepto.</li>
 *   <li>De un pago a proveedores: el monto y el proveedor salen del pago, no se cambian acá.</li>
 *   <li>Monto de un pendiente: lo reservado en la cuenta se ajusta por la diferencia.</li>
 *   <li>Número: dentro del rango, no inutilizado. Si lo tiene otro cheque, se rechaza salvo que se pida anularlo (o
 *       liberar su número, si ya estaba anulado) o intercambiar los números. El número que se deja queda libre y la
 *       chequera vuelve a él para la próxima emisión.</li>
 * </ul>
 *
 * <p>Locks en el orden del módulo: chequera → cheque → cuenta.</p>
 */
@Service
@AllArgsConstructor
public class ChequeEdicionService {

    private final ChequeRepository chequeRepository;
    private final ChequeraRepository chequeraRepository;
    private final ChequeraNumeroInutilizadoRepository inutilizadoRepository;
    private final PagoSolicitudDetalleRepository pagoDetalleRepository;
    private final ChequeEdicionRepository edicionRepository;
    private final ProveedorRepository proveedorRepository;
    private final ChequeGestionService gestion;
    private final ChequeService chequeService;
    private final ChequeraService chequeraService;
    private final BancoLedgerService bancoLedgerService;
    private final EntityManager entityManager;

    private static final DateTimeFormatter DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /**
     * El cheque que ya tiene {@code numero} en la chequera de {@code chequeId}, para avisar antes de guardar; null si el
     * número está libre o es el suyo. Rechaza el número fuera del rango o inutilizado, con el mismo mensaje que al
     * guardar.
     */
    @Transactional(readOnly = true)
    public Cheque chequeEnNumero(Long chequeId, Long numero) {
        Cheque c = chequeRepository.findById(chequeId).orElseThrow(() -> new GraphQLException("Cheque no encontrado: " + chequeId));
        if (numero == null) return null;
        Chequera chequera = c.getChequera();
        exigirNumeroUsable(chequera, numero);
        Cheque otro = gestion.ocupante(chequera.getId(), numero);
        return otro != null && !otro.getId().equals(c.getId()) ? otro : null;
    }

    @Transactional(readOnly = true)
    public List<ChequeEdicion> historial(Long chequeId) {
        return edicionRepository.findByChequeIdOrderByIdDesc(chequeId);
    }

    @Transactional
    public Cheque editar(EdicionChequeInput in, Usuario usuario) {
        if (in == null || in.getChequeId() == null) throw new GraphQLException("Indicá el cheque a editar.");
        Long chequeId = in.getChequeId();
        Cheque previo = chequeRepository.findById(chequeId)
                .orElseThrow(() -> new GraphQLException("Cheque no encontrado: " + chequeId));
        Long numeroPedido = entero(in.getNumero());
        boolean cambiaNumero = numeroPedido != null
                && (previo.getNumero() == null || previo.getNumero().longValue() != numeroPedido);
        // La chequera antes que el cheque, como la emisión y la inutilización.
        Chequera chequera = null;
        if (cambiaNumero) {
            if (previo.getChequera() == null) throw new GraphQLException("El cheque no tiene chequera.");
            chequera = chequeraRepository.lockById(previo.getChequera().getId())
                    .orElseThrow(() -> new GraphQLException("Chequera no encontrada"));
            entityManager.refresh(chequera);
        }
        Cheque c = chequeRepository.lockById(chequeId).orElseThrow(() -> new GraphQLException("Cheque no encontrado: " + chequeId));
        entityManager.refresh(c);

        if (c.getEstado() == EstadoCheque.ANULADO) throw new GraphQLException("Un cheque anulado no se edita.");
        boolean cobrado = c.getEstado() == EstadoCheque.COBRADO;
        Optional<PagoSolicitudDetalle> pago = pagoDetalleRepository.findFirstByChequeIdOrderByIdAsc(chequeId)
                .filter(d -> !Boolean.TRUE.equals(d.getAnulado()));
        List<ChequeEdicion> cambios = new ArrayList<>();

        editarMonto(c, in.getTotal(), cobrado, pago, cambios, usuario);
        editarFechas(c, in, cobrado, cambios, usuario);
        editarBeneficiario(c, in.getBeneficiario(), cambios, usuario);
        editarProveedor(c, in, pago, cambios, usuario);
        editarConcepto(c, in.getConcepto(), cambios, usuario);

        boolean numeroCambiado = false;
        if (cambiaNumero) {
            numeroCambiado = editarNumero(c, chequera, numeroPedido, in, cambios, usuario);
        }
        if (cambios.isEmpty()) throw new GraphQLException("No hay cambios para guardar.");

        Cheque guardado = chequeService.save(c);
        edicionRepository.saveAll(cambios);
        if (numeroCambiado) entityManager.flush();
        return guardado;
    }

    // ── Campos ──

    private void editarMonto(Cheque c, Double total, boolean cobrado, Optional<PagoSolicitudDetalle> pago,
                             List<ChequeEdicion> cambios, Usuario usuario) {
        if (total == null || iguales(total, c.getTotal())) return;
        if (cobrado) throw new GraphQLException("El monto de un cheque cobrado no se cambia: ya se debitó de la cuenta.");
        if (pago.isPresent()) {
            throw new GraphQLException("Este cheque es del pago #" + pago.get().getPagoId()
                    + ": el monto se corrige desde el pago, no desde el cheque.");
        }
        Cheque prueba = new Cheque();
        prueba.setTotal(total);
        ChequeGestionService.validarTotal(prueba);
        Double anterior = c.getTotal();
        if (ChequeGestionService.reserva(c) && c.getCuentaBancaria() != null) {
            BigDecimal delta = BigDecimal.valueOf(total).subtract(BigDecimal.valueOf(anterior != null ? anterior : 0.0));
            bancoLedgerService.ajustarReservado(c.getCuentaBancaria().getId(), delta);
        }
        c.setTotal(total);
        cambios.add(cambio(c, ChequeEdicion.MONTO, monto(anterior), monto(total), usuario));
    }

    private void editarFechas(Cheque c, EdicionChequeInput in, boolean cobrado, List<ChequeEdicion> cambios, Usuario usuario) {
        LocalDateTime emision = textoONull(in.getFechaEmision()) != null ? stringToDate(in.getFechaEmision()) : null;
        LocalDateTime pagoF = textoONull(in.getFechaPago()) != null ? stringToDate(in.getFechaPago()) : null;
        boolean diferido = Boolean.TRUE.equals(c.getDiferido());
        boolean cambiaEmision = emision != null && !mismoDia(emision, c.getFechaEntrega());
        boolean cambiaPago = pagoF != null && !mismoDia(pagoF, c.getFechaPago());
        if (!cambiaEmision && !cambiaPago) return;
        if (cobrado) throw new GraphQLException("Las fechas de un cheque cobrado no se cambian.");
        if (cambiaPago && !diferido) {
            throw new GraphQLException("Un cheque al día no tiene fecha de pago aparte: cambiá la fecha de emisión.");
        }
        if (cambiaEmision) {
            LocalDateTime anterior = c.getFechaEntrega();
            // Al día: su fecha de pago es la de emisión (así lo deja la emisión) y la sigue.
            if (!diferido && c.getFechaPago() != null && mismoDia(c.getFechaPago(), anterior)) {
                cambios.add(cambio(c, ChequeEdicion.FECHA_PAGO, dia(c.getFechaPago()), dia(emision), usuario));
                c.setFechaPago(emision);
            }
            c.setFechaEntrega(emision);
            cambios.add(cambio(c, ChequeEdicion.FECHA_EMISION, dia(anterior), dia(emision), usuario));
        }
        if (cambiaPago) {
            cambios.add(cambio(c, ChequeEdicion.FECHA_PAGO, dia(c.getFechaPago()), dia(pagoF), usuario));
            c.setFechaPago(pagoF);
        }
        if (diferido) {
            if (c.getFechaPago() == null) throw new GraphQLException("Un cheque diferido requiere fecha de pago.");
            LocalDateTime base = c.getFechaEntrega() != null ? c.getFechaEntrega() : c.getCreadoEn();
            if (base != null && c.getFechaPago().toLocalDate().isBefore(base.toLocalDate())) {
                throw new GraphQLException("La fecha de pago de un cheque diferido no puede ser anterior a su emisión.");
            }
        }
    }

    private void editarBeneficiario(Cheque c, String beneficiario, List<ChequeEdicion> cambios, Usuario usuario) {
        if (beneficiario == null) return;
        String nuevo = textoONull(beneficiario);
        nuevo = nuevo != null ? nuevo.toUpperCase() : null;
        if (nuevo != null && nuevo.length() > 200) throw new GraphQLException("El beneficiario admite hasta 200 letras.");
        if (Objects.equals(nuevo, c.getBeneficiario())) return;
        cambios.add(cambio(c, ChequeEdicion.BENEFICIARIO, c.getBeneficiario(), nuevo, usuario));
        c.setBeneficiario(nuevo);
    }

    private void editarProveedor(Cheque c, EdicionChequeInput in, Optional<PagoSolicitudDetalle> pago,
                                 List<ChequeEdicion> cambios, Usuario usuario) {
        Proveedor actual = c.getProveedor();
        Proveedor nuevo;
        if (Boolean.TRUE.equals(in.getQuitarProveedor())) {
            if (actual == null) return;
            nuevo = null;
        } else if (in.getProveedorId() != null) {
            if (actual != null && in.getProveedorId().equals(actual.getId())) return;
            nuevo = proveedorRepository.findById(in.getProveedorId())
                    .orElseThrow(() -> new GraphQLException("Proveedor no encontrado: " + in.getProveedorId()));
        } else {
            return;
        }
        if (pago.isPresent()) {
            throw new GraphQLException("Este cheque es del pago #" + pago.get().getPagoId()
                    + ": el proveedor sale del pago, no se cambia desde el cheque.");
        }
        cambios.add(cambio(c, ChequeEdicion.PROVEEDOR, nombre(actual), nombre(nuevo), usuario));
        c.setProveedor(nuevo);
    }

    private void editarConcepto(Cheque c, String concepto, List<ChequeEdicion> cambios, Usuario usuario) {
        if (concepto == null) return;
        String nuevo = textoONull(concepto);
        if (Objects.equals(nuevo, textoONull(c.getConcepto()))) return;
        cambios.add(cambio(c, ChequeEdicion.CONCEPTO, c.getConcepto(), nuevo, usuario));
        c.setConcepto(nuevo);
    }

    // ── Número ──

    /** El número fuera del rango o inutilizado no se puede usar. */
    private void exigirNumeroUsable(Chequera chequera, Long numero) {
        if (chequera == null) throw new GraphQLException("El cheque no tiene chequera.");
        if (numero <= 0) throw new GraphQLException("El número del cheque tiene que ser mayor a cero.");
        ChequeGestionService.exigirEnRango(chequera, numero);
        if (inutilizadoRepository.findFirstByChequeraIdAndNumeroAndRevertidoEnIsNull(chequera.getId(), numero).isPresent()) {
            throw new GraphQLException("El número " + numero + " está inutilizado en esta chequera. Para usarlo, revertí"
                    + " la inutilización desde Chequeras.");
        }
    }

    /** true si el cheque cambió de número. */
    private boolean editarNumero(Cheque c, Chequera chequera, long nuevo, EdicionChequeInput in, List<ChequeEdicion> cambios,
                                 Usuario usuario) {
        Long viejo = c.getNumero() != null ? c.getNumero().longValue() : null;
        exigirNumeroUsable(chequera, nuevo);
        Cheque otro = gestion.ocupante(chequera.getId(), nuevo);
        if (otro != null && otro.getId().equals(c.getId())) otro = null;

        if (otro == null) {
            ponerNumero(c, nuevo);
        } else if (in.getConflicto() == null) {
            throw new GraphQLException(mensajeOcupado(otro, nuevo));
        } else if (in.getConflicto() == ConflictoNumeroCheque.ANULAR_OTRO) {
            liberarOtro(otro, in.getAnulacionOtro(), usuario);
            ponerNumero(c, nuevo);
        } else {
            intercambiar(c, otro, viejo, nuevo, cambios, usuario);
        }
        cambios.add(cambio(c, ChequeEdicion.NUMERO, viejo != null ? String.valueOf(viejo) : null, String.valueOf(nuevo), usuario));

        // El número que deja (salvo en el intercambio, que lo toma el otro) queda libre: la chequera vuelve a él.
        if (in.getConflicto() != ConflictoNumeroCheque.INTERCAMBIAR || otro == null) {
            if (viejo != null && (chequera.getSiguienteNumero() == null || viejo < chequera.getSiguienteNumero())) {
                chequera.setSiguienteNumero(viejo);
                chequeraService.save(chequera);
            }
        }
        gestion.actualizarAgotada(chequera);
        return true;
    }

    private void ponerNumero(Cheque c, long numero) {
        c.setNumero((double) numero);
        guardarYVolcar(c);
    }

    /**
     * El otro deja el número: si está pendiente o cobrado se anula con la hoja liberada (el número pasa al editado); si
     * ya estaba anulado, solo libera su número. La anulación tiene las mismas reglas que desde el menú: un cobrado o un
     * cheque de un pago no se anulan sueltos.
     */
    private void liberarOtro(Cheque otro, AnulacionChequeInput anulacion, Usuario usuario) {
        if (otro.getEstado() == EstadoCheque.ANULADO) {
            Cheque o = chequeRepository.lockById(otro.getId()).orElse(otro);
            o.setNumeroLiberado(true);
            guardarYVolcar(o);
            return;
        }
        if (anulacion == null || anulacion.getMotivo() == null) {
            throw new GraphQLException("Indicá el motivo para anular el cheque Nº " + numeroDe(otro) + ".");
        }
        gestion.anular(otro.getId(), null, new AnulacionChequeInput(anulacion.getMotivo(), anulacion.getObservacion(), true), usuario);
        entityManager.flush();
    }

    /** Los dos cambian de número. El índice único no es diferible: el editado pasa por un número provisorio. */
    private void intercambiar(Cheque c, Cheque otro, Long viejo, long nuevo, List<ChequeEdicion> cambios, Usuario usuario) {
        if (otro.getEstado() == EstadoCheque.ANULADO) {
            throw new GraphQLException("El cheque Nº " + nuevo + " está anulado: no se intercambia, liberá su número.");
        }
        if (viejo == null) throw new GraphQLException("El cheque no tiene número para intercambiar.");
        Cheque o = chequeRepository.lockById(otro.getId()).orElse(otro);
        entityManager.refresh(o);
        c.setNumero((double) -c.getId());
        guardarYVolcar(c);
        o.setNumero((double) viejo);
        guardarYVolcar(o);
        c.setNumero((double) nuevo);
        guardarYVolcar(c);
        cambios.add(cambio(o, ChequeEdicion.NUMERO, String.valueOf(nuevo), String.valueOf(viejo), usuario));
    }

    private void guardarYVolcar(Cheque c) {
        chequeService.save(c);
        entityManager.flush();
    }

    static String mensajeOcupado(Cheque otro, long numero) {
        String quien = otro.getBeneficiario() != null ? otro.getBeneficiario()
                : (otro.getProveedor() != null ? nombre(otro.getProveedor()) : "sin beneficiario");
        return "El número " + numero + " ya es del cheque de " + quien + " por " + monto(otro.getTotal())
                + " (" + (otro.getEstado() != null ? otro.getEstado().name().toLowerCase() : "sin estado")
                + "). Elegí anularlo o intercambiar los números.";
    }

    // ── Utilidades ──

    private static ChequeEdicion cambio(Cheque c, String campo, String antes, String despues, Usuario usuario) {
        ChequeEdicion e = new ChequeEdicion();
        e.setCheque(c);
        e.setCampo(campo);
        e.setValorAnterior(antes);
        e.setValorNuevo(despues);
        e.setUsuario(usuario);
        return e;
    }

    private static boolean iguales(Double a, Double b) {
        if (a == null || b == null) return a == null && b == null;
        return BigDecimal.valueOf(a).compareTo(BigDecimal.valueOf(b)) == 0;
    }

    private static boolean mismoDia(LocalDateTime a, LocalDateTime b) {
        if (a == null || b == null) return a == null && b == null;
        return a.toLocalDate().equals(b.toLocalDate());
    }

    private static String dia(LocalDateTime f) {
        return f != null ? f.format(DIA) : null;
    }

    static String monto(Double v) {
        if (v == null) return null;
        DecimalFormat f = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(new Locale("es", "PY")));
        return f.format(v);
    }

    private static String nombre(Proveedor p) {
        return p == null ? null : (p.getPersona() != null ? p.getPersona().getNombre() : ("Proveedor #" + p.getId()));
    }

    private static String numeroDe(Cheque c) {
        return c.getNumero() != null ? String.valueOf(c.getNumero().longValue()) : String.valueOf(c.getId());
    }

    /** El número pedido como entero; uno con decimales se rechaza. */
    public static Long entero(Double numero) {
        if (numero == null) return null;
        if (numero.isNaN() || numero.isInfinite() || numero != Math.rint(numero)) {
            throw new GraphQLException("El número del cheque tiene que ser un entero.");
        }
        return numero.longValue();
    }

    private static String textoONull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
