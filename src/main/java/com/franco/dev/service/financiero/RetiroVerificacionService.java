package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.*;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.CategoriaDiferenciaRetiro;
import com.franco.dev.domain.financiero.enums.EstadoCasoRetiro;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.financiero.enums.ResultadoVerificacionRetiro;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.repository.financiero.*;
import com.franco.dev.domain.financiero.Moneda;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Verificación de un retiro de PDV al recibirlo en tesorería.
 *
 * <p>El que recibe cuenta la plata contra lo que declaró el PDV, y <b>a la caja mayor entra lo
 * contado</b>. El retiro y su detalle no se tocan nunca: son la declaración del origen y son la
 * evidencia. La diferencia vive en la verificación, y si la hay se abre un caso para que otro
 * lo investigue — el que recibe no investiga.</p>
 *
 * <p>Todo ocurre en una transacción: verificar, acreditar y marcar el retiro. Es el mismo
 * patrón atómico de {@link RetiroIngresoService}, y es lo que evita que el poller heredado se
 * cuele entre la asignación de caja y el posteo.</p>
 */
@Service
@AllArgsConstructor
public class RetiroVerificacionService {

    private final RetiroRepository retiroRepository;
    private final RetiroDetalleService retiroDetalleService;
    private final RetiroVerificacionRepository verificacionRepository;
    private final RetiroCasoRepository casoRepository;
    private final MovimientoCajaVirtualRepository movimientoRepository;
    private final CajaVirtualService cajaVirtualService;
    private final MonedaService monedaService;
    private final TesoreriaService tesoreriaService;
    private final TesoreriaSecurityService seguridad;
    private final com.franco.dev.service.empresarial.SucursalService sucursalService;
    private final CajaSinRetiroService cajaSinRetiro;

    /** Lo que el usuario contó de una moneda. */
    @Data
    public static class ConteoMoneda {
        private Long monedaId;
        private BigDecimal contado;
        private CategoriaDiferenciaRetiro categoria;
    }

    /**
     * Cuenta un retiro, lo acredita y lo cierra.
     *
     * @param rapida true si se confirmó lo declarado sin contar por denominación. Queda
     *               marcado: si después aparece una diferencia, hay que poder saber que ese
     *               retiro nunca se contó billete por billete.
     */
    @Transactional
    public RetiroVerificacion verificar(Long retiroId, Long sucursalId, Long cajaVirtualId,
                                        List<ConteoMoneda> conteos, boolean rapida,
                                        String observacion, Usuario usuario) {

        // Lock pesimista antes de mirar nada: sin esto dos tesoreros (o un doble click) leen
        // los dos que no hay verificación y acreditan dos veces la misma plata. El índice
        // único de retiro_verificacion es la red de abajo; el lock serializa antes.
        // El ACL de la caja se exige acá y no solo en TesoreriaService.registrar: un retiro
        // contado en cero no postea ningún movimiento, así que ese choke point no se ejecuta y
        // el retiro terminaba asignado a una caja sobre la que el usuario no tiene permiso.
        seguridad.requireEscrituraCaja(cajaVirtualId);
        // El rol acotado recibe en su caja solo los retiros de las sucursales que esa caja cubre (la propia
        // y sus adicionales). Va antes de tocar el retiro: si no, los mensajes de estado dirían si existe o
        // no un retiro de otra sucursal.
        if (seguridad.operaAcotado() && !seguridad.sucursalesDeCajaIds(cajaVirtualId).contains(sucursalId)) {
            throw new GraphQLException("No autorizado: solo podés ingresar retiros de las sucursales de tu caja.");
        }

        Retiro retiro = retiroRepository.lockByIdAndSucursalId(retiroId, sucursalId)
                .orElseThrow(() -> new GraphQLException("Retiro no encontrado: " + retiroId + "/" + sucursalId));

        if (retiro.getMovimientoCajaVirtualId() != null) {
            throw new GraphQLException("El retiro #" + retiroId + " ya fue ingresado a una caja mayor");
        }
        verificacionRepository.findVigente(retiroId, sucursalId).ifPresent(v -> {
            throw new GraphQLException("El retiro #" + retiroId + " ya fue verificado");
        });
        // Cancelado, la plata volvió a la caja del PDV: acreditarla además en la caja mayor la cuenta dos
        // veces (issue #376). Leído de la base, después del lock.
        if (retiroRepository.findSituacion(retiroId, sucursalId)
                .map(com.franco.dev.repository.financiero.RetiroSituacion::estaCancelado)
                .orElse(retiro.getEstado() == com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO)) {
            throw new GraphQLException("El retiro #" + retiroId + " está cancelado: habilitalo antes de verificarlo.");
        }
        // Su caja ya entró sin retiro (el retiro llegó tarde, se habilitó o la caja se reabrió): la plata entraría dos veces.
        cajaSinRetiro.ingresoActivo(retiro.getCajaSalidaId(), sucursalId).ifPresent(texto -> {
            throw new GraphQLException(texto + CajaSinRetiroService.ANULAR_ANTES_DEL_RETIRO);
        });

        CajaVirtual caja = cajaVirtualService.findById(cajaVirtualId)
                .orElseThrow(() -> new GraphQLException("Caja mayor no encontrada: " + cajaVirtualId));

        RetiroVerificacion guardada = verificacionRepository.save(
                armarVerificacion(retiro, conteos, rapida, observacion, usuario));
        acreditar(retiro, caja, guardada, usuario);
        concluir(retiro, guardada, cajaVirtualId, usuario);
        return guardada;
    }

