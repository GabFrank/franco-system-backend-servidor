package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoBancario;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.OperacionFinanciera;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.MovimientoBancarioTipo;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.financiero.enums.TipoOperacionFinanciera;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.repository.financiero.MovimientoBancarioRepository;
import com.franco.dev.repository.financiero.MovimientoCajaVirtualRepository;
import com.franco.dev.repository.financiero.OperacionFinancieraRepository;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * Operaciones financieras: los 5 tipos (cambio divisa, depósito/retiro banco,
 * transferencia entre cajas, transferencia bancaria). Cada una postea los
 * movimientos de caja mayor (via {@link TesoreriaService}) y/o de banco (via
 * {@link BancoLedgerService}) que correspondan, de forma atómica.
 */
@Service
@AllArgsConstructor
public class OperacionFinancieraService {

    private final OperacionFinancieraRepository repository;
    private final TesoreriaService tesoreriaService;
    private final BancoLedgerService bancoLedgerService;
    private final MovimientoCajaVirtualRepository movimientoCajaVirtualRepository;
    private final MovimientoBancarioRepository movimientoBancarioRepository;
    private final ComprobanteNumeracionService comprobanteNumeracionService;
    private final TesoreriaSecurityService seguridad;
    private final com.franco.dev.repository.financiero.CajaVirtualConfiguracionRepository cajaConfiguracionRepository;

    /**
     * {@code visibles} = las cajas que el usuario puede ver (como {@code CajaVirtualService.findAll}): null = todas
     * (superusuario o proceso de sistema). Las solo bancarias entran siempre: las cuentas no tienen acceso por caja.
     */
    public Page<OperacionFinanciera> findAll(java.util.List<Long> visibles, Pageable pageable) {
        if (visibles == null) return repository.findAllByOrderByCreadoEnDescIdDesc(pageable);
        // «in ()» no es válido en JPQL: sin cajas visibles se pasa un id que no existe y quedan solo las bancarias.
        return repository.findVisibles(visibles.isEmpty() ? java.util.Collections.singletonList(-1L) : visibles, pageable);
    }

    private void req(boolean cond, String msg) { if (!cond) throw new GraphQLException(msg); }

