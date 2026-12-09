package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.franco.dev.domain.financiero.Cambio;
import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoBancario;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.MovimientoCliente;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.FuentePago;
import com.franco.dev.domain.financiero.enums.MovimientoBancarioTipo;
import com.franco.dev.domain.financiero.enums.MovimientoClienteTipo;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.operaciones.Pago;
import com.franco.dev.repository.financiero.CambioRepository;
import com.franco.dev.repository.financiero.MovimientoBancarioRepository;
import com.franco.dev.repository.financiero.MovimientoCajaVirtualRepository;
import com.franco.dev.service.financiero.BancoLedgerService;
import com.franco.dev.service.financiero.ClienteCuentaService;
import com.franco.dev.service.financiero.PagoProveedorService;
import com.franco.dev.service.financiero.TesoreriaService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Plata de las deudas entre empresas de la red de convenios (#746 F2b): desembolso del préstamo, pago de la deuda y
 * devolución de un movimiento ya conciliado.
 *
 * <p>Protocolo (mismo patrón que {@link DeudaEmpresaService}): la empresa que <b>manda</b> la plata (emisora) registra
 * su salida y la informa (INFORMADO); la que la <b>recibe</b> (árbitra) es la única que la concilia, la rechaza por
 * diferencia o acepta una anulación. Se asienta plata solo donde alguien la ve: la emisora al mandarla, la árbitra
 * al conciliar. Un movimiento conciliado no se anula: se devuelve con un movimiento nuevo en sentido contrario, y cada
 * lado revierte exactamente lo que registró, una sola vez.</p>
 *
 * <ul>
 *   <li>DESEMBOLSO: emite la acreedora (salida de su caja/banco), concilia la deudora (entrada). No toca CxC ni CxP.</li>
 *   <li>PAGO: emite la deudora (motor de pagos sobre su SolicitudPago), concilia la acreedora (entrada + PAGO en la
 *   cuenta del cliente-empresa).</li>
 *   <li>DEVOLUCION: emite quien recibió un movimiento conciliado; concilia quien lo había mandado.</li>
 * </ul>
 */
@Service
public class DeudaMovimientoService {

    private static final Logger log = LoggerFactory.getLogger(DeudaMovimientoService.class);

    public static final String MOV_INFORMADO = "MOV_INFORMADO";
    public static final String MOV_CONCILIADO = "MOV_CONCILIADO";
    public static final String MOV_DIFERENCIA = "MOV_DIFERENCIA";
    public static final String MOV_ANULACION_PEDIDA = "MOV_ANULACION_PEDIDA";
    public static final String MOV_ANULADO = "MOV_ANULADO";
    public static final Set<String> TIPOS_MENSAJE = new HashSet<>(Arrays.asList(
            MOV_INFORMADO, MOV_CONCILIADO, MOV_DIFERENCIA, MOV_ANULACION_PEDIDA, MOV_ANULADO));

    /** Estados que cuentan para los topes: todo lo que no está anulado. */
    private static final String VIGENTES = "('INFORMADO','CONCILIADO','ANULACION_PENDIENTE','DIFERENCIA')";
    /** Diferencia aceptable al conciliar (comisión o cambio): 1 % del monto, y como mucho ₲ 50.000 equivalentes. */
    static final BigDecimal TOPE_PORCENTAJE = new BigDecimal("0.01");
    static final BigDecimal TOPE_GS = new BigDecimal("50000");

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final DeudaEmpresaService deudas;
    private final CambioRepository cambios;
    private final BancoLedgerService banco;
    private final MovimientoBancarioRepository movBanco;
    private final TesoreriaService tesoreria;
    private final MovimientoCajaVirtualRepository movCaja;
    private final ClienteCuentaService cuentaCliente;
    private final PagoProveedorService pagos;
    private final ConvenioConfig config;
    private final CompensacionReservas reservas;
    private final long horasRespuesta;

    public DeudaMovimientoService(JdbcTemplate jdbc, BandejaSalidaService bandeja, DeudaEmpresaService deudas,
                                  CambioRepository cambios, BancoLedgerService banco, MovimientoBancarioRepository movBanco,
                                  @Lazy TesoreriaService tesoreria, MovimientoCajaVirtualRepository movCaja,
                                  ClienteCuentaService cuentaCliente, @Lazy PagoProveedorService pagos,
                                  ConvenioConfig config, CompensacionReservas reservas,
                                  @Value("${convenio.movimiento.horas-respuesta:72}") long horasRespuesta) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.deudas = deudas;
        this.cambios = cambios;
        this.banco = banco;
        this.movBanco = movBanco;
        this.tesoreria = tesoreria;
        this.movCaja = movCaja;
        this.cuentaCliente = cuentaCliente;
        this.pagos = pagos;
        this.config = config;
        this.reservas = reservas;
        this.horasRespuesta = horasRespuesta;
    }

    /** Dónde sale o entra la plata en ESTA empresa. */
    public static class Plata {
        public FuentePago fuente;          // CAJA_MAYOR o CUENTA_BANCARIA (CHEQUE solo en pagos, por el motor)
        public Long cajaVirtualId;
        public Long cuentaBancariaId;
        public String monedaIso;           // moneda de la caja/cuenta
        public BigDecimal monto;           // en esa moneda
        public BigDecimal cotizacion;      // de esa moneda a la moneda de la deuda (1 si es la misma)
    }

    // ------------------------------------------------------------------ emisora

    /** La acreedora registra la salida del préstamo (solo PRESTAMO: SALDO_INICIAL no mueve plata). */
    @Transactional
    public Map<String, Object> registrarDesembolso(String deudaUuid, String movUuid, Plata plata, Long usuarioId) {
        Map<String, Object> d = deudaAplicada(deudaUuid);
        if (!"PRESTAMO".equals(d.get("tipo")))
            throw new IllegalArgumentException("Solo un préstamo tiene desembolso: un saldo inicial no mueve plata");
        if (!"ACREEDORA".equals(d.get("rol_propio")))
            throw new IllegalArgumentException("El desembolso lo registra la empresa que presta");
        Map<String, Object> previo = existente(movUuid);
        if (previo != null) return previo;
        BigDecimal monto = enMonedaDeuda(plata, d);
        BigDecimal desembolsado = suma(d, "DESEMBOLSO", "EMISOR").subtract(suma(d, "DEVOLUCION", "ARBITRO"));
        if (desembolsado.add(monto).compareTo((BigDecimal) d.get("monto")) > 0)
            throw new IllegalArgumentException("El desembolso supera el préstamo: ya salieron " + desembolsado.toPlainString()
                    + " de " + ((BigDecimal) d.get("monto")).toPlainString());
        String uuid = movUuid != null ? movUuid : UUID.randomUUID().toString();
        Long id = insertar(uuid, d, "DESEMBOLSO", null, "EMISOR", monto, plata, null, usuarioId);
        asentarSalida(id, plata, "Desembolso préstamo convenio · deuda " + deudaUuid, usuarioId);
        informar(d, buscar(uuid));
        return buscar(uuid);
    }

    /**
     * La deudora paga (total o parcial) con el motor de pagos de siempre, en la misma transacción en la que queda el
     * movimiento INFORMADO y el aviso en la bandeja. El monto en moneda de la deuda es la suma de lo que imputan las
     * líneas (montoSolicitud).
     */
    @Transactional
    public Map<String, Object> pagar(String deudaUuid, String movUuid, List<PagoProveedorService.LineaPago> lineas,
                                     com.franco.dev.domain.personas.Usuario usuario) {
        Map<String, Object> d = deudaAplicada(deudaUuid);
        if (!"DEUDORA".equals(d.get("rol_propio")))
            throw new IllegalArgumentException("El pago lo registra la empresa que debe");
        Map<String, Object> previo = existente(movUuid);
        if (previo != null) return previo;
        if (lineas == null || lineas.isEmpty()) throw new IllegalArgumentException("Indicá con qué se paga");
        BigDecimal monto = BigDecimal.ZERO;
        for (PagoProveedorService.LineaPago l : lineas) {
            if (l.getFuente() == FuentePago.AJUSTE) continue;
            monto = monto.add(l.getMontoSolicitud() != null ? l.getMontoSolicitud() : l.getMonto());
        }
        monto = monto.setScale(2, RoundingMode.HALF_UP);
        if (monto.signum() <= 0) throw new IllegalArgumentException("El pago tiene que ser mayor a cero");
        BigDecimal abierto = saldoAbierto(d);
        if (monto.compareTo(abierto) > 0)
            throw new IllegalArgumentException("El pago supera el saldo abierto de la deuda (" + abierto.toPlainString() + ")");
        Long spId = largo(d.get("solicitud_pago_id"));
        Pago pago = pagos.pagarDeudaConvenio(spId, lineas, usuario);
        String uuid = movUuid != null ? movUuid : UUID.randomUUID().toString();
        PagoProveedorService.LineaPago primera = lineas.get(0);
        Plata p = new Plata();
        p.fuente = primera.getFuente();
        p.monto = monto;
        Long id = insertar(uuid, d, "PAGO", null, "EMISOR", monto, p, null, usuario == null ? null : usuario.getId());
        jdbc.update("update convenio.deuda_movimiento set pago_id = ? where id = ?", pago.getId(), id);
        informar(d, buscar(uuid));
        return buscar(uuid);
    }

    /**
     * Quien recibió un movimiento ya conciliado devuelve la plata: sale de su caja/banco y, si era un pago, la deuda
     * vuelve a quedar abierta en su cuenta del cliente-empresa (AJUSTE_POSITIVO). Lo concilia la otra empresa.
     */
    @Transactional
    public Map<String, Object> registrarDevolucion(String movOriginalUuid, String movUuid, Plata plata, String motivo,
                                                   Long usuarioId) {
        Map<String, Object> orig = bloquearMov(movOriginalUuid);
        if (!"ARBITRO".equals(orig.get("lado")) || !"CONCILIADO".equals(orig.get("estado")))
            throw new IllegalArgumentException("Solo se devuelve un movimiento que esta empresa recibió y concilió");
        if ("DEVOLUCION".equals(orig.get("tipo")))
            throw new IllegalArgumentException("Una devolución no se devuelve: registrá un pago o desembolso nuevo");
        Map<String, Object> previo = existente(movUuid);
        if (previo != null) return previo;
        Integer ya = jdbc.queryForObject("select count(*) from convenio.deuda_movimiento where devuelve_id = ? and estado in "
                + VIGENTES, Integer.class, orig.get("id"));
        if (ya != null && ya > 0) throw new IllegalArgumentException("Ese movimiento ya tiene una devolución en curso");
        Map<String, Object> d = deudaLibre(largo(orig.get("deuda_id")));
        BigDecimal monto = (BigDecimal) orig.get("monto");
        String uuid = movUuid != null ? movUuid : UUID.randomUUID().toString();
        Long id = insertar(uuid, d, "DEVOLUCION", largo(orig.get("id")), "EMISOR", monto, plata, motivo, usuarioId);
        asentarSalida(id, plata, "Devolución convenio · mov " + movOriginalUuid, usuarioId);
        if ("PAGO".equals(orig.get("tipo"))) {
            Long movCli = registrarCuentaCliente(d, MovimientoClienteTipo.AJUSTE_POSITIVO, monto,
                    "Devolución de pago convenio · mov " + movOriginalUuid);
            jdbc.update("update convenio.deuda_movimiento set movimiento_cliente_id = ? where id = ?", movCli, id);
        }
        Map<String, Object> m = buscar(uuid);
        Map<String, Object> p = payload(m, d);
        p.put("devuelve", String.valueOf(orig.get("uuid")));
        bandeja.encolar(largo(d.get("empresa_par_id")), MOV_INFORMADO, p);
        return m;
    }

    /** La emisora pide anular un movimiento que la árbitra todavía no concilió; decide la árbitra. */
    @Transactional
    public Map<String, Object> pedirAnulacion(String movUuid, String motivo, Long usuarioId) {
        Map<String, Object> m = bloquearMov(movUuid);
        if (!"EMISOR".equals(m.get("lado")))
            throw new IllegalArgumentException("Lo anula la empresa que mandó la plata; acá se rechaza por diferencia");
        String estado = String.valueOf(m.get("estado"));
        if (!"INFORMADO".equals(estado) && !"DIFERENCIA".equals(estado))
            throw new IllegalArgumentException("Solo se pide anular un movimiento INFORMADO o con DIFERENCIA (está " + estado
                    + "); si ya se concilió, la otra empresa lo devuelve");
        cambiarEstado(m, "ANULACION_PENDIENTE", motivo);
        Map<String, Object> d = deudaLibre(largo(m.get("deuda_id")));
        Map<String, Object> p = payload(m, d);
        if (motivo != null) p.put("motivo", motivo);
        bandeja.encolar(largo(d.get("empresa_par_id")), MOV_ANULACION_PEDIDA, p);
        return buscar(movUuid);
    }

    // ------------------------------------------------------------------ árbitra

    /**
     * La árbitra concilia lo que le llegó, indicando dónde entró y cuánto. Si lo recibido difiere de lo informado,
     * solo se concilia con un motivo y dentro del tope; la diferencia queda como su propio movimiento de caja/banco
     * (origen CONVENIO), así la cuenta cierra con lo que de verdad entró y la deuda baja por lo informado, igual que
     * en la emisora. Fuera del tope, se rechaza y la emisora anula y vuelve a mandar.
     */
    @Transactional
    public Map<String, Object> conciliar(String movUuid, Plata plata, String motivoDiferencia, Long usuarioId) {
        Map<String, Object> m = bloquearMov(movUuid);
        if (!"ARBITRO".equals(m.get("lado"))) throw new IllegalArgumentException("Lo concilia la empresa que recibe la plata");
        if (!"INFORMADO".equals(m.get("estado")))
            throw new IllegalArgumentException("Solo se concilia un movimiento INFORMADO (está " + m.get("estado") + ")");
        Map<String, Object> d = deudaLibre(largo(m.get("deuda_id")));
        BigDecimal informado = (BigDecimal) m.get("monto");
        BigDecimal recibido = enMonedaDeuda(plata, d);
        BigDecimal diferencia = informado.subtract(recibido);
        BigDecimal redondeo = "PYG".equalsIgnoreCase(String.valueOf(d.get("moneda_iso"))) ? BigDecimal.ONE : new BigDecimal("0.01");
        boolean hayDiferencia = diferencia.abs().compareTo(redondeo) > 0;
        if (hayDiferencia) {
            if (motivoDiferencia == null)
                throw new IllegalArgumentException("Entró " + recibido.toPlainString() + " y se informó " + informado.toPlainString()
                        + ": indicá el motivo (comisión bancaria o diferencia de cambio) o rechazalo");
            if (!"COMISION_BANCARIA".equals(motivoDiferencia) && !"DIFERENCIA_CAMBIO".equals(motivoDiferencia))
                throw new IllegalArgumentException("Motivo de diferencia no válido: " + motivoDiferencia);
            BigDecimal tope = tope(informado, d);
            if (diferencia.abs().compareTo(tope) > 0)
                throw new IllegalArgumentException("La diferencia (" + diferencia.abs().toPlainString() + ") supera el tope ("
                        + tope.toPlainString() + "): rechazalo para que la otra empresa lo anule y lo vuelva a mandar");
        }
        // Lo informado entra completo y la diferencia sale (o entra) aparte, con su motivo.
        Plata entrada = copia(plata);
        // Sin diferencia entra exactamente lo que se indicó (sin ida y vuelta por la cotización); con diferencia,
        // lo informado convertido y la diferencia aparte.
        entrada.monto = hayDiferencia ? convertir(informado, plata) : plata.monto;
        asentarEntrada(largo(m.get("id")), entrada, "Convenio " + m.get("tipo") + " · deuda " + d.get("uuid"), usuarioId);
        if (hayDiferencia) {
            Plata dif = copia(plata);
            dif.monto = convertir(diferencia.abs(), plata);
            asentarAjuste(largo(m.get("id")), dif, diferencia.signum() > 0,
                    ("COMISION_BANCARIA".equals(motivoDiferencia) ? "Comisión bancaria" : "Diferencia de cambio")
                            + " convenio · mov " + movUuid, usuarioId);
            jdbc.update("update convenio.deuda_movimiento set diferencia = ?, motivo_diferencia = ? where id = ?",
                    diferencia, motivoDiferencia, m.get("id"));
        }
        jdbc.update("update convenio.deuda_movimiento set moneda_entrada_iso = ?, monto_entrada = ?, cotizacion_entrada = ?,"
                        + " fuente = ? where id = ?", plata.monedaIso, plata.monto, plata.cotizacion,
                plata.fuente == null ? null : plata.fuente.name(), m.get("id"));
        if ("PAGO".equals(m.get("tipo"))) {
            Long movCli = registrarCuentaCliente(d, MovimientoClienteTipo.PAGO, informado,
                    "Pago convenio · mov " + movUuid);
            jdbc.update("update convenio.deuda_movimiento set movimiento_cliente_id = ? where id = ?", movCli, m.get("id"));
        } else if ("DEVOLUCION".equals(m.get("tipo"))) {
            reabrirPorDevolucion(m, d);
        }
        cambiarEstado(m, "CONCILIADO", hayDiferencia ? motivoDiferencia + " " + diferencia.toPlainString() : null);
        bandeja.encolar(largo(d.get("empresa_par_id")), MOV_CONCILIADO, payload(m, d));
        return buscar(movUuid);
    }

    /** La árbitra no lo concilia (no entró, o entró otro monto fuera del tope): la emisora lo anula y lo rehace. */
    @Transactional
    public Map<String, Object> rechazar(String movUuid, String motivo, Long usuarioId) {
        Map<String, Object> m = bloquearMov(movUuid);
        if (!"ARBITRO".equals(m.get("lado")) || !"INFORMADO".equals(m.get("estado")))
            throw new IllegalArgumentException("Solo se rechaza un movimiento recibido e INFORMADO");
        if (motivo == null || motivo.trim().isEmpty()) throw new IllegalArgumentException("Indicá el motivo del rechazo");
        cambiarEstado(m, "DIFERENCIA", motivo);
        Map<String, Object> d = deudaLibre(largo(m.get("deuda_id")));
        Map<String, Object> p = payload(m, d);
        p.put("motivo", motivo);
        bandeja.encolar(largo(d.get("empresa_par_id")), MOV_DIFERENCIA, p);
        return buscar(movUuid);
    }

    // ------------------------------------------------------------------ recepción

    public void recibir(Long empresaParId, UUID mensajeUuid, String tipo, JsonNode p) {
        String uuid = texto(p, "uuid");
        if (uuid == null) throw new ConvenioErrorPermanente("Falta el uuid del movimiento");
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_movimiento where uuid = cast(? as uuid) for update", uuid);
        Map<String, Object> m = l.isEmpty() ? null : new HashMap<>(l.get(0));
        if (MOV_INFORMADO.equals(tipo)) {
            recibirInformado(empresaParId, p, m);
            return;
        }
        if (m == null) throw new IllegalStateException("Todavía no tengo el movimiento " + uuid + "; reintentar");
        Map<String, Object> d = deudaPorId(largo(m.get("deuda_id")));
        if (!empresaParId.equals(largo(d.get("empresa_par_id"))))
            throw new ConvenioErrorPermanente("El movimiento " + uuid + " no es de esta empresa");
        String estado = String.valueOf(m.get("estado"));
        switch (tipo) {
            case MOV_CONCILIADO: // en la emisora
                if ("INFORMADO".equals(estado) || "ANULACION_PENDIENTE".equals(estado) || "DIFERENCIA".equals(estado))
                    cambiarEstado(m, "CONCILIADO", "ANULACION_PENDIENTE".equals(estado)
                            ? "anulación rechazada: la otra empresa ya lo había conciliado" : "conciliado por la otra empresa");
                return;
            case MOV_DIFERENCIA: // en la emisora
                if ("INFORMADO".equals(estado)) cambiarEstado(m, "DIFERENCIA", texto(p, "motivo"));
                return;
            case MOV_ANULACION_PEDIDA: // en la árbitra
                if ("INFORMADO".equals(estado) || "DIFERENCIA".equals(estado)) {
                    cambiarEstado(m, "ANULADO", texto(p, "motivo"));
                    bandeja.encolar(empresaParId, MOV_ANULADO, payload(m, d));
                } else if ("CONCILIADO".equals(estado)) {
                    bandeja.encolar(empresaParId, MOV_CONCILIADO, payload(m, d));
                } else if ("ANULADO".equals(estado)) {
                    bandeja.encolar(empresaParId, MOV_ANULADO, payload(m, d));
                }
                return;
            case MOV_ANULADO: // en la emisora: recién ahora revierte su plata
                if ("ANULACION_PENDIENTE".equals(estado)) {
                    revertirEmisor(m, d);
                    cambiarEstado(m, "ANULADO", "la otra empresa confirmó la anulación");
                }
                return;
            default:
                throw new ConvenioErrorPermanente("Tipo de envío no soportado: " + tipo);
        }
    }

    private void recibirInformado(Long empresaParId, JsonNode p, Map<String, Object> existente) {
        String uuid = texto(p, "uuid");
        String hash = texto(p, "hash");
        if (existente != null) {
            if (!String.valueOf(existente.get("hash_sha256")).trim().equals(hash))
                throw new ConvenioErrorPermanente("Ya existe el movimiento " + uuid + " con otros datos");
            return;
        }
        List<Map<String, Object>> dl = jdbc.queryForList("select * from convenio.deuda_empresa where uuid = cast(? as uuid)",
                texto(p, "deuda"));
        if (dl.isEmpty()) throw new IllegalStateException("Todavía no tengo la deuda " + texto(p, "deuda") + "; reintentar");
        Map<String, Object> d = dl.get(0);
        if (!empresaParId.equals(largo(d.get("empresa_par_id"))))
            throw new ConvenioErrorPermanente("La deuda " + d.get("uuid") + " no es de esta empresa");
        String tipo = texto(p, "tipo");
        BigDecimal monto = new BigDecimal(texto(p, "monto"));
        Long devuelve = null;
        if ("DEVOLUCION".equals(tipo)) {
            Map<String, Object> orig = jdbc.queryForList("select id, lado, estado from convenio.deuda_movimiento where uuid = cast(? as uuid)",
                    texto(p, "devuelve")).stream().findFirst()
                    .orElseThrow(() -> new ConvenioErrorPermanente("No existe el movimiento que se devuelve"));
            if (!"EMISOR".equals(orig.get("lado")) || !"CONCILIADO".equals(orig.get("estado")))
                throw new ConvenioErrorPermanente("Solo se devuelve un movimiento conciliado que mandó esta empresa");
            devuelve = largo(orig.get("id"));
        } else if (!("DESEMBOLSO".equals(tipo) && "DEUDORA".equals(d.get("rol_propio")))
                && !("PAGO".equals(tipo) && "ACREEDORA".equals(d.get("rol_propio")))) {
            throw new ConvenioErrorPermanente("Un " + tipo + " no corresponde a esta deuda");
        }
        String calculado = hash(uuid, String.valueOf(d.get("uuid")), tipo, monto, texto(p, "devuelve"));
        if (!calculado.equals(hash)) throw new ConvenioErrorPermanente("El hash del movimiento no coincide");
        jdbc.update("insert into convenio.deuda_movimiento (uuid, deuda_id, tipo, devuelve_id, lado, monto, moneda_salida_iso,"
                        + " monto_salida, estado, hash_sha256, vence_en) values (cast(? as uuid),?,?,?,'ARBITRO',?,?,?,'INFORMADO',?,?)",
                uuid, d.get("id"), tipo, devuelve, monto, texto(p, "monedaSalida"),
                texto(p, "montoSalida") == null ? null : new BigDecimal(texto(p, "montoSalida")), hash,
                LocalDateTime.now().plusHours(horasRespuesta));
    }

    // ------------------------------------------------------------------ vencimientos

    /**
     * Movimientos esperando a la otra empresa más de lo acordado: se reenvía el aviso (por si se perdió) y se deja
     * una alerta en el log (CONVENIO_MOV_VENCIDO) una vez por movimiento. Lo llama el scheduler de la bandeja.
     */
    @Transactional
    public int avisarVencidos() {
        if (!config.habilitada()) return 0;
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_movimiento where estado in"
                + " ('INFORMADO','ANULACION_PENDIENTE') and vence_en < now() and avisado_en is null for update skip locked");
        for (Map<String, Object> m : l) {
            Map<String, Object> d = deudaPorId(largo(m.get("deuda_id")));
            log.warn("CONVENIO_MOV_VENCIDO movimiento {} {} de la deuda {} sigue {} desde {}", m.get("uuid"), m.get("tipo"),
                    d.get("uuid"), m.get("estado"), m.get("creado_en"));
            if ("EMISOR".equals(m.get("lado"))) {
                Map<String, Object> p = payload(m, d);
                if (m.get("devuelve_id") != null) p.put("devuelve", jdbc.queryForObject(
                        "select cast(uuid as text) from convenio.deuda_movimiento where id = ?", String.class, m.get("devuelve_id")));
                bandeja.encolar(largo(d.get("empresa_par_id")),
                        "ANULACION_PENDIENTE".equals(m.get("estado")) ? MOV_ANULACION_PEDIDA : MOV_INFORMADO, p);
            }
            jdbc.update("update convenio.deuda_movimiento set avisado_en = now() where id = ?", m.get("id"));
        }
        return l.size();
    }

    // ------------------------------------------------------------------ consultas

    public List<Map<String, Object>> listar(String deudaUuid) {
        return jdbc.queryForList("select cast(m.uuid as text) as uuid, m.tipo, m.lado, m.estado, m.monto, m.diferencia,"
                + " m.motivo_diferencia, m.fuente, m.moneda_salida_iso, m.monto_salida, m.moneda_entrada_iso, m.monto_entrada,"
                + " m.vence_en, m.detalle, m.creado_en, m.actualizado_en from convenio.deuda_movimiento m"
                + " join convenio.deuda_empresa d on d.id = m.deuda_id where d.uuid = cast(? as uuid) order by m.id", deudaUuid);
    }

    /** Saldo abierto de la deuda en su moneda: monto - pagos vigentes + devoluciones de pagos conciliadas. */
    BigDecimal saldoAbierto(Map<String, Object> d) {
        BigDecimal pagado = jdbc.queryForObject("select coalesce(sum(monto), 0) from convenio.deuda_movimiento where deuda_id = ?"
                + " and tipo = 'PAGO' and estado in " + VIGENTES, BigDecimal.class, d.get("id"));
        BigDecimal devuelto = jdbc.queryForObject("select coalesce(sum(v.monto), 0) from convenio.deuda_movimiento v"
                + " join convenio.deuda_movimiento o on o.id = v.devuelve_id where v.deuda_id = ? and o.tipo = 'PAGO'"
                + " and v.estado = 'CONCILIADO'", BigDecimal.class, d.get("id"));
        // Lo compensado con la otra empresa en esta base (#746 F2c) también baja el saldo.
        return ((BigDecimal) d.get("monto")).subtract(pagado).add(devuelto).subtract(reservas.compensado(largo(d.get("id"))));
    }

    /** Hay algo sin resolver con la otra empresa (para pasar la deuda a manual). */
    boolean tieneMovimientosAbiertos(Long deudaId) {
        Integer n = jdbc.queryForObject("select count(*) from convenio.deuda_movimiento where deuda_id = ? and estado in"
                + " ('INFORMADO','ANULACION_PENDIENTE','DIFERENCIA')", Integer.class, deudaId);
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ plata local

    private void asentarSalida(Long movId, Plata p, String desc, Long usuarioId) {
        exigirPlata(p);
        if (p.fuente == FuentePago.CUENTA_BANCARIA) {
            MovimientoBancario b = banco.registrar(p.cuentaBancariaId, MovimientoBancarioTipo.SALIDA_MANUAL, p.monto, desc,
                    OrigenMovimientoTipo.CONVENIO.name(), movId, null);
            jdbc.update("update convenio.deuda_movimiento set movimiento_banco_id = ? where id = ?", b.getId(), movId);
        } else {
            MovimientoCajaVirtual c = tesoreria.registrar(movimientoCaja(p, CajaVirtualTipoMovimiento.EGRESO, p.monto, desc, movId));
            jdbc.update("update convenio.deuda_movimiento set movimiento_caja_id = ? where id = ?", c.getId(), movId);
        }
    }

    private void asentarEntrada(Long movId, Plata p, String desc, Long usuarioId) {
        exigirPlata(p);
        if (p.fuente == FuentePago.CUENTA_BANCARIA) {
            MovimientoBancario b = banco.registrar(p.cuentaBancariaId, MovimientoBancarioTipo.ENTRADA_MANUAL, p.monto, desc,
                    OrigenMovimientoTipo.CONVENIO.name(), movId, null);
            jdbc.update("update convenio.deuda_movimiento set movimiento_banco_id = ? where id = ?", b.getId(), movId);
        } else {
            MovimientoCajaVirtual c = tesoreria.registrar(movimientoCaja(p, CajaVirtualTipoMovimiento.INGRESO, p.monto, desc, movId));
            jdbc.update("update convenio.deuda_movimiento set movimiento_caja_id = ? where id = ?", c.getId(), movId);
        }
    }

    /** La diferencia aceptada: sale si entró menos que lo informado, entra si entró más. */
    private void asentarAjuste(Long movId, Plata p, boolean sale, String desc, Long usuarioId) {
        if (p.fuente == FuentePago.CUENTA_BANCARIA) {
            banco.registrar(p.cuentaBancariaId, sale ? MovimientoBancarioTipo.SALIDA_MANUAL : MovimientoBancarioTipo.ENTRADA_MANUAL,
                    p.monto, desc, OrigenMovimientoTipo.CONVENIO.name(), movId, null);
        } else {
            tesoreria.registrar(movimientoCaja(p, sale ? CajaVirtualTipoMovimiento.EGRESO : CajaVirtualTipoMovimiento.INGRESO,
                    p.monto, desc, movId));
        }
    }

    /** La emisora deshace lo suyo cuando la árbitra confirmó la anulación. */
    private void revertirEmisor(Map<String, Object> m, Map<String, Object> d) {
        String motivo = "Anulación acordada con la otra empresa · mov " + m.get("uuid");
        if (m.get("pago_id") != null) {
            pagos.anularPagoConvenio(largo(m.get("pago_id")), motivo);
        }
        if (m.get("movimiento_banco_id") != null) {
            banco.revertir(movBanco.findById(largo(m.get("movimiento_banco_id"))).orElseThrow(
                    () -> new IllegalStateException("No encuentro el movimiento bancario del convenio")), motivo, null);
        }
        if (m.get("movimiento_caja_id") != null) {
            tesoreria.revertir(movCaja.findById(largo(m.get("movimiento_caja_id"))).orElseThrow(
                    () -> new IllegalStateException("No encuentro el movimiento de caja del convenio")), motivo, null);
        }
        if (m.get("movimiento_cliente_id") != null) {
            // Devolución de un pago anulada antes de conciliar: la deuda vuelve a quedar como estaba.
            registrarCuentaCliente(d, MovimientoClienteTipo.AJUSTE_NEGATIVO, (BigDecimal) m.get("monto"), motivo);
        }
    }

    /** La deudora concilia la devolución de un pago suyo: la solicitud vuelve a tener ese saldo pendiente. */
    private void reabrirPorDevolucion(Map<String, Object> m, Map<String, Object> d) {
        Map<String, Object> orig = jdbc.queryForMap("select tipo from convenio.deuda_movimiento where id = ?", m.get("devuelve_id"));
        if (!"PAGO".equals(orig.get("tipo")) || d.get("solicitud_pago_id") == null) return;
        jdbc.update("update operaciones.solicitud_pago set monto_pagado = greatest(coalesce(monto_pagado, 0) - ?, 0),"
                        + " estado = cast(case when coalesce(monto_pagado, 0) - ? <= 0 then 'PENDIENTE' else 'PARCIAL' end"
                        + " as operaciones.solicitud_pago_estado) where id = ?",
                m.get("monto"), m.get("monto"), d.get("solicitud_pago_id"));
    }

    private Long registrarCuentaCliente(Map<String, Object> d, MovimientoClienteTipo tipo, BigDecimal montoDeuda, String desc) {
        Long clienteId = jdbc.queryForObject("select cliente_id from convenio.empresa_par where id = ?", Long.class,
                d.get("empresa_par_id"));
        if (clienteId == null) throw new IllegalStateException("Falta el cliente de la empresa par");
        // Misma cotización con la que se cargó la deuda: un pago total la deja en cero en guaraníes.
        BigDecimal cot = d.get("cotizacion_aplicada") != null ? (BigDecimal) d.get("cotizacion_aplicada") : BigDecimal.ONE;
        BigDecimal gs = montoDeuda.multiply(cot).setScale(0, RoundingMode.HALF_UP);
        MovimientoCliente plantilla = new MovimientoCliente();
        plantilla.setDescripcion(desc.length() > 250 ? desc.substring(0, 250) : desc);
        plantilla.setCotizacion(cot);
        return cuentaCliente.registrar(clienteId, tipo, gs, plantilla, null).getId();
    }

    private MovimientoCajaVirtual movimientoCaja(Plata p, CajaVirtualTipoMovimiento tipo, BigDecimal monto, String desc, Long movId) {
        MovimientoCajaVirtual mov = new MovimientoCajaVirtual();
        CajaVirtual caja = new CajaVirtual();
        caja.setId(p.cajaVirtualId);
        mov.setCajaVirtual(caja);
        mov.setTipoMovimiento(tipo);
        mov.setCantidad(monto.doubleValue());
        mov.setMoneda(deudas.resolverMoneda(p.monedaIso));
        mov.setDescripcion(desc);
        mov.setOrigenTipo(OrigenMovimientoTipo.CONVENIO);
        mov.setOrigenId(movId);
        return mov;
    }

    private static void exigirPlata(Plata p) {
        if (p == null || p.fuente == null || p.monto == null || p.monto.signum() <= 0)
            throw new IllegalArgumentException("Indicá de dónde sale o adónde entra la plata y el monto");
        if (p.fuente == FuentePago.CUENTA_BANCARIA && p.cuentaBancariaId == null)
            throw new IllegalArgumentException("Falta la cuenta bancaria");
        if (p.fuente == FuentePago.CAJA_MAYOR && p.cajaVirtualId == null) throw new IllegalArgumentException("Falta la caja");
        if (p.fuente != FuentePago.CUENTA_BANCARIA && p.fuente != FuentePago.CAJA_MAYOR)
            throw new IllegalArgumentException("Por acá la plata entra o sale por caja mayor o cuenta bancaria");
    }

    // ------------------------------------------------------------------ montos

    /** Lo que vale la plata indicada en la moneda de la deuda. */
    private BigDecimal enMonedaDeuda(Plata p, Map<String, Object> d) {
        exigirPlata(p);
        String isoDeuda = String.valueOf(d.get("moneda_iso"));
        boolean misma = p.monedaIso == null || p.monedaIso.equalsIgnoreCase(isoDeuda);
        if (!misma && (p.cotizacion == null || p.cotizacion.signum() <= 0))
            throw new IllegalArgumentException("Falta la cotización de " + p.monedaIso + " a " + isoDeuda);
        BigDecimal v = misma ? p.monto : p.monto.multiply(p.cotizacion);
        return v.setScale("PYG".equalsIgnoreCase(isoDeuda) ? 0 : 2, RoundingMode.HALF_UP);
    }

    /** De la moneda de la deuda a la de la caja/cuenta (inversa de enMonedaDeuda). */
    private static BigDecimal convertir(BigDecimal enDeuda, Plata p) {
        if (p.cotizacion == null || p.cotizacion.signum() <= 0 || p.cotizacion.compareTo(BigDecimal.ONE) == 0) return enDeuda;
        return enDeuda.divide(p.cotizacion, "PYG".equalsIgnoreCase(p.monedaIso) ? 0 : 2, RoundingMode.HALF_UP);
    }

    /** Tope de diferencia en la moneda de la deuda: 1 % del monto y como mucho ₲ 50.000 equivalentes. */
    BigDecimal tope(BigDecimal monto, Map<String, Object> d) {
        BigDecimal porc = monto.multiply(TOPE_PORCENTAJE);
        String iso = String.valueOf(d.get("moneda_iso"));
        BigDecimal maximo = TOPE_GS;
        if (!"PYG".equalsIgnoreCase(iso)) {
            Moneda mo = deudas.resolverMoneda(iso);
            Cambio c = mo == null ? null : cambios.findVigenteDelComercio(mo.getId(), LocalDateTime.now());
            // Sin cotización no se puede expresar el tope fijo: vale solo el porcentaje.
            if (c == null || c.getValorEnGs() == null || c.getValorEnGs() <= 0) return porc.setScale(2, RoundingMode.DOWN);
            maximo = TOPE_GS.divide(BigDecimal.valueOf(c.getValorEnGs()), 2, RoundingMode.DOWN);
        }
        return porc.min(maximo).setScale("PYG".equalsIgnoreCase(iso) ? 0 : 2, RoundingMode.DOWN);
    }

    private BigDecimal suma(Map<String, Object> d, String tipo, String lado) {
        return jdbc.queryForObject("select coalesce(sum(monto), 0) from convenio.deuda_movimiento where deuda_id = ? and tipo = ?"
                + " and lado = ? and estado in " + VIGENTES, BigDecimal.class, d.get("id"), tipo, lado);
    }

    // ------------------------------------------------------------------ auxiliares

    private Map<String, Object> deudaAplicada(String deudaUuid) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_empresa where uuid = cast(? as uuid) for update",
                deudaUuid);
        if (l.isEmpty()) throw new IllegalArgumentException("No existe la deuda " + deudaUuid);
        Map<String, Object> d = l.get(0);
        if (!"APLICADO".equals(d.get("estado")))
            throw new IllegalArgumentException("La deuda tiene que estar APLICADO para mover plata (está " + d.get("estado") + ")");
        if (d.get("manual_desde") != null)
            throw new IllegalArgumentException("La deuda se pasó al flujo manual: se gestiona por las pantallas comunes");
        reservas.exigirLibre(largo(d.get("id")));
        return d;
    }

    /** La deuda bloqueada, solo si no está en una compensación en curso (#746 F2c). */
    private Map<String, Object> deudaLibre(Long id) {
        Map<String, Object> d = jdbc.queryForMap("select * from convenio.deuda_empresa where id = ? for update", id);
        reservas.exigirLibre(id);
        return d;
    }

    private Map<String, Object> deudaPorId(Long id) {
        return jdbc.queryForMap("select * from convenio.deuda_empresa where id = ?", id);
    }

    private Map<String, Object> existente(String movUuid) {
        if (movUuid == null) return null;
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_movimiento where uuid = cast(? as uuid)", movUuid);
        return l.isEmpty() ? null : buscar(movUuid);
    }

    private Long insertar(String uuid, Map<String, Object> d, String tipo, Long devuelveId, String lado, BigDecimal monto,
                          Plata p, String detalle, Long usuarioId) {
        String devuelve = devuelveId == null ? null
                : jdbc.queryForObject("select cast(uuid as text) from convenio.deuda_movimiento where id = ?", String.class, devuelveId);
        return jdbc.queryForObject("insert into convenio.deuda_movimiento (uuid, deuda_id, tipo, devuelve_id, lado, monto,"
                        + " moneda_salida_iso, monto_salida, cotizacion_salida, fuente, estado, hash_sha256, vence_en, detalle, usuario_id)"
                        + " values (cast(? as uuid),?,?,?,?,?,?,?,?,?,'INFORMADO',?,?,?,?) returning id", Long.class,
                uuid, d.get("id"), tipo, devuelveId, lado, monto, p.monedaIso, p.monto, p.cotizacion,
                p.fuente == null ? null : p.fuente.name(), hash(uuid, String.valueOf(d.get("uuid")), tipo, monto, devuelve),
                LocalDateTime.now().plusHours(horasRespuesta), detalle, usuarioId);
    }

    private void informar(Map<String, Object> d, Map<String, Object> m) {
        bandeja.encolar(largo(d.get("empresa_par_id")), MOV_INFORMADO, payload(m, d));
    }

    private Map<String, Object> payload(Map<String, Object> m, Map<String, Object> d) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", String.valueOf(m.get("uuid")));
        p.put("deuda", String.valueOf(d.get("uuid")));
        p.put("tipo", String.valueOf(m.get("tipo")));
        p.put("monto", ((BigDecimal) m.get("monto")).toPlainString());
        p.put("hash", String.valueOf(m.get("hash_sha256")).trim());
        if (m.get("moneda_salida_iso") != null) p.put("monedaSalida", String.valueOf(m.get("moneda_salida_iso")));
        if (m.get("monto_salida") != null) p.put("montoSalida", ((BigDecimal) m.get("monto_salida")).toPlainString());
        return p;
    }

    /** Hash canónico del movimiento: las dos copias tienen que coincidir. */
    static String hash(String uuid, String deudaUuid, String tipo, BigDecimal monto, String devuelve) {
        String canon = uuid.toLowerCase() + "|" + deudaUuid.toLowerCase() + "|" + tipo + "|"
                + monto.setScale(2, RoundingMode.UNNECESSARY).toPlainString() + "|" + (devuelve == null ? "" : devuelve.toLowerCase());
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(canon.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> bloquearMov(String uuid) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_movimiento where uuid = cast(? as uuid) for update", uuid);
        if (l.isEmpty()) throw new IllegalArgumentException("No existe el movimiento " + uuid);
        return new HashMap<>(l.get(0));
    }

    public Map<String, Object> buscar(String uuid) {
        return jdbc.queryForMap("select * from convenio.deuda_movimiento where uuid = cast(? as uuid)", uuid);
    }

    private void cambiarEstado(Map<String, Object> m, String nuevo, String detalle) {
        jdbc.update("update convenio.deuda_movimiento set estado = ?, detalle = coalesce(?, detalle), version = version + 1,"
                + " actualizado_en = now() where id = ?", nuevo, detalle == null ? null : detalle.substring(0, Math.min(500, detalle.length())),
                m.get("id"));
        log.info("CONVENIO_MOV {} {} {} -> {}", m.get("uuid"), m.get("tipo"), m.get("estado"), nuevo);
        m.put("estado", nuevo);
    }

    private static Plata copia(Plata p) {
        Plata c = new Plata();
        c.fuente = p.fuente;
        c.cajaVirtualId = p.cajaVirtualId;
        c.cuentaBancariaId = p.cuentaBancariaId;
        c.monedaIso = p.monedaIso;
        c.monto = p.monto;
        c.cotizacion = p.cotizacion;
        return c;
    }

    private static String texto(JsonNode p, String campo) {
        return p != null && p.hasNonNull(campo) ? p.get(campo).asText() : null;
    }

    private static Long largo(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }
}