    /** Motivo de los contra-movimientos y del cierre del caso viejo al corregir un conteo. */
    static final String MOTIVO_CORRECCION = "CORRECCION DE CONTEO";

    /**
     * Corrige el conteo de una verificación ya acreditada: la anula y verifica de nuevo con lo contado ahora,
     * en la misma caja y en una sola transacción. Si algo se rechaza, todo queda como estaba.
     *
     * <p>No es {@link #anular} seguido de {@link #verificar}, por dos órdenes que importan:</p>
     * <ul>
     *   <li><b>Primero se acredita lo nuevo y después se revierte lo viejo.</b> Cada movimiento valida el saldo
     *   por separado: revirtiendo primero, una caja que ya gastó lo que entró del retiro rechazaría la corrección
     *   por saldo insuficiente aunque el conteo nuevo fuera mayor.</li>
     *   <li><b>El lock de la caja del PDV ({@code ingresoActivo}) se toma antes que cualquier saldo</b>, igual que
     *   en {@code verificar}: al revés, un ingreso concurrente de otro retiro de esa caja puede trabarse con
     *   este.</li>
     * </ul>
     */
    @Transactional
    public RetiroVerificacion corregir(Long verificacionId, List<ConteoMoneda> conteos, boolean rapida,
                                       String observacion, Usuario usuario) {
        RetiroVerificacion previa = verificacionRepository.findById(verificacionId)
                .orElseThrow(() -> new GraphQLException("Verificación no encontrada: " + verificacionId));
        Long retiroId = previa.getRetiroId();
        Long sucursalId = previa.getSucursalId();
        // La corrección vuelve a la caja que tiene asignado el retiro. El acceso va antes del estado, como en anular.
        Long cajaVirtualId = retiroRepository.findSituacion(retiroId, sucursalId)
                .map(RetiroSituacion::getCajaVirtualId).orElse(null);
        if (cajaVirtualId == null) {
            throw new GraphQLException("El retiro #" + retiroId + " no tiene caja mayor asignada: no hay conteo que corregir.");
        }
        seguridad.requireEscrituraCaja(cajaVirtualId);
        if (Boolean.TRUE.equals(previa.getAnulada())) {
            throw new GraphQLException("La verificación ya está anulada");
        }
        Retiro retiro = retiroRepository.lockByIdAndSucursalId(retiroId, sucursalId)
                .orElseThrow(() -> new GraphQLException("Retiro no encontrado"));
        // Releída después del lock: otra corrección o anulación pudo terminar mientras esta esperaba (issue #376).
        if (verificacionRepository.findAnuladaById(verificacionId).orElse(false)) {
            throw new GraphQLException("La verificación ya está anulada: el retiro ya se corrigió o se anuló.");
        }
        tesoreriaService.requireDentroDelLimiteDeAnulacion(previa.getCreadoEn(), "La verificación #" + verificacionId);
        // Una diferencia ya resuelta con veredicto (p. ej. imputada a un cajero) no se contradice desde la caja.
        casoRepository.findByVerificacionId(verificacionId)
                .filter(c -> c.getEstado() == EstadoCasoRetiro.RESUELTO && c.getVeredicto() != null)
                .ifPresent(c -> {
                    throw new GraphQLException("El caso #" + c.getId() + " de este retiro ya se resolvió con veredicto:"
                            + " corregir el conteo lo contradiría.");
                });
        if (retiroRepository.findSituacion(retiroId, sucursalId)
                .map(RetiroSituacion::estaCancelado).orElse(false)) {
            throw new GraphQLException("El retiro #" + retiroId + " está cancelado: no se puede corregir su conteo.");
        }
        cajaSinRetiro.ingresoActivo(retiro.getCajaSalidaId(), sucursalId).ifPresent(texto -> {
            throw new GraphQLException(texto + CajaSinRetiroService.ANULAR_ANTES_DEL_RETIRO);
        });
        CajaVirtual caja = cajaVirtualService.findById(cajaVirtualId)
                .orElseThrow(() -> new GraphQLException("Caja mayor no encontrada: " + cajaVirtualId));
        RetiroVerificacion armada = armarVerificacion(retiro, conteos, rapida, observacion, usuario);
        // Volver a guardar lo mismo anularía y re-acreditaría el retiro sin corregir nada: dos movimientos de ruido.
        if (contadoPorMoneda(armada).equals(contadoPorMoneda(previa))) {
            throw new GraphQLException("El conteo coincide con el anterior: no hay nada que corregir.");
        }

        // Los de la previa, antes de postear los nuevos: después la consulta traería los dos.
        List<MovimientoCajaVirtual> viejos = movimientoRepository
                .findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue(
                        OrigenMovimientoTipo.RETIRO_CAJA, retiroId, sucursalId);

        previa.setAnulada(true);
        verificacionRepository.save(previa);
        // El índice único de la verificación vigente exige que la anulación llegue a la base antes del INSERT de la
        // nueva: Hibernate ordena los inserts antes que los updates dentro de un mismo flush.
        verificacionRepository.flush();

        RetiroVerificacion nueva = verificacionRepository.save(armada);
        acreditar(retiro, caja, nueva, usuario);
        for (MovimientoCajaVirtual m : viejos) {
            tesoreriaService.revertir(m, MOTIVO_CORRECCION, usuario);
        }
        cerrarCasoPorAnulacion(previa, MOTIVO_CORRECCION, usuario);
        concluir(retiro, nueva, cajaVirtualId, usuario);
        return nueva;
    }