    @Transactional
    public OperacionFinanciera registrar(OperacionFinanciera op, Usuario usuario) {
        req(op.getTipoOperacion() != null, "Tipo de operación requerido");
        exigirSinCuentasQueNoCorresponden(op);
        // Antes de validar: si se derivara después, la moneda que se asienta no sería la que se validó.
        derivarMonedasDeCuentas(op);
        exigirPermitidaEnModoAcotado(op);
        exigirEnvioValido(op);
        validarDestinoDeDiferencia(op);
        normalizarCotizacion(op);
        op.setUsuario(usuario);
        op.setAnulado(false);
        // Antes del save: el tipeado no puede repetirse, y vacío es «sin número», que se autonumera si la
        // serie OPERACION_FINANCIERA existe (issue #376).
        op.setNumeroComprobante(comprobanteNumeracionService.resolver("OPERACION_FINANCIERA", op.getNumeroComprobante(),
                repository::existeComprobante, "una operación financiera"));
        OperacionFinanciera saved = repository.save(op);

        TipoOperacionFinanciera t = op.getTipoOperacion();
        switch (t) {
            case CAMBIO_DIVISA: {
                // Cada lado puede ser una caja mayor o una cuenta bancaria: los cambios entre
                // cuentas son tan comunes como los de mostrador, y antes había que registrarlos
                // como dos operaciones sueltas, perdiendo la relación entre las dos patas.
                boolean cajaOrig = op.getCajaMayorOrigen() != null;
                boolean bancoOrig = op.getCuentaBancariaOrigen() != null;
                boolean cajaDest = op.getCajaMayorDestino() != null;
                boolean bancoDest = op.getCuentaBancariaDestino() != null;
                req(cajaOrig ^ bancoOrig, "Elegí una caja mayor o una cuenta bancaria de origen, no las dos");
                req(cajaDest ^ bancoDest, "Elegí una caja mayor o una cuenta bancaria de destino, no las dos");
                req(!(bancoOrig && bancoDest
                                && op.getCuentaBancariaOrigen().getId().equals(op.getCuentaBancariaDestino().getId())),
                        "La cuenta de origen y la de destino no pueden ser la misma");

                Runnable salida = () -> {
                    if (cajaOrig) {
                        cajaMov(op.getCajaMayorOrigen(), CajaVirtualTipoMovimiento.EGRESO,
                                montoOrigen(op), op.getMonedaOrigen(), saved, usuario);
                    } else {
                        bancoLedgerService.registrar(op.getCuentaBancariaOrigen().getId(),
                                MovimientoBancarioTipo.SALIDA_MANUAL, montoOrigen(op),
                                OperacionFinancieraDescripcion.de(saved, OperacionFinancieraDescripcion.Lado.ORIGEN),
                                OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), saved.getId(), usuario);
                    }
                };
                Runnable entrada = () -> {
                    if (cajaDest) {
                        cajaMov(op.getCajaMayorDestino(), CajaVirtualTipoMovimiento.INGRESO,
                                montoDestino(op), op.getMonedaDestino(), saved, usuario);
                    } else {
                        bancoLedgerService.registrar(op.getCuentaBancariaDestino().getId(),
                                MovimientoBancarioTipo.ENTRADA_MANUAL, montoDestino(op),
                                OperacionFinancieraDescripcion.de(saved, OperacionFinancieraDescripcion.Lado.DESTINO),
                                OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), saved.getId(), usuario);
                    }
                };
                ejecutarEnOrden(
                        new Pata(salida, cajaOrig ? op.getCajaMayorOrigen().getId() : null,
                                bancoOrig ? op.getCuentaBancariaOrigen().getId() : null),
                        new Pata(entrada, cajaDest ? op.getCajaMayorDestino().getId() : null,
                                bancoDest ? op.getCuentaBancariaDestino().getId() : null));
                break;
            }
            case DEPOSITO_BANCARIO:
                req(op.getCajaMayorOrigen() != null && op.getCuentaBancariaDestino() != null,
                        "Depósito requiere caja origen y cuenta bancaria destino");
                cajaMov(op.getCajaMayorOrigen(), CajaVirtualTipoMovimiento.EGRESO, op.getMontoOrigen(), op.getMonedaOrigen(), saved, usuario);
                bancoLedgerService.registrar(op.getCuentaBancariaDestino().getId(), MovimientoBancarioTipo.ENTRADA_MANUAL,
                        montoDestino(op), OperacionFinancieraDescripcion.de(saved, OperacionFinancieraDescripcion.Lado.DESTINO),
                        OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), saved.getId(), usuario);
                break;
            case RETIRO_BANCARIO:
                req(op.getCuentaBancariaOrigen() != null && op.getCajaMayorDestino() != null,
                        "Retiro bancario requiere cuenta origen y caja destino");
                // Caja ANTES que banco, igual que el depósito. Antes era al revés, y con el
                // cambio de divisa mixto tocando estos mismos recursos ese orden inverso
                // alcanzaba para trabar un retiro contra un cambio simultáneo: los dos locks
                // son SELECT FOR UPDATE, que espera, no falla rápido.
                cajaMov(op.getCajaMayorDestino(), CajaVirtualTipoMovimiento.INGRESO, op.getMontoDestino(), op.getMonedaDestino(), saved, usuario);
                bancoLedgerService.registrar(op.getCuentaBancariaOrigen().getId(), MovimientoBancarioTipo.SALIDA_MANUAL,
                        montoOrigen(op), OperacionFinancieraDescripcion.de(saved, OperacionFinancieraDescripcion.Lado.ORIGEN),
                        OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), saved.getId(), usuario);
                break;
            case TRANSFERENCIA_ENTRE_CAJAS:
                req(op.getCajaMayorOrigen() != null && op.getCajaMayorDestino() != null,
                        "Transferencia entre cajas requiere origen y destino");
                // Orden canónico de lock (id de caja ascendente) para evitar deadlock.
                if (op.getCajaMayorOrigen().getId() <= op.getCajaMayorDestino().getId()) {
                    cajaMov(op.getCajaMayorOrigen(), CajaVirtualTipoMovimiento.TRANSFERENCIA_SALIDA, op.getMontoOrigen(), op.getMonedaOrigen(), saved, usuario);
                    entradaDeTransferencia(op.getCajaMayorDestino(), op.getMontoDestino(), op.getMonedaDestino(), saved, usuario);
                } else {
                    entradaDeTransferencia(op.getCajaMayorDestino(), op.getMontoDestino(), op.getMonedaDestino(), saved, usuario);
                    cajaMov(op.getCajaMayorOrigen(), CajaVirtualTipoMovimiento.TRANSFERENCIA_SALIDA, op.getMontoOrigen(), op.getMonedaOrigen(), saved, usuario);
                }
                break;
            case TRANSFERENCIA_BANCARIA:
                req(op.getCuentaBancariaOrigen() != null && op.getCuentaBancariaDestino() != null,
                        "Transferencia bancaria requiere cuenta origen y destino");
                req(!op.getCuentaBancariaOrigen().getId().equals(op.getCuentaBancariaDestino().getId()),
                        "La cuenta origen y destino no pueden ser la misma");
                // No toca caja mayor. Orden canónico de lock (id de cuenta ascendente) para evitar deadlock.
                Runnable salida = () -> bancoLedgerService.registrar(op.getCuentaBancariaOrigen().getId(), MovimientoBancarioTipo.SALIDA_MANUAL,
                        montoOrigen(op), OperacionFinancieraDescripcion.de(saved, OperacionFinancieraDescripcion.Lado.ORIGEN),
                        OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), saved.getId(), usuario);
                Runnable entrada = () -> bancoLedgerService.registrar(op.getCuentaBancariaDestino().getId(), MovimientoBancarioTipo.ENTRADA_MANUAL,
                        montoDestino(op), OperacionFinancieraDescripcion.de(saved, OperacionFinancieraDescripcion.Lado.DESTINO),
                        OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), saved.getId(), usuario);
                if (op.getCuentaBancariaOrigen().getId() <= op.getCuentaBancariaDestino().getId()) { salida.run(); entrada.run(); }
                else { entrada.run(); salida.run(); }
                break;
            default:
                throw new GraphQLException("Tipo de operación no soportado: " + t);
        }

        aplicarDiferencia(op, saved, usuario);
        return saved;
    }

    /**
     * El rol acotado (TESORERIA CAJA) solo deposita desde su caja a una cuenta habilitada para esa caja, o
     * transfiere entre sus cajas. Se valida entera antes de registrar o revertir nada: lo que mueve un
     * banco sin ACL no puede quedar librado a que falle una pata después de asentada la otra.
     */
    private void exigirPermitidaEnModoAcotado(OperacionFinanciera op) {
        if (!seguridad.operaAcotado()) return;
        TipoOperacionFinanciera t = op.getTipoOperacion();
        if (t == TipoOperacionFinanciera.DEPOSITO_BANCARIO) {
            req(op.getCajaMayorOrigen() != null && op.getCuentaBancariaDestino() != null,
                    "Depósito requiere caja origen y cuenta bancaria destino");
            seguridad.requireEscrituraCaja(op.getCajaMayorOrigen().getId());
            if (!cajaConfiguracionRepository.esCuentaVisibleDeLaCaja(
                    op.getCajaMayorOrigen().getId(), op.getCuentaBancariaDestino().getId())) {
                throw new GraphQLException("No autorizado: esa cuenta bancaria no está habilitada para depósitos"
                        + " desde esta caja. Pedile a tesorería que la habilite.");
            }
            // Lo que sale de la caja es lo que entra al banco, en la moneda de la cuenta.
            exigirMismaMoneda(op.getMonedaOrigen(), op.getCuentaBancariaDestino().getMoneda());
            exigirMismoMonto(op);
        } else if (t == TipoOperacionFinanciera.TRANSFERENCIA_ENTRE_CAJAS) {
            req(op.getCajaMayorOrigen() != null && op.getCajaMayorDestino() != null,
                    "Transferencia entre cajas requiere origen y destino");
            seguridad.requireEscrituraCaja(op.getCajaMayorOrigen().getId());
            // El destino puede ser una caja suya o una que recibe envíos (la caja mayor principal).
            seguridad.requireEnvioACaja(op.getCajaMayorDestino().getId());
            // Lo que sale de una caja es lo que entra a la otra, en la misma moneda.
            if (op.getMonedaDestino() == null) op.setMonedaDestino(op.getMonedaOrigen());
            exigirMismaMoneda(op.getMonedaOrigen(), op.getMonedaDestino());
            exigirMismoMonto(op);
        } else {
            throw new GraphQLException("No autorizado: con tu rol solo podés depositar al banco o transferir"
                    + " entre tus cajas.");
        }
        // La diferencia se imputa como un ajuste de saldo, que no entra en el rol acotado.
        if (pideImputarDiferencia(op)) {
            throw new GraphQLException("No autorizado: registrar una diferencia requiere el rol TESORERIA GESTIONAR.");
        }
    }

    /**
     * Transferencia hacia una caja que el usuario no puede mover: un envío a una caja marcada «recibe
     * envíos». Vale para cualquier rol, y como quien envía no responde por la caja que recibe, tiene que
     * entrar exactamente lo que sale, en la misma moneda. Se valida antes de asentar nada.
     */
    private void exigirEnvioValido(OperacionFinanciera op) {
        if (op.getTipoOperacion() != TipoOperacionFinanciera.TRANSFERENCIA_ENTRE_CAJAS) return;
        if (op.getCajaMayorOrigen() == null || op.getCajaMayorDestino() == null) return;   // lo rechaza registrar
        Long destino = op.getCajaMayorDestino().getId();
        if (seguridad.esProcesoDeSistema() || seguridad.puedeEscribirCaja(destino)) return;
        seguridad.requireEnvioACaja(destino);
        req(!destino.equals(op.getCajaMayorOrigen().getId()), "La caja de origen y la de destino no pueden ser la misma");
        if (op.getMonedaDestino() == null) op.setMonedaDestino(op.getMonedaOrigen());
        exigirMismaMoneda(op.getMonedaOrigen(), op.getMonedaDestino());
        exigirMismoMonto(op);
        // La diferencia se imputa como un ajuste en la caja que recibe: quien no puede moverla no la ajusta.
        if (pideImputarDiferencia(op)) {
            throw new GraphQLException("No autorizado: un envío a una caja que no administrás no lleva diferencia.");
        }
    }

    /**
     * Las cuentas bancarias de un pedido mandan sobre la moneda ({@link #derivarMonedasDeCuentas}). Donde el
     * tipo de operación no las usa no pueden venir: una transferencia entre cajas con una cuenta en otra
     * moneda acreditaría el destino en esa moneda, y un depósito con cuenta de origen sacaría de la caja en
     * la moneda de esa cuenta.
     */
    private void exigirSinCuentasQueNoCorresponden(OperacionFinanciera op) {
        TipoOperacionFinanciera t = op.getTipoOperacion();
        if (t == TipoOperacionFinanciera.TRANSFERENCIA_ENTRE_CAJAS) {
            req(op.getCuentaBancariaOrigen() == null && op.getCuentaBancariaDestino() == null,
                    "Una transferencia entre cajas no lleva cuentas bancarias");
        } else if (t == TipoOperacionFinanciera.DEPOSITO_BANCARIO) {
            req(op.getCuentaBancariaOrigen() == null, "Un depósito no lleva cuenta bancaria de origen");
        } else if (t == TipoOperacionFinanciera.RETIRO_BANCARIO) {
            req(op.getCuentaBancariaDestino() == null, "Un retiro bancario no lleva cuenta bancaria de destino");
        }
    }

    /**
     * El depósito y la transferencia entre cajas asientan el monto de origen de un lado y el de destino del
     * otro. Con GESTIONAR eso lo cuida quien gestiona; en el rol acotado no puede quedar librado al pedido:
     * un destino mayor que el origen crearía plata en el banco o en la otra caja.
     */
    private void exigirMismoMonto(OperacionFinanciera op) {
        req(op.getMontoOrigen() != null && op.getMontoOrigen().signum() > 0, "Monto origen inválido");
        if (op.getMontoDestino() != null && op.getMontoDestino().compareTo(op.getMontoOrigen()) != 0) {
            throw new GraphQLException("No autorizado: el monto de destino tiene que ser igual al de origen.");
        }
        op.setMontoDestino(op.getMontoOrigen());
        if (op.getCotizacion() != null && op.getCotizacion().compareTo(java.math.BigDecimal.ONE) != 0) {
            throw new GraphQLException("No autorizado: esta operación no lleva cotización.");
        }
    }

    /**
     * Cambio de divisa: la cotización queda «menor por 1 mayor» y se guarda qué moneda vale 1 (issue #603).
     *
     * Un desktop que manda {@code cotizacionMonedaId} muestra la cotización en ese formato: lo que muestra tiene que
     * ser lo que se guarda, así que si no cierra con los montos se rechaza (atrapa cualquier inversión). Uno anterior
     * no lo manda y su cotización puede venir en cualquiera de los dos sentidos: no se lo rechaza, se normaliza y el
     * valor recibido queda en {@code cotizacionOriginal} si hubo que cambiarlo.
     */
    void normalizarCotizacion(OperacionFinanciera op) {
        if (op.getTipoOperacion() != TipoOperacionFinanciera.CAMBIO_DIVISA) return;
        CotizacionNormalizada n = CotizacionNormalizada.de(op.getMontoOrigen(), op.getMontoDestino(), op.getCotizacion());
        if (n == null) return;
        com.franco.dev.domain.financiero.Moneda mayor = n.mayorEsOrigen ? op.getMonedaOrigen() : op.getMonedaDestino();
        if (op.getCotizacionMoneda() != null) {
            String nombreMayor = mayor != null ? mayor.getDenominacion() : "la moneda de mayor valor";
            req(mayor != null && mayor.getId().equals(op.getCotizacionMoneda().getId()),
                    "La cotización se expresa por 1 " + nombreMayor + ", la moneda de mayor valor del cambio.");
            req(op.getCotizacion() == null || n.recibidaCoincide,
                    "La cotización " + op.getCotizacion().stripTrailingZeros().toPlainString() + " no cierra con los montos"
                            + " (daría " + n.cotizacion.stripTrailingZeros().toPlainString() + " por 1 " + nombreMayor
                            + "). Revisá si está invertida.");
        } else if (op.getCotizacion() != null && !n.recibidaCoincide) {
            op.setCotizacionOriginal(op.getCotizacion());
        }
        op.setCotizacion(n.cotizacion);
        op.setCotizacionMoneda(mayor);
    }

    private void exigirMismaMoneda(com.franco.dev.domain.financiero.Moneda origen,
                                   com.franco.dev.domain.financiero.Moneda destino) {
        if (origen == null || destino == null || origen.getId() == null || !origen.getId().equals(destino.getId())) {
            throw new GraphQLException("No autorizado: el origen y el destino tienen que ser de la misma moneda.");
        }
    }

    /** Trae una operación financiera por id (para el detalle read-only en caja mayor). */
    @Transactional(readOnly = true)
    public OperacionFinanciera porId(Long id) {
        return id != null ? repository.findById(id).orElse(null) : null;
    }

    /**
     * Anula una operación financiera completa desde la caja mayor: revierte TODAS sus patas
     * (ambas patas de caja de un cambio de divisa / transferencia entre cajas, la pata de caja
     * + la pata bancaria de un depósito/retiro, las dos patas bancarias de una transferencia
     * bancaria, y el AJUSTE de diferencia si lo hubo) de forma atómica. Cada pata se revierte
     * con su contra-movimiento (ledger inmutable). Idempotente por el flag {@code anulado}.
     *
     * El @Transactional estaba sobre porId(): alguien insertó ese método entre este javadoc y
     * su firma y se llevó la anotación puesta. Sin transacción, cada revertir() commiteaba por
     * su cuenta y una falla a mitad de camino —un descubierto al revertir una entrada, por
     * ejemplo— dejaba la operación con una pata movida y el flag `anulado` todavía en false.
     */
    @Transactional
    public OperacionFinanciera anular(Long operacionId, String motivo, Usuario usuario) {
        // Con lock: sin él, dos anulaciones simultáneas leían las dos la operación sin anular (issue #376).
        // El estado se relee después del lock y de la base: lockById devuelve la instancia que ya estuviera
        // cargada en la request, con el anulado de antes de esperar.
        OperacionFinanciera op = repository.lockById(operacionId)
                .orElseThrow(() -> new GraphQLException("Operación financiera no encontrada: " + operacionId));
        // El acceso a las cajas va antes del estado y del límite, igual que en TesoreriaService.revertir.
        // Un envío a una caja receptora lo anula quien puede mover esa caja: revertirlo le saca plata.
        if (op.getTipoOperacion() == TipoOperacionFinanciera.TRANSFERENCIA_ENTRE_CAJAS && op.getCajaMayorDestino() != null
                && !seguridad.esProcesoDeSistema() && !seguridad.puedeEscribirCaja(op.getCajaMayorDestino().getId())) {
            throw new GraphQLException("No autorizado: este envío lo anula quien administra la caja que lo recibió ("
                    + op.getCajaMayorDestino().getNombre() + ").");
        }
        if (op.getCajaMayorOrigen() != null) seguridad.requireEscrituraCaja(op.getCajaMayorOrigen().getId());
        if (op.getCajaMayorDestino() != null) seguridad.requireEscrituraCaja(op.getCajaMayorDestino().getId());
        if (repository.findAnuladoById(operacionId).orElse(Boolean.TRUE.equals(op.getAnulado()))) {
            throw new GraphQLException("La operación financiera #" + operacionId + " ya está anulada");
        }
        exigirPermitidaEnModoAcotado(op);
        // Límite de antigüedad sobre la fecha de la operación, antes de revertir ninguna pata (issue #370).
        tesoreriaService.requireDentroDelLimiteDeAnulacion(op.getCreadoEn(), "La operación financiera #" + operacionId);
        String razon = (motivo != null && !motivo.trim().isEmpty())
                ? motivo : "Anulación operación financiera #" + operacionId;

        // Patas de caja mayor (cambio divisa, transf. entre cajas, pata de caja de depósito/retiro, AJUSTE de diferencia).
        for (MovimientoCajaVirtual m : movimientoCajaVirtualRepository
                .findByOrigenTipoAndOrigenIdAndActivoTrueOrderByCajaVirtualIdAscIdAsc(
                        OrigenMovimientoTipo.OPERACION_FINANCIERA, operacionId)) {
            tesoreriaService.revertir(m, razon, usuario);
        }
        // Patas bancarias (depósito, retiro, transferencia bancaria).
        for (MovimientoBancario m : movimientoBancarioRepository
                .findByOrigenTipoAndOrigenIdAndAnuladoFalseOrderByCuentaBancariaIdAscIdAsc(
                        OrigenMovimientoTipo.OPERACION_FINANCIERA.name(), operacionId)) {
            bancoLedgerService.revertir(m, razon, usuario);
        }

        op.setAnulado(true);
        return repository.save(op);
    }

    /**
     * Imputa la diferencia (sobra/falta) como un AJUSTE etiquetado en la caja mayor de destino
     * (o la de origen si no hay destino). No aplica a TRANSFERENCIA_BANCARIA (no toca caja).
     * Igual que gourmet: no crea un Gasto/Vale real, solo un ajuste de caja rotulado.
     */
    /** true si la operación trae una diferencia que hay que imputar en alguna caja mayor. */
    private boolean pideImputarDiferencia(OperacionFinanciera op) {
        BigDecimal dif = op.getDiferencia();
        if (dif == null || dif.signum() == 0) return false;
        com.franco.dev.domain.financiero.enums.DiferenciaDestinoTipo destino = op.getDiferenciaDestinoTipo();
        return destino != null
                && destino != com.franco.dev.domain.financiero.enums.DiferenciaDestinoTipo.IGNORAR;
    }

    /**
     * La diferencia se imputa como un AJUSTE en una caja mayor, así que si la operación no toca
     * ninguna —una transferencia bancaria, o un cambio de divisa entre dos cuentas— no hay dónde
     * ponerla. Se valida antes de postear: fallar después deja el rollback correcto pero un
     * mensaje que llega cuando el usuario ya cree que grabó.
     *
     * El criterio es "hay caja mayor", no el tipo de operación: desde que el cambio de divisa
     * puede ser banco a banco, atarlo al enum dejaba ese caso afuera del control.
     */
    private void validarDestinoDeDiferencia(OperacionFinanciera op) {
        if (!pideImputarDiferencia(op)) return;
        req(op.getCajaMayorOrigen() != null || op.getCajaMayorDestino() != null,
                "Esta operación no toca ninguna caja mayor: la diferencia no tiene dónde imputarse");
    }

    private void aplicarDiferencia(OperacionFinanciera op, OperacionFinanciera saved, Usuario usuario) {
        if (!pideImputarDiferencia(op)) return;

        CajaVirtual caja = op.getCajaMayorDestino() != null ? op.getCajaMayorDestino() : op.getCajaMayorOrigen();
        Moneda moneda = op.getCajaMayorDestino() != null ? op.getMonedaDestino() : op.getMonedaOrigen();
        BigDecimal dif = op.getDiferencia();
        com.franco.dev.domain.financiero.enums.DiferenciaDestinoTipo destino = op.getDiferenciaDestinoTipo();

        MovimientoCajaVirtual m = new MovimientoCajaVirtual();
        m.setCajaVirtual(caja);
        m.setTipoMovimiento(CajaVirtualTipoMovimiento.AJUSTE);
        m.setCantidad(dif.doubleValue()); // AJUSTE conserva el signo (positivo=sobra, negativo=falta)
        m.setMoneda(moneda);
        m.setUsuario(usuario);
        String rotulo = destino + " POR DIFERENCIA (op #" + saved.getId() + ")"
                + (op.getDiferenciaObservacion() != null ? " - " + op.getDiferenciaObservacion() : "");
        m.setDescripcion(rotulo);
        m.setReferenciaId(saved.getId());
        m.setOrigenTipo(OrigenMovimientoTipo.OPERACION_FINANCIERA);
        m.setOrigenId(saved.getId());
        tesoreriaService.registrar(m);
    }

    /**
     * Una pata del asiento junto con los recursos que va a lockear.
     *
     * Solo uno de los dos ids está seteado: la pata toca una caja mayor o una cuenta bancaria.
     */
    private static final class Pata {
        final Runnable accion;
        final Long cajaId;
        final Long cuentaId;

        Pata(Runnable accion, Long cajaId, Long cuentaId) {
            this.accion = accion;
            this.cajaId = cajaId;
            this.cuentaId = cuentaId;
        }

        /**
         * Clave de ordenamiento: primero todas las cajas (por id), después todas las cuentas
         * (por id). Los ids de caja y de cuenta viven en tablas distintas, así que compararlos
         * entre sí no significa nada — hace falta separarlos por tipo primero.
         */
        long[] clave() {
            return cajaId != null ? new long[]{0, cajaId} : new long[]{1, cuentaId != null ? cuentaId : 0};
        }
    }

    /**
     * Ejecuta las dos patas en orden canónico: cajas antes que bancos, y dentro de cada grupo
     * por id ascendente.
     *
     * Sin un orden único y global, dos operaciones simultáneas que tocan los mismos dos
     * recursos en sentido contrario se traban entre sí. No alcanza con ordenar dentro de una
     * operación: el orden tiene que ser el mismo en todos los flujos que lockean caja y banco.
     */
    private void ejecutarEnOrden(Pata a, Pata b) {
        long[] ka = a.clave(), kb = b.clave();
        boolean primeroA = ka[0] != kb[0] ? ka[0] < kb[0] : ka[1] <= kb[1];
        if (primeroA) { a.accion.run(); b.accion.run(); }
        else { b.accion.run(); a.accion.run(); }
    }

    /**
     * La moneda de una pata bancaria la manda la cuenta, no el formulario.
     *
     * {@code MovimientoBancario} no guarda moneda — la de la cuenta es la única que existe — así
     * que el campo de la operación es exhibición. Derivarlo en vez de validarlo evita rechazar
     * operaciones que hoy funcionan con el campo en null, y hace imposible que quede exhibida
     * una moneda distinta de la real.
     */
    private void derivarMonedasDeCuentas(OperacionFinanciera op) {
        if (op.getCuentaBancariaOrigen() != null && op.getCuentaBancariaOrigen().getMoneda() != null) {
            op.setMonedaOrigen(op.getCuentaBancariaOrigen().getMoneda());
        }
        if (op.getCuentaBancariaDestino() != null && op.getCuentaBancariaDestino().getMoneda() != null) {
            op.setMonedaDestino(op.getCuentaBancariaDestino().getMoneda());
        }
    }

    private BigDecimal montoOrigen(OperacionFinanciera op) {
        req(op.getMontoOrigen() != null && op.getMontoOrigen().signum() > 0, "Monto origen inválido");
        return op.getMontoOrigen();
    }

    private BigDecimal montoDestino(OperacionFinanciera op) {
        req(op.getMontoDestino() != null && op.getMontoDestino().signum() > 0, "Monto destino inválido");
        return op.getMontoDestino();
    }

    private void cajaMov(CajaVirtual caja, CajaVirtualTipoMovimiento tipo, BigDecimal monto, Moneda moneda,
                         OperacionFinanciera op, Usuario usuario) {
        tesoreriaService.registrar(movimientoDe(caja, tipo, monto, moneda, op, usuario));
    }

    /** La entrada de una transferencia entre cajas: acepta una caja que recibe envíos, no solo una propia. */
    private void entradaDeTransferencia(CajaVirtual caja, BigDecimal monto, Moneda moneda,
                                        OperacionFinanciera op, Usuario usuario) {
        tesoreriaService.registrarEntradaDeEnvio(
                movimientoDe(caja, CajaVirtualTipoMovimiento.TRANSFERENCIA_ENTRADA, monto, moneda, op, usuario));
    }

    private MovimientoCajaVirtual movimientoDe(CajaVirtual caja, CajaVirtualTipoMovimiento tipo, BigDecimal monto,
                                               Moneda moneda, OperacionFinanciera op, Usuario usuario) {
        req(monto != null && monto.signum() > 0, "Monto inválido en operación financiera");
        MovimientoCajaVirtual m = new MovimientoCajaVirtual();
        m.setCajaVirtual(caja);
        m.setTipoMovimiento(tipo);
        m.setCantidad(monto.doubleValue());
        m.setMoneda(moneda);
        m.setUsuario(usuario);
        // La pata de caja nombra la otra punta (desk #721). El lado sale del tipo, no de la caja: un cambio de
        // divisa en la misma caja la tiene de origen y de destino.
        boolean esOrigen = tipo == CajaVirtualTipoMovimiento.EGRESO || tipo == CajaVirtualTipoMovimiento.TRANSFERENCIA_SALIDA;
        m.setDescripcion(OperacionFinancieraDescripcion.de(op, esOrigen
                ? OperacionFinancieraDescripcion.Lado.ORIGEN : OperacionFinancieraDescripcion.Lado.DESTINO));
        m.setReferenciaId(op.getId());
        m.setOrigenTipo(OrigenMovimientoTipo.OPERACION_FINANCIERA);
        m.setOrigenId(op.getId());
        return m;
    }
}