    /** Lo contado por moneda, sin las monedas en cero (contadas en 0 o no contadas dan lo mismo en la caja). */
    private static Map<Long, BigDecimal> contadoPorMoneda(RetiroVerificacion v) {
        Map<Long, BigDecimal> porMoneda = new HashMap<>();
        for (RetiroVerificacionDetalle d : v.getDetalles() != null ? v.getDetalles() : Collections.<RetiroVerificacionDetalle>emptyList()) {
            if (d.getMoneda() == null || d.getContado() == null || d.getContado().signum() == 0) continue;
            porMoneda.merge(d.getMoneda().getId(), d.getContado(), BigDecimal::add);
        }
        // 800000.0000 de la base y 800000 del cliente son el mismo monto, pero BigDecimal.equals mira la escala.
        porMoneda.replaceAll((k, val) -> val.stripTrailingZeros());
        return porMoneda;
    }

    /**
     * La verificación de lo contado contra lo declarado, por moneda, sin guardar. Valida cada conteo (no negativo,
     * decimales de la moneda, moneda no declarada activa).
     */
    private RetiroVerificacion armarVerificacion(Retiro retiro, List<ConteoMoneda> conteos, boolean rapida,
                                                 String observacion, Usuario usuario) {
        Long retiroId = retiro.getId();
        Long sucursalId = retiro.getSucursalId();
        Map<Long, BigDecimal> declaradoPorMoneda = declaradoPorMoneda(retiro);
        Map<Long, ConteoMoneda> contadoPorMoneda = new LinkedHashMap<>();
        for (ConteoMoneda c : conteos != null ? conteos : Collections.<ConteoMoneda>emptyList()) {
            if (c.getMonedaId() == null) continue;
            contadoPorMoneda.put(c.getMonedaId(), c);
        }
        // Sin ningún conteo no hay verificación: es un cliente que no pudo leer lo declarado (un desktop
        // viejo que escanea un retiro sin su detalle). Acreditar 0 abriría un caso por todo el retiro.
        if (contadoPorMoneda.isEmpty() && !declaradoPorMoneda.isEmpty()) {
            throw new GraphQLException("No llegó el conteo del retiro #" + retiroId
                    + ": cerrá la verificación, volvé a abrirla y contá de nuevo.");
        }

        RetiroVerificacion verificacion = new RetiroVerificacion();
        verificacion.setRetiroId(retiroId);
        verificacion.setSucursalId(sucursalId);
        verificacion.setUsuario(usuario);
        verificacion.setCreadoEn(LocalDateTime.now());
        verificacion.setRapida(rapida);
        verificacion.setObservacion(observacion != null ? observacion.toUpperCase() : null);
        verificacion.setAnulada(false);

        // La comparación es por moneda y nunca por total convertido: un retiro puede cerrar en
        // el total y tener 100 R$ de menos con su equivalente de más en guaraníes. Eso es un
        // cambio informal hecho en el camino, no un retiro correcto.
        Set<Long> monedas = new LinkedHashSet<>();
        monedas.addAll(declaradoPorMoneda.keySet());
        monedas.addAll(contadoPorMoneda.keySet());

        boolean hayDiferencia = false;
        for (Long monedaId : monedas) {
            BigDecimal declarado = declaradoPorMoneda.getOrDefault(monedaId, BigDecimal.ZERO);
            ConteoMoneda c = contadoPorMoneda.get(monedaId);
            Moneda moneda = monedaService.findById(monedaId)
                    .orElseThrow(() -> new GraphQLException("La moneda " + monedaId + " no existe."));
            // Una moneda que el cajero no declaró (sobrante en otra moneda, desk #670) tiene que estar
            // activa. Una declarada se acepta igual: el retiro ya existe y no se le puede cambiar.
            if (!declaradoPorMoneda.containsKey(monedaId) && Boolean.FALSE.equals(moneda.getActivo())) {
                throw new GraphQLException("La moneda " + moneda.getDenominacion()
                        + " está inactiva: no se puede contar en un retiro que no la declaró.");
            }
            BigDecimal contado = contadoValido(
                    c != null && c.getContado() != null ? c.getContado() : BigDecimal.ZERO, moneda, retiroId);
            BigDecimal diferencia = contado.subtract(declarado);

            RetiroVerificacionDetalle d = new RetiroVerificacionDetalle();
            d.setMoneda(moneda);
            d.setDeclarado(declarado);
            d.setContado(contado);
            d.setDiferencia(diferencia);
            if (diferencia.signum() != 0) {
                hayDiferencia = true;
                d.setCategoria(categoriaDe(c != null ? c.getCategoria() : null, diferencia));
            }
            verificacion.agregarDetalle(d);
        }

        verificacion.setResultado(hayDiferencia
                ? ResultadoVerificacionRetiro.CON_DIFERENCIA
                : ResultadoVerificacionRetiro.SIN_DIFERENCIA);
        return verificacion;
    }

    /** Marca el retiro verificado en la caja y abre el caso si hubo diferencia. */
    private void concluir(Retiro retiro, RetiroVerificacion guardada, Long cajaVirtualId, Usuario usuario) {
        boolean hayDiferencia = guardada.getResultado() == ResultadoVerificacionRetiro.CON_DIFERENCIA;
        // Los estados de verificación existen en el enum desde V0, en central y en toda
        // filial: emitirlos no puede cortar la réplica. Este UPDATE sí baja a la filial
        // (V155.1 habilitó central -> filial para la cabecera del retiro).
        retiro.setEstado(hayDiferencia
                ? com.franco.dev.domain.financiero.enums.EstadoRetiro.VERIFICADO_CONCLUIDO_CON_PROBLEMA
                : com.franco.dev.domain.financiero.enums.EstadoRetiro.VERIFICADO_CONCLUIDO_SIN_PROBLEMA);
        retiro.setCajaVirtualId(cajaVirtualId);
        retiroRepository.save(retiro);

        if (hayDiferencia) abrirCaso(guardada, usuario);
    }

    /**
     * El motivo de una diferencia distinta de cero. FALTANTE y SOBRANTE los dice el signo, no el cliente: el
     * desktop fijaba el motivo con el primer dígito tipeado (5 contra 200 declarados) y no lo recalculaba al
     * llegar a 500 (retiro 2108 de la 22). Los demás motivos los elige el usuario y se respetan.
     */
    static CategoriaDiferenciaRetiro categoriaDe(CategoriaDiferenciaRetiro elegida, BigDecimal diferencia) {
        if (elegida != null && elegida != CategoriaDiferenciaRetiro.FALTANTE
                && elegida != CategoriaDiferenciaRetiro.SOBRANTE) {
            return elegida;
        }
        return diferencia.signum() < 0 ? CategoriaDiferenciaRetiro.FALTANTE : CategoriaDiferenciaRetiro.SOBRANTE;
    }

    /** Por debajo de esto, la diferencia con el monto redondeado es ruido de punto flotante del cliente. */
    private static final BigDecimal TOLERANCIA_FLOTANTE = new BigDecimal("0.000001");

    /**
     * El contado de una moneda, validado y en los decimales de la moneda. Rechaza negativos y montos con
     * más decimales de los que la moneda admite (1.000,5 Gs). El contado llega como Float: un cliente
     * que suma doubles manda 30.299999999999997, y eso es ruido, no un monto, así que se normaliza.
     */
    static BigDecimal contadoValido(BigDecimal contado, Moneda moneda, Long retiroId) {
        if (contado.signum() < 0) {
            throw new GraphQLException("El conteo de " + moneda.getDenominacion() + " del retiro #" + retiroId
                    + " no puede ser negativo.");
        }
        int decimales = decimalesDe(moneda);
        BigDecimal redondeado = contado.setScale(decimales, RoundingMode.HALF_UP);
        if (contado.subtract(redondeado).abs().compareTo(TOLERANCIA_FLOTANTE) >= 0) {
            throw new GraphQLException("El conteo de " + moneda.getDenominacion() + " del retiro #" + retiroId
                    + " admite hasta " + decimales + " decimales.");
        }
        return redondeado;
    }

    /** Decimales de la moneda; sin dato, el respaldo de siempre: el guaraní sin fracción, las demás con 2. */
    static int decimalesDe(Moneda moneda) {
        if (moneda.getDecimales() != null && moneda.getDecimales() >= 0) return moneda.getDecimales();
        String d = moneda.getDenominacion();
        return d != null && d.toUpperCase().contains("GUARAN") ? 0 : 2;
    }

    /** Lo que declaró el PDV, agrupado por moneda. Se lee del retiro_detalle, que es inmutable. */
    private Map<Long, BigDecimal> declaradoPorMoneda(Retiro retiro) {
        Map<Long, BigDecimal> porMoneda = new LinkedHashMap<>();
        List<RetiroDetalle> detalles = retiroDetalleService.findByRetiroId(retiro.getId(), retiro.getSucursalId());
        for (RetiroDetalle d : detalles) {
            if (d.getMoneda() == null || d.getCantidad() == null) continue;
            porMoneda.merge(d.getMoneda().getId(), BigDecimal.valueOf(d.getCantidad()), BigDecimal::add);
        }
        return porMoneda;
    }

    /**
     * Postea en la caja mayor <b>lo contado</b>, una línea por moneda.
     *
     * El movimiento lleva {@code origenSucursalId} además del {@code origenId}: el id del
     * retiro no es global (cada filial numera desde 1) y una caja mayor recibe retiros de
     * varias sucursales, así que sin la sucursal no se puede volver a encontrar el movimiento
     * de <i>este</i> retiro.
     */
    private void acreditar(Retiro retiro, CajaVirtual caja, RetiroVerificacion verificacion, Usuario usuario) {
        // Misma descripción que arma el poller, para que el historial de caja se lea igual
        // venga por donde venga.
        String nombreSucursal = sucursalService.findById(retiro.getSucursalId())
                .map(com.franco.dev.domain.empresarial.Sucursal::getNombre)
                .orElse("Sucursal " + retiro.getSucursalId());
        String descripcion = RetiroDescripcion.de(retiro, nombreSucursal);

        Long ultimoMovId = null;
        for (RetiroVerificacionDetalle d : verificacion.getDetalles()) {
            if (d.getContado() == null || d.getContado().signum() <= 0) continue;
            MovimientoCajaVirtual mov = new MovimientoCajaVirtual();
            mov.setCajaVirtual(caja);
            mov.setTipoMovimiento(CajaVirtualTipoMovimiento.INGRESO);
            mov.setCantidad(d.getContado().doubleValue());
            mov.setMoneda(d.getMoneda());
            mov.setUsuario(usuario);
            mov.setDescripcion(descripcion);
            mov.setReferenciaId(retiro.getId());
            mov.setOrigenTipo(OrigenMovimientoTipo.RETIRO_CAJA);
            mov.setOrigenId(retiro.getId());
            mov.setOrigenSucursalId(retiro.getSucursalId());
            ultimoMovId = tesoreriaService.registrar(mov).getId();
        }
        // -1 marca "verificado y procesado, sin movimientos" (un retiro contado en cero).
        retiro.setMovimientoCajaVirtualId(ultimoMovId != null ? ultimoMovId : -1L);
    }

    private void abrirCaso(RetiroVerificacion verificacion, Usuario usuario) {
        RetiroCaso caso = new RetiroCaso();
        caso.setRetiroId(verificacion.getRetiroId());
        caso.setSucursalId(verificacion.getSucursalId());
        caso.setVerificacion(verificacion);
        caso.setEstado(EstadoCasoRetiro.ABIERTO);
        caso.setAbiertoPor(usuario);
        caso.setCreadoEn(LocalDateTime.now());
        casoRepository.save(caso);
    }

    /**
     * Deshace una verificación ya acreditada: el que recibe también se puede equivocar.
     *
     * Los movimientos se ubican por {@code (origenTipo, origenId, origenSucursalId)} — sin la
     * sucursal se revertirían los de un retiro homónimo de otra filial.
     */
    @Transactional
    public RetiroVerificacion anular(Long verificacionId, String motivo, Usuario usuario) {
        RetiroVerificacion v = verificacionRepository.findById(verificacionId)
                .orElseThrow(() -> new GraphQLException("Verificación no encontrada: " + verificacionId));
        // El acceso a la caja va antes del estado y del límite, igual que en TesoreriaService.revertir.
        cajasDeLaVerificacion(v).forEach(seguridad::requireEscrituraCaja);
        if (Boolean.TRUE.equals(v.getAnulada())) {
            throw new GraphQLException("La verificación ya está anulada");
        }
        Retiro retiro = retiroRepository.lockByIdAndSucursalId(v.getRetiroId(), v.getSucursalId())
                .orElseThrow(() -> new GraphQLException("Retiro no encontrado"));
        // El chequeo de arriba es anterior al lock. Si otra anulación de esta verificación commiteó mientras
        // esta esperaba —y alguien volvió a verificar el retiro—, los movimientos activos que siguen son los
        // de la verificación NUEVA: revertirlos descuadra la caja (issue #376).
        if (verificacionRepository.findAnuladaById(verificacionId).orElse(Boolean.TRUE.equals(v.getAnulada()))) {
            throw new GraphQLException("La verificación ya está anulada");
        }
        // Límite de antigüedad sobre la fecha de la verificación, antes de revertir nada. Al resolver un caso
        // el rechazo deshace también el veredicto: el caso se resuelve sin anular la verificación (issue #370).
        tesoreriaService.requireDentroDelLimiteDeAnulacion(v.getCreadoEn(), "La verificación #" + verificacionId);

        List<MovimientoCajaVirtual> movimientos = movimientoRepository
                .findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue(
                        OrigenMovimientoTipo.RETIRO_CAJA, v.getRetiroId(), v.getSucursalId());
        for (MovimientoCajaVirtual m : movimientos) {
            tesoreriaService.revertir(m, motivo, usuario);
        }

        v.setAnulada(true);
        verificacionRepository.save(v);

        // Vuelve a flotar: sin caja asignada y sin movimiento, listo para verificarse de nuevo.
        retiro.setMovimientoCajaVirtualId(null);
        retiro.setCajaVirtualId(null);
        // Un retiro cancelado sigue cancelado: anular su verificación no es habilitarlo. Solo puede pasar
        // con datos anteriores a que cancelar un verificado se rechazara.
        boolean cancelado = retiroRepository.findSituacion(v.getRetiroId(), v.getSucursalId())
                .map(com.franco.dev.repository.financiero.RetiroSituacion::estaCancelado)
                .orElse(retiro.getEstado() == com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO);
        retiro.setEstado(cancelado
                ? com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO
                : com.franco.dev.domain.financiero.enums.EstadoRetiro.CONCLUIDO);
        retiroRepository.save(retiro);

        cerrarCasoPorAnulacion(v, motivo, usuario);
        return v;
    }

    /**
     * El caso NO se borra: es el registro de que hubo una diferencia y de quién la miró.
     * Si todavía estaba abierto se cierra sin veredicto — nadie determinó nada, la
     * verificación se deshizo y al recontar se abrirá uno nuevo. Si ya venía resuelto (el
     * investigador concluyó "contó mal tesorería" y pidió anular), se deja intacto.
     * Con un UPDATE dirigido, no leyendo el caso y guardándolo: así no le pisa el veredicto a quien
     * lo esté resolviendo en este mismo momento (ver RetiroCasoRepository.cerrarPorAnulacion).
     */
    private void cerrarCasoPorAnulacion(RetiroVerificacion v, String motivo, Usuario usuario) {
        casoRepository.cerrarPorAnulacion(v.getId(), EstadoCasoRetiro.RESUELTO,
                "CERRADO POR ANULACION DE LA VERIFICACION"
                        + (motivo != null && !motivo.isEmpty() ? ": " + motivo.toUpperCase() : ""),
                usuario, LocalDateTime.now());
    }

    /**
     * Cajas sobre las que hay que poder escribir para anular la verificación. Vigente: la caja que tiene asignada el
     * retiro (también cuando se contó en cero y no hubo movimiento). Ya anulada: las cajas de los movimientos que tuvo
     * el retiro; si se volvió a verificar en otra caja entran las dos (pide de más, nunca de menos).
     */
    private List<Long> cajasDeLaVerificacion(RetiroVerificacion v) {
        if (!Boolean.TRUE.equals(v.getAnulada())) {
            Long caja = retiroRepository.findSituacion(v.getRetiroId(), v.getSucursalId())
                    .map(RetiroSituacion::getCajaVirtualId).orElse(null);
            if (caja != null) return Collections.singletonList(caja);
        }
        return movimientoRepository.findByOrigenTipoAndOrigenIdAndOrigenSucursalId(
                        OrigenMovimientoTipo.RETIRO_CAJA, v.getRetiroId(), v.getSucursalId()).stream()
                .map(m -> m.getCajaVirtual() != null ? m.getCajaVirtual().getId() : null)
                .filter(Objects::nonNull).distinct().sorted().collect(java.util.stream.Collectors.toList());
    }
}
