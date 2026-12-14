package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.franco.dev.domain.financiero.Cambio;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoCliente;
import com.franco.dev.domain.financiero.enums.MovimientoClienteTipo;
import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.enums.TipoSolicitudPago;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.repository.financiero.CambioRepository;
import com.franco.dev.repository.financiero.MonedaRepository;
import com.franco.dev.repository.personas.ProveedorRepository;
import com.franco.dev.service.financiero.ClienteCuentaService;
import com.franco.dev.service.operaciones.SolicitudPagoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Deudas entre empresas de la red de convenios (#746, F2a). Cada empresa guarda su copia con el mismo uuid.
 *
 * Protocolo: una empresa propone (PROPUESTO) y la otra, la «árbitra», es la única que confirma o rechaza. La
 * proponente no anula por su cuenta: pide la anulación (ANULACION_PENDIENTE) y la árbitra responde ANULADA si todavía
 * no había confirmado, o reenvía CONFIRMADA si ya lo hizo. Así las dos copias terminan siempre en el mismo estado.
 * Al confirmar, cada lado aplica en su sistema en una sola transacción: la acreedora un CARGO en la cuenta del
 * cliente-empresa, la deudora una SolicitudPago PRESTAMO/CONVENIO en borrador (no pagable hasta F2b).
 */
@Service
public class DeudaEmpresaService {

    private static final Logger log = LoggerFactory.getLogger(DeudaEmpresaService.class);

    public static final String DEUDA_PROPUESTA = "DEUDA_PROPUESTA";
    public static final String DEUDA_CONFIRMADA = "DEUDA_CONFIRMADA";
    public static final String DEUDA_RECHAZADA = "DEUDA_RECHAZADA";
    public static final String DEUDA_ANULACION_PEDIDA = "DEUDA_ANULACION_PEDIDA";
    public static final String DEUDA_ANULADA = "DEUDA_ANULADA";
    /** La proponente con una deuda en DESCUADRE le pide a la árbitra que revierta lo que aplicó (#746 F2b). */
    public static final String DEUDA_REVERSION_PEDIDA = "DEUDA_REVERSION_PEDIDA";
    public static final Set<String> TIPOS_MENSAJE = new HashSet<>(Arrays.asList(
            DEUDA_PROPUESTA, DEUDA_CONFIRMADA, DEUDA_RECHAZADA, DEUDA_ANULACION_PEDIDA, DEUDA_ANULADA,
            DEUDA_REVERSION_PEDIDA));

    private static final Set<String> TIPOS = new HashSet<>(Arrays.asList("SALDO_INICIAL", "PRESTAMO"));

    private final JdbcTemplate jdbc;
    private final BandejaSalidaService bandeja;
    private final MonedaRepository monedas;
    private final CambioRepository cambios;
    private final ProveedorRepository proveedores;
    private final ClienteCuentaService cuentaCliente;
    private final SolicitudPagoService solicitudes;
    private final CompensacionReservas reservas;
    private final String rucPropio;

    public DeudaEmpresaService(JdbcTemplate jdbc, BandejaSalidaService bandeja, MonedaRepository monedas,
                               CambioRepository cambios, ProveedorRepository proveedores,
                               ClienteCuentaService cuentaCliente, SolicitudPagoService solicitudes,
                               CompensacionReservas reservas, @Value("${convenio.propio.ruc:}") String rucPropio) {
        this.jdbc = jdbc;
        this.bandeja = bandeja;
        this.monedas = monedas;
        this.cambios = cambios;
        this.proveedores = proveedores;
        this.cuentaCliente = cuentaCliente;
        this.solicitudes = solicitudes;
        this.reservas = reservas;
        this.rucPropio = rucPropio;
    }

    // ------------------------------------------------------------------ operaciones locales (administración)

    @Transactional
    public String proponer(Long empresaParId, String rolPropio, String tipo, String monedaIso, BigDecimal monto,
                           LocalDate fechaDocumento, LocalDate fechaVencimiento, Integer cuotas, BigDecimal interes,
                           String concepto, boolean forzar, Long usuarioId) {
        Map<String, Object> par = parActiva(empresaParId);
        if (!"ACREEDORA".equals(rolPropio) && !"DEUDORA".equals(rolPropio))
            throw new IllegalArgumentException("El rol tiene que ser ACREEDORA o DEUDORA");
        if (!TIPOS.contains(tipo)) throw new IllegalArgumentException("Tipo de deuda no válido: " + tipo);
        String iso = monedaIso == null ? "" : monedaIso.trim().toUpperCase();
        monedaLocal(iso);
        BigDecimal m = DeudaHash.montoValido(monto, iso);
        String conc = DeudaHash.concepto(concepto);
        if (conc.isEmpty()) throw new IllegalArgumentException("Falta el concepto");
        if (rucPropio == null || rucPropio.trim().isEmpty())
            throw new IllegalStateException("Falta convenio.propio.ruc en este servidor");
        LocalDate fDoc = fechaDocumento != null ? fechaDocumento : LocalDate.now();
        if (!forzar) {
            Integer abiertas = jdbc.queryForObject("select count(*) from convenio.deuda_empresa where empresa_par_id = ?"
                    + " and tipo = ? and moneda_iso = ? and monto = ? and estado in ('PROPUESTO','ANULACION_PENDIENTE','CONFIRMADO')",
                    Integer.class, empresaParId, tipo, iso, m);
            if (abiertas != null && abiertas > 0)
                throw new IllegalArgumentException("Ya hay una deuda abierta igual con esta empresa. Si es otra distinta, volvé a proponerla con forzar.");
        }
        String rucPar = String.valueOf(par.get("ruc"));
        String rucAcr = "ACREEDORA".equals(rolPropio) ? rucPropio : rucPar;
        String rucDeu = "ACREEDORA".equals(rolPropio) ? rucPar : rucPropio;
        String uuid = UUID.randomUUID().toString();
        String hash = DeudaHash.calcular(uuid, tipo, rucAcr, rucDeu, iso, m, fDoc, fechaVencimiento, cuotas, interes, conc);
        Long id = insertar(uuid, empresaParId, rolPropio, rucAcr, rucDeu, tipo, iso, m, fDoc, fechaVencimiento, cuotas,
                interes, conc, "PROPUESTO", "PROPIO", hash, usuarioId);
        evento(id, null, "PROPUESTO", "LOCAL", null, null, usuarioId);
        bandeja.encolar(empresaParId, DEUDA_PROPUESTA, payload(buscarPorId(id)));
        return uuid;
    }

    /**
     * #746 F4 v2: deuda CONVENIO única de un cierre de período confirmado (la vendedora la propone con uuid derivado del
     * cierre). Sin control de duplicado por monto: el uuid es único por cierre y versión. La empleadora la confirma sola.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public String proponerDeCierre(Long empresaParId, String deudaUuid, BigDecimal total, LocalDate fecha, String concepto) {
        Map<String, Object> par = parActiva(empresaParId);
        if (rucPropio == null || rucPropio.trim().isEmpty())
            throw new IllegalStateException("Falta convenio.propio.ruc en este servidor");
        if (!jdbc.queryForList("select 1 from convenio.deuda_empresa where uuid = cast(? as uuid)", deudaUuid).isEmpty())
            return deudaUuid;
        BigDecimal m = DeudaHash.montoValido(total, "PYG");
        String conc = DeudaHash.concepto(concepto);
        String rucPar = String.valueOf(par.get("ruc"));
        String hash = DeudaHash.calcular(deudaUuid, "CONVENIO", rucPropio, rucPar, "PYG", m, fecha, null, null, null, conc);
        Long id = insertar(deudaUuid, empresaParId, "ACREEDORA", rucPropio, rucPar, "CONVENIO", "PYG", m, fecha, null, null,
                null, conc, "PROPUESTO", "PROPIO", hash, null);
        evento(id, null, "PROPUESTO", "LOCAL", "cierre de período", null, null);
        bandeja.encolar(empresaParId, DEUDA_PROPUESTA, payload(buscarPorId(id)));
        return deudaUuid;
    }

    /**
     * #746 F4: por qué no se puede anular la deuda CONVENIO de un cierre (pagos, movimientos o compensaciones vivos), o
     * null si se puede. Toma la deuda con FOR UPDATE.
     */
    public String problemaParaAnularDeCierre(String deudaUuid) {
        if (deudaUuid == null) return null;
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_empresa where uuid = cast(? as uuid) for update", deudaUuid);
        if (l.isEmpty()) return null;
        Long id = largo(l.get(0).get("id"));
        Integer movs = jdbc.queryForObject("select count(*) from convenio.deuda_movimiento where deuda_id = ? and estado <> 'ANULADO'", Integer.class, id);
        if (movs != null && movs > 0) return "la deuda del cierre tiene pagos o movimientos: primero hay que anularlos";
        if (reservas.reservada(id) || reservas.conCompensacionAplicada(id)) return "la deuda del cierre está en una compensación: primero hay que anularla";
        Long spId = largo(l.get(0).get("solicitud_pago_id"));
        if (spId != null) {
            BigDecimal pagado = jdbc.queryForObject("select coalesce(monto_pagado, 0) from operaciones.solicitud_pago where id = ?", BigDecimal.class, spId);
            if (pagado != null && pagado.signum() > 0) return "la deuda del cierre ya tiene pagos en esta empresa";
        }
        return null;
    }

    /** #746 F4: anula de este lado la deuda CONVENIO de un cierre anulado de común acuerdo (revierte lo aplicado). */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void anularDeCierre(String deudaUuid, String motivo) {
        if (deudaUuid == null) return;
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_empresa where uuid = cast(? as uuid) for update", deudaUuid);
        if (l.isEmpty()) return;
        Map<String, Object> d = new HashMap<>(l.get(0));
        String estado = String.valueOf(d.get("estado"));
        if ("CONFIRMADO".equals(estado) || "APLICADO".equals(estado) || "DESCUADRE".equals(estado)) revertirAplicada(d, null, motivo);
        else if ("PROPUESTO".equals(estado) || "ANULACION_PENDIENTE".equals(estado))
            cambiarEstado(d, "ANULADO", "LOCAL", motivo, null, null);
    }

    /** Id del cierre EMPLEADORA confirmado cuya deuda derivada es {@code deudaUuid} con ese total, o null (#746 F4 v2). */
    private Long cierreConfirmadoDeDeuda(Long empresaParId, String deudaUuid, BigDecimal monto) {
        List<Map<String, Object>> l = jdbc.queryForList("select id, uuid::text as uuid, version, total from convenio.cierre_periodo"
                + " where empresa_par_id = ? and rol = 'EMPLEADORA' and estado = 'CONFIRMADO'", empresaParId);
        for (Map<String, Object> r : l) {
            String esperado = CierrePeriodoService.deudaUuid(String.valueOf(r.get("uuid")), ((Number) r.get("version")).intValue());
            if (esperado.equals(deudaUuid) && ((BigDecimal) r.get("total")).compareTo(monto) == 0) {
                jdbc.update("update convenio.cierre_periodo set deuda_uuid = cast(? as uuid) where id = ?", deudaUuid, r.get("id"));
                return largo(r.get("id"));
            }
        }
        return null;
    }

    /** La árbitra (la que no propuso) confirma: aplica en su sistema y le avisa a la otra. */
    @Transactional
    public Map<String, Object> confirmar(String uuid, Long usuarioId) {
        Map<String, Object> d = bloquear(uuid);
        if (!"PAR".equals(d.get("propuesto_por")))
            throw new IllegalArgumentException("La confirma la otra empresa: esta la propuso");
        if (!"PROPUESTO".equals(d.get("estado")))
            throw new IllegalArgumentException("No se puede confirmar una deuda en estado " + d.get("estado"));
        cambiarEstado(d, "CONFIRMADO", "LOCAL", null, null, usuarioId);
        aplicarInterno(bloquear(uuid), usuarioId);
        bandeja.encolar(largo(d.get("empresa_par_id")), DEUDA_CONFIRMADA, mensaje(d, null));
        return buscar(uuid);
    }

    @Transactional
    public Map<String, Object> rechazar(String uuid, String motivo, Long usuarioId) {
        Map<String, Object> d = bloquear(uuid);
        if (!"PAR".equals(d.get("propuesto_por")))
            throw new IllegalArgumentException("La rechaza la otra empresa: esta la propuso (pedí la anulación)");
        if (!"PROPUESTO".equals(d.get("estado")))
            throw new IllegalArgumentException("No se puede rechazar una deuda en estado " + d.get("estado"));
        cambiarEstado(d, "RECHAZADO", "LOCAL", motivo, null, usuarioId);
        bandeja.encolar(largo(d.get("empresa_par_id")), DEUDA_RECHAZADA, mensaje(d, motivo));
        return buscar(uuid);
    }

    /** La proponente pide anular; decide la árbitra. */
    @Transactional
    public Map<String, Object> pedirAnulacion(String uuid, String motivo, Long usuarioId) {
        Map<String, Object> d = bloquear(uuid);
        if (!"PROPIO".equals(d.get("propuesto_por")))
            throw new IllegalArgumentException("La propuso la otra empresa: rechazala en vez de anularla");
        if (!"PROPUESTO".equals(d.get("estado")))
            throw new IllegalArgumentException("Solo se puede pedir la anulación de una deuda PROPUESTO (está " + d.get("estado") + ")");
        cambiarEstado(d, "ANULACION_PENDIENTE", "LOCAL", motivo, null, usuarioId);
        bandeja.encolar(largo(d.get("empresa_par_id")), DEUDA_ANULACION_PEDIDA, mensaje(d, motivo));
        return buscar(uuid);
    }

    /**
     * Salida de un DESCUADRE (#746 F2b): la proponente quedó en DESCUADRE porque la árbitra confirmó y aplicó otros
     * datos (o confirmó algo que acá ya estaba rechazado o anulado). No se aplica nada acá: se le pide a la árbitra
     * que revierta lo suyo; cuando contesta DEUDA_ANULADA, esta copia pasa a ANULADO y las dos quedan iguales.
     * Después, si corresponde, se propone una deuda nueva con los datos correctos.
     */
    @Transactional
    public Map<String, Object> resolverDescuadre(String uuid, String motivo, Long usuarioId) {
        Map<String, Object> d = bloquear(uuid);
        if (!"DESCUADRE".equals(d.get("estado")))
            throw new IllegalArgumentException("Solo se resuelve una deuda en DESCUADRE (está " + d.get("estado") + ")");
        if (motivo == null || motivo.trim().isEmpty())
            throw new IllegalArgumentException("Indicá el motivo para pedir la reversión");
        evento(largo(d.get("id")), "DESCUADRE", "DESCUADRE", "LOCAL", "reversión pedida: " + motivo.trim(), null, usuarioId);
        bandeja.encolar(largo(d.get("empresa_par_id")), DEUDA_REVERSION_PEDIDA, mensaje(d, motivo.trim()));
        return buscar(uuid);
    }

    /**
     * En la árbitra: revierte lo aplicado (AJUSTE_NEGATIVO por el CARGO, o cancela la SolicitudPago sin pagos) y
     * deja la deuda ANULADO. Si la solicitud ya tiene pagos no se revierte: es un error permanente para quien la
     * pidió (primero hay que anular o devolver esos pagos).
     */
    private void revertirAplicada(Map<String, Object> d, UUID mensajeUuid, String motivo) {
        Long deudaId = largo(d.get("id"));
        if (reservas.reservada(deudaId) || reservas.conCompensacionAplicada(deudaId))
            throw new ConvenioErrorPermanente("La deuda " + d.get("uuid") + " tiene una compensación con esta empresa:"
                    + " primero hay que anularla");
        Long movId = largo(d.get("movimiento_cliente_id"));
        Long spId = largo(d.get("solicitud_pago_id"));
        if (spId != null) {
            int n = jdbc.update("update operaciones.solicitud_pago set estado = cast('CANCELADO' as"
                    + " operaciones.solicitud_pago_estado), observaciones = coalesce(observaciones, '') || ?"
                    + " where id = ? and coalesce(monto_pagado, 0) = 0", " · Revertida por descuadre del convenio", spId);
            if (n == 0) throw new ConvenioErrorPermanente("La deuda " + d.get("uuid") + " ya tiene pagos en esta empresa:"
                    + " no se revierte hasta anularlos");
        }
        if (movId != null) {
            Map<String, Object> mov = jdbc.queryForMap("select cliente_id, monto from financiero.movimiento_cliente where id = ?", movId);
            MovimientoCliente plantilla = new MovimientoCliente();
            String desc = "Reversión convenio (descuadre) · uuid " + d.get("uuid");
            plantilla.setDescripcion(desc);
            plantilla.setCotizacion((BigDecimal) d.get("cotizacion_aplicada"));
            cuentaCliente.registrar(largo(mov.get("cliente_id")), MovimientoClienteTipo.AJUSTE_NEGATIVO,
                    (BigDecimal) mov.get("monto"), plantilla, null);
        }
        cambiarEstado(d, "ANULADO", "PAR", "revertida por descuadre" + (motivo == null ? "" : ": " + motivo), mensajeUuid, null);
        log.warn("CONVENIO_DEUDA deuda {} revertida por descuadre", d.get("uuid"));
    }

    /**
     * Pasa la deuda al flujo manual de hoy (#746 F2b). Solo con la red apagada y sin movimientos de plata sin
     * resolver con la otra empresa: si no, una empresa pagaría a mano mientras la otra sigue esperando el aviso.
     * Lo hacen las dos administraciones, cada una en su sistema (runbook en docs/convenios). La SolicitudPago pasa a
     * COMPRA para pagarse por las pantallas comunes; la cuenta del cliente-empresa queda como está.
     */
    @Transactional
    public Map<String, Object> desvincular(String uuid, String motivo, boolean redHabilitada, boolean movimientosAbiertos,
                                           Long usuarioId) {
        if (redHabilitada)
            throw new IllegalArgumentException("Primero hay que apagar la red de convenios: con la red encendida se gestiona desde la red");
        if (motivo == null || motivo.trim().isEmpty()) throw new IllegalArgumentException("Indicá el motivo");
        Map<String, Object> d = bloquear(uuid);
        if (d.get("manual_desde") != null) return buscar(uuid);
        Long deudaId = largo(d.get("id"));
        if (reservas.reservada(deudaId))
            throw new IllegalArgumentException("La deuda está en una compensación en curso: resolvela con la red encendida antes de pasarla a manual");
        if (reservas.conCompensacionAplicada(deudaId))
            throw new IllegalArgumentException("La deuda tiene una compensación aplicada: anulala antes de pasarla a manual");
        if (movimientosAbiertos)
            throw new IllegalArgumentException("La deuda tiene movimientos de plata sin resolver con la otra empresa:"
                    + " conciliarlos, rechazarlos o anularlos antes de pasarla a manual");
        if (d.get("solicitud_pago_id") != null) {
            jdbc.update("update operaciones.solicitud_pago set tipo = 'COMPRA', observaciones = coalesce(observaciones, '') || ?"
                    + " where id = ?", " · Pasada a manual: " + motivo.trim(), d.get("solicitud_pago_id"));
        }
        jdbc.update("update convenio.deuda_empresa set manual_desde = now(), actualizado_en = now() where id = ?", d.get("id"));
        evento(largo(d.get("id")), String.valueOf(d.get("estado")), String.valueOf(d.get("estado")), "LOCAL",
                "pasada a manual: " + motivo.trim(), null, usuarioId);
        return buscar(uuid);
    }

    /** Reintenta aplicar una deuda CONFIRMADO que quedó con error (p. ej. faltaba el cliente o proveedor). */
    @Transactional
    public Map<String, Object> aplicar(String uuid, Long usuarioId) {
        Map<String, Object> d = bloquear(uuid);
        if (!"CONFIRMADO".equals(d.get("estado")))
            throw new IllegalArgumentException("Solo se aplica una deuda CONFIRMADO (está " + d.get("estado") + ")");
        aplicarInterno(d, usuarioId);
        return buscar(uuid);
    }

    public List<Map<String, Object>> listar(Long empresaParId, String estado) {
        return jdbc.queryForList("select id, uuid::text as uuid, empresa_par_id, rol_propio, tipo, moneda_iso, monto,"
                        + " fecha_documento, fecha_vencimiento, cuotas, interes, concepto, estado, propuesto_por, error_aplicacion,"
                        + " movimiento_cliente_id, solicitud_pago_id, cotizacion_aplicada, creado_en, actualizado_en"
                        + " from convenio.deuda_empresa where (cast(? as bigint) is null or empresa_par_id = cast(? as bigint))"
                        + " and (cast(? as varchar) is null or estado = cast(? as varchar)) order by id desc limit 500",
                empresaParId, empresaParId, estado, estado);
    }

    /** Saldo por moneda desde los documentos (nunca desde Cliente.saldoActual, #203): positivo = nos deben. */
    public List<Map<String, Object>> saldo(Long empresaParId) {
        return jdbc.queryForList("select moneda_iso, sum(case when rol_propio = 'ACREEDORA' then monto else -monto end) as saldo"
                + " from convenio.deuda_empresa where empresa_par_id = ? and estado = 'APLICADO' group by moneda_iso order by moneda_iso",
                empresaParId);
    }

    // ------------------------------------------------------------------ mensajes de la empresa par

    /**
     * Procesa un mensaje DEUDA_* de la empresa par autenticada. Corre dentro de la transacción de la recepción.
     * Lanza {@link ConvenioErrorPermanente} cuando reintentar no lo va a arreglar, y otra excepción si sí
     * (p. ej. llega una confirmación antes que la propuesta).
     */
    public void recibir(Long empresaParId, UUID mensajeUuid, String tipo, JsonNode p) {
        String uuid = texto(p, "uuid");
        if (uuid == null) throw new ConvenioErrorPermanente("Falta el uuid de la deuda");
        Map<String, Object> par = jdbc.queryForList("select id, ruc, activo from convenio.empresa_par where id = ?", empresaParId)
                .stream().findFirst().orElseThrow(() -> new ConvenioErrorPermanente("Empresa par desconocida"));
        List<Map<String, Object>> existe = jdbc.queryForList(
                "select * from convenio.deuda_empresa where uuid = cast(? as uuid) for update", uuid);
        if (!existe.isEmpty() && !empresaParId.equals(largo(existe.get(0).get("empresa_par_id"))))
            throw new ConvenioErrorPermanente("La deuda " + uuid + " no es de esta empresa");
        if (DEUDA_PROPUESTA.equals(tipo)) {
            recibirPropuesta(par, mensajeUuid, p, existe.isEmpty() ? null : existe.get(0));
            return;
        }
        if (existe.isEmpty())
            // Puede haberse adelantado a la propuesta: que la empresa par reintente más tarde.
            throw new IllegalStateException("Todavía no tengo la deuda " + uuid + "; reintentar");
        Map<String, Object> d = existe.get(0);
        String estado = String.valueOf(d.get("estado"));
        switch (tipo) {
            case DEUDA_CONFIRMADA:
                if (!String.valueOf(d.get("hash_sha256")).equals(texto(p, "hash"))) {
                    marcarDescuadre(d, "La otra empresa confirmó con datos distintos (hash)", mensajeUuid);
                    return;
                }
                if ("PROPUESTO".equals(estado) || "ANULACION_PENDIENTE".equals(estado)) {
                    cambiarEstado(d, "CONFIRMADO", "PAR", "ANULACION_PENDIENTE".equals(estado)
                            ? "anulación rechazada: la otra empresa ya había confirmado" : null, mensajeUuid, null);
                    aplicarInterno(bloquear(uuid), null);
                } else if ("RECHAZADO".equals(estado) || "ANULADO".equals(estado)) {
                    marcarDescuadre(d, "Llegó una confirmación sobre una deuda " + estado, mensajeUuid);
                }
                return; // CONFIRMADO / APLICADO / DESCUADRE: ya procesada
            case DEUDA_RECHAZADA:
                if ("PROPUESTO".equals(estado) || "ANULACION_PENDIENTE".equals(estado))
                    cambiarEstado(d, "RECHAZADO", "PAR", texto(p, "motivo"), mensajeUuid, null);
                else if (!"RECHAZADO".equals(estado)) evento(largo(d.get("id")), estado, estado, "PAR",
                        "rechazo ignorado: la deuda está " + estado, mensajeUuid, null);
                return;
            case DEUDA_ANULACION_PEDIDA:
                if ("PROPUESTO".equals(estado)) {
                    cambiarEstado(d, "ANULADO", "PAR", texto(p, "motivo"), mensajeUuid, null);
                    bandeja.encolar(empresaParId, DEUDA_ANULADA, mensaje(d, texto(p, "motivo")));
                } else if ("CONFIRMADO".equals(estado) || "APLICADO".equals(estado)) {
                    evento(largo(d.get("id")), estado, estado, "PAR", "anulación rechazada: ya confirmada", mensajeUuid, null);
                    bandeja.encolar(empresaParId, DEUDA_CONFIRMADA, mensaje(d, null));
                } else if ("ANULADO".equals(estado)) {
                    bandeja.encolar(empresaParId, DEUDA_ANULADA, mensaje(d, null));
                } else if ("RECHAZADO".equals(estado)) {
                    bandeja.encolar(empresaParId, DEUDA_RECHAZADA, mensaje(d, null));
                }
                return;
            case DEUDA_REVERSION_PEDIDA:
                if ("CONFIRMADO".equals(estado) || "APLICADO".equals(estado)) {
                    revertirAplicada(d, mensajeUuid, texto(p, "motivo"));
                    bandeja.encolar(empresaParId, DEUDA_ANULADA, mensaje(d, "revertida por descuadre"));
                } else if ("ANULADO".equals(estado) || "RECHAZADO".equals(estado)) {
                    // Ya no tiene nada aplicado: se le confirma que acá quedó anulada.
                    bandeja.encolar(empresaParId, DEUDA_ANULADA, mensaje(d, null));
                } else {
                    evento(largo(d.get("id")), estado, estado, "PAR", "reversión ignorada: la deuda está " + estado,
                            mensajeUuid, null);
                }
                return;
            case DEUDA_ANULADA:
                if ("DESCUADRE".equals(estado)) {
                    cambiarEstado(d, "ANULADO", "PAR", "la otra empresa revirtió lo aplicado", mensajeUuid, null);
                    return;
                }
                if ("PROPUESTO".equals(estado) || "ANULACION_PENDIENTE".equals(estado))
                    cambiarEstado(d, "ANULADO", "PAR", texto(p, "motivo"), mensajeUuid, null);
                else if (!"ANULADO".equals(estado)) evento(largo(d.get("id")), estado, estado, "PAR",
                        "anulación ignorada: la deuda está " + estado, mensajeUuid, null);
                return;
            default:
                throw new ConvenioErrorPermanente("Tipo de envío no soportado: " + tipo);
        }
    }

    private void recibirPropuesta(Map<String, Object> par, UUID mensajeUuid, JsonNode p, Map<String, Object> existente) {
        String uuid = texto(p, "uuid");
        String rucAcr = texto(p, "rucAcreedora");
        String rucDeu = texto(p, "rucDeudora");
        String rucPar = String.valueOf(par.get("ruc"));
        boolean somosAcreedora = rucPropio.equals(rucAcr) && rucPar.equals(rucDeu);
        boolean somosDeudora = rucPropio.equals(rucDeu) && rucPar.equals(rucAcr);
        if (!somosAcreedora && !somosDeudora)
            throw new ConvenioErrorPermanente("Los RUC de la deuda no son los de estas dos empresas");
        String tipo = texto(p, "tipo");
        boolean deLote = "CONVENIO".equals(tipo);
        if (!TIPOS.contains(tipo) && !deLote) throw new ConvenioErrorPermanente("Tipo de deuda no válido: " + tipo);
        if (deLote && !somosDeudora) throw new ConvenioErrorPermanente("Una deuda de convenio la propone la acreedora");
        String iso = String.valueOf(texto(p, "monedaIso")).toUpperCase();
        BigDecimal monto;
        try {
            monto = DeudaHash.montoValido(new BigDecimal(texto(p, "monto")), iso);
        } catch (RuntimeException e) {
            throw new ConvenioErrorPermanente("Monto inválido: " + e.getMessage());
        }
        LocalDate fDoc = LocalDate.parse(texto(p, "fechaDocumento"));
        LocalDate fVen = texto(p, "fechaVencimiento") == null ? null : LocalDate.parse(texto(p, "fechaVencimiento"));
        Integer cuotas = p.hasNonNull("cuotas") ? p.get("cuotas").asInt() : null;
        BigDecimal interes = texto(p, "interes") == null ? null : new BigDecimal(texto(p, "interes"));
        String conc = DeudaHash.concepto(texto(p, "concepto"));
        String hash = DeudaHash.calcular(uuid, tipo, rucAcr, rucDeu, iso, monto, fDoc, fVen, cuotas, interes, conc);
        if (!hash.equals(texto(p, "hash"))) throw new ConvenioErrorPermanente("El hash de la deuda no coincide con sus datos");
        if (existente != null) {
            if (!hash.equals(String.valueOf(existente.get("hash_sha256"))))
                throw new ConvenioErrorPermanente("Ya existe la deuda " + uuid + " con otros datos");
            return; // reenvío de la misma propuesta
        }
        Long empresaParId = largo(par.get("id"));
        boolean monedaOk = resolverMoneda(iso) != null;
        if (deLote && cierreConfirmadoDeDeuda(empresaParId, uuid, monto) == null)
            throw new ConvenioErrorPermanente("La deuda de convenio " + uuid + " no corresponde a un cierre confirmado acá por ese total");
        Long id = insertar(uuid, empresaParId, somosAcreedora ? "ACREEDORA" : "DEUDORA", rucAcr, rucDeu, tipo, iso, monto,
                fDoc, fVen, cuotas, interes, conc, "PROPUESTO", "PAR", hash, null);
        evento(id, null, "PROPUESTO", "PAR", null, mensajeUuid, null);
        if (deLote && monedaOk) {
            // #746 F4 v2: la deuda sale de un cierre que esta empresa ya comparó y confirmó con ese total: se confirma sola.
            confirmar(uuid, null);
            return;
        }
        if (!monedaOk) {
            Map<String, Object> d = bloquear(uuid);
            cambiarEstado(d, "RECHAZADO", "LOCAL", "moneda no disponible: " + iso, null, null);
            bandeja.encolar(empresaParId, DEUDA_RECHAZADA, mensaje(d, "moneda no disponible: " + iso));
        }
    }

    // ------------------------------------------------------------------ aplicar en el sistema propio

    /** Aplica una deuda CONFIRMADO (ya bloqueada). Todo en la transacción del llamador: si algo falla, no queda nada. */
    private void aplicarInterno(Map<String, Object> d, Long usuarioId) {
        if (d.get("movimiento_cliente_id") != null || d.get("solicitud_pago_id") != null) {
            if (!"APLICADO".equals(d.get("estado"))) cambiarEstado(d, "APLICADO", "LOCAL", null, null, usuarioId);
            return;
        }
        Long id = largo(d.get("id"));
        Map<String, Object> par = jdbc.queryForMap("select cliente_id, proveedor_id from convenio.empresa_par where id = ?",
                d.get("empresa_par_id"));
        String iso = String.valueOf(d.get("moneda_iso"));
        BigDecimal monto = (BigDecimal) d.get("monto");
        String uuid = String.valueOf(d.get("uuid"));
        String desc = "Convenio " + d.get("tipo") + " " + iso + " " + monto.toPlainString() + " · " + d.get("concepto")
                + " · uuid " + uuid;
        Moneda moneda = resolverMoneda(iso);
        if (moneda == null) {
            error(id, "La moneda " + iso + " no existe en este sistema");
            return;
        }
        if ("ACREEDORA".equals(d.get("rol_propio"))) {
            if (par.get("cliente_id") == null) {
                error(id, "Falta el cliente de la empresa par (cliente_id): cargalo y aplicá de nuevo");
                return;
            }
            BigDecimal cotizacion = BigDecimal.ONE;
            BigDecimal montoGs = monto;
            if (!"PYG".equalsIgnoreCase(iso)) {
                Cambio c = cambios.findVigenteDelComercio(moneda.getId(), LocalDateTime.now());
                if (c == null || c.getValorEnGs() == null || c.getValorEnGs() <= 0) {
                    error(id, "No hay cotización vigente de " + iso + ": cargala y aplicá de nuevo");
                    return;
                }
                cotizacion = BigDecimal.valueOf(c.getValorEnGs());
                montoGs = monto.multiply(cotizacion).setScale(0, RoundingMode.HALF_UP);
            }
            MovimientoCliente plantilla = new MovimientoCliente();
            plantilla.setDescripcion(desc.length() > 250 ? desc.substring(0, 250) : desc);
            plantilla.setCotizacion(cotizacion);
            MovimientoCliente m = cuentaCliente.registrar(largo(par.get("cliente_id")), MovimientoClienteTipo.CARGO, montoGs,
                    plantilla, null);
            jdbc.update("update convenio.deuda_empresa set movimiento_cliente_id = ?, cotizacion_aplicada = ?,"
                    + " error_aplicacion = null where id = ?", m.getId(), cotizacion, id);
        } else {
            if (par.get("proveedor_id") == null) {
                error(id, "Falta el proveedor de la empresa par (proveedor_id): cargalo y aplicá de nuevo");
                return;
            }
            Proveedor prov = proveedores.findById(largo(par.get("proveedor_id"))).orElse(null);
            if (prov == null) {
                error(id, "El proveedor " + par.get("proveedor_id") + " no existe");
                return;
            }
            SolicitudPago s = new SolicitudPago();
            s.setTipo("PRESTAMO".equals(d.get("tipo")) ? TipoSolicitudPago.PRESTAMO : TipoSolicitudPago.CONVENIO);
            s.setProveedor(prov);
            s.setMoneda(moneda);
            s.setMontoTotal(monto);
            if (d.get("fecha_vencimiento") != null)
                s.setFechaPagoPropuesta(((Date) d.get("fecha_vencimiento")).toLocalDate().atStartOfDay());
            String obs = desc + (d.get("cuotas") != null || d.get("interes") != null
                    ? " · Cuotas e interés acordados: no se calculan en el sistema" : "")
                    + " · Se gestiona desde la red de convenios";
            s.setObservaciones(obs);
            SolicitudPago g = solicitudes.save(s); // queda PENDIENTE (borrador): no se puede pagar hasta F2b
            jdbc.update("update convenio.deuda_empresa set solicitud_pago_id = ?, error_aplicacion = null where id = ?",
                    g.getId(), id);
        }
        cambiarEstado(bloquear(uuid), "APLICADO", "LOCAL", null, null, usuarioId);
    }

    // ------------------------------------------------------------------ auxiliares

    private void error(Long id, String msg) {
        log.warn("CONVENIO_DEUDA deuda {} no aplicada: {}", id, msg);
        jdbc.update("update convenio.deuda_empresa set error_aplicacion = ?, actualizado_en = now() where id = ?", msg, id);
    }

    private void marcarDescuadre(Map<String, Object> d, String motivo, UUID mensajeUuid) {
        log.error("CONVENIO_DEUDA_DESCUADRE deuda {}: {}", d.get("uuid"), motivo);
        cambiarEstado(d, "DESCUADRE", "PAR", motivo, mensajeUuid, null);
    }

    private Map<String, Object> parActiva(Long empresaParId) {
        List<Map<String, Object>> l = jdbc.queryForList("select id, ruc, activo from convenio.empresa_par where id = ?", empresaParId);
        if (l.isEmpty() || !Boolean.TRUE.equals(l.get(0).get("activo")))
            throw new IllegalArgumentException("Empresa par inexistente o inactiva: " + empresaParId);
        return l.get(0);
    }

    private static final Map<String, String> DENOMINACION_POR_ISO = new HashMap<>();

    static {
        DENOMINACION_POR_ISO.put("PYG", "GUARANI");
        DENOMINACION_POR_ISO.put("USD", "DOLAR");
        DENOMINACION_POR_ISO.put("BRL", "REAL");
        DENOMINACION_POR_ISO.put("ARS", "PESO ARG");
    }

    /**
     * La Moneda local por código ISO. Si la base no tiene cargado codigo_iso (Bodega hoy no lo tiene), se busca por
     * la denominación estándar del sistema (GUARANI, DOLAR, REAL, PESO ARG).
     */
    Moneda resolverMoneda(String iso) {
        if (iso == null) return null;
        Moneda m = monedas.findFirstByCodigoIsoIgnoreCase(iso);
        if (m != null) return m;
        return porDenominacion(monedas.findAll(), iso);
    }

    /**
     * Búsqueda alternativa por denominación, solo entre las monedas sin codigo_iso. No adivina: si hay más de una
     * con la misma denominación es un error permanente (hay que cargar codigo_iso), no se elige la primera.
     */
    static Moneda porDenominacion(Iterable<Moneda> todas, String iso) {
        if (iso == null) return null;
        String den = DENOMINACION_POR_ISO.get(iso.trim().toUpperCase());
        if (den == null) return null;
        List<Moneda> encontradas = new ArrayList<>();
        for (Moneda x : todas) {
            String d = x.getDenominacion() == null ? "" : x.getDenominacion().trim();
            if ((x.getCodigoIso() == null || x.getCodigoIso().trim().isEmpty()) && den.equalsIgnoreCase(d))
                encontradas.add(x);
        }
        if (encontradas.size() > 1)
            throw new ConvenioErrorPermanente("Hay " + encontradas.size() + " monedas «" + den + "» sin código ISO:"
                    + " cargá codigo_iso " + iso.toUpperCase() + " en la que corresponde");
        return encontradas.isEmpty() ? null : encontradas.get(0);
    }

    private Moneda monedaLocal(String iso) {
        Moneda m = resolverMoneda(iso);
        if (m == null) throw new IllegalArgumentException("La moneda " + iso + " no existe en este sistema");
        return m;
    }

    private Long insertar(String uuid, Long empresaParId, String rol, String rucAcr, String rucDeu, String tipo, String iso,
                          BigDecimal monto, LocalDate fDoc, LocalDate fVen, Integer cuotas, BigDecimal interes,
                          String concepto, String estado, String propuestoPor, String hash, Long usuarioId) {
        return jdbc.queryForObject("insert into convenio.deuda_empresa (uuid, empresa_par_id, rol_propio, ruc_acreedora,"
                        + " ruc_deudora, tipo, moneda_iso, monto, fecha_documento, fecha_vencimiento, cuotas, interes, concepto,"
                        + " estado, propuesto_por, hash_sha256, usuario_id) values (cast(? as uuid),?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
                        + " returning id", Long.class,
                uuid, empresaParId, rol, rucAcr, rucDeu, tipo, iso, monto, Date.valueOf(fDoc),
                fVen == null ? null : Date.valueOf(fVen), cuotas, interes, concepto, estado, propuestoPor, hash, usuarioId);
    }

    private void cambiarEstado(Map<String, Object> d, String nuevo, String origen, String detalle, UUID mensajeUuid, Long usuarioId) {
        Long id = largo(d.get("id"));
        String anterior = String.valueOf(d.get("estado"));
        jdbc.update("update convenio.deuda_empresa set estado = ?, version = version + 1, actualizado_en = now() where id = ?",
                nuevo, id);
        d.put("estado", nuevo);
        evento(id, anterior, nuevo, origen, detalle, mensajeUuid, usuarioId);
    }

    private void evento(Long deudaId, String desde, String hasta, String origen, String detalle, UUID mensajeUuid, Long usuarioId) {
        jdbc.update("insert into convenio.deuda_evento (deuda_id, estado_desde, estado_hasta, origen, detalle, mensaje_uuid, usuario_id)"
                        + " values (?,?,?,?,?,?,?)", deudaId, desde, hasta, origen,
                detalle == null ? null : detalle.substring(0, Math.min(500, detalle.length())), mensajeUuid, usuarioId);
    }

    private Map<String, Object> bloquear(String uuid) {
        List<Map<String, Object>> l = jdbc.queryForList("select * from convenio.deuda_empresa where uuid = cast(? as uuid) for update", uuid);
        if (l.isEmpty()) throw new IllegalArgumentException("No existe la deuda " + uuid);
        return new HashMap<>(l.get(0));
    }

    private Map<String, Object> buscarPorId(Long id) {
        return jdbc.queryForMap("select * from convenio.deuda_empresa where id = ?", id);
    }

    public Map<String, Object> buscar(String uuid) {
        List<Map<String, Object>> l = listarPorUuid(uuid);
        return l.isEmpty() ? null : l.get(0);
    }

    private List<Map<String, Object>> listarPorUuid(String uuid) {
        return jdbc.queryForList("select id, uuid::text as uuid, empresa_par_id, rol_propio, tipo, moneda_iso, monto,"
                + " fecha_documento, fecha_vencimiento, cuotas, interes, concepto, estado, propuesto_por, error_aplicacion,"
                + " movimiento_cliente_id, solicitud_pago_id, cotizacion_aplicada, hash_sha256, creado_en, actualizado_en"
                + " from convenio.deuda_empresa where uuid = cast(? as uuid)", uuid);
    }

    /** Lo que viaja en DEUDA_PROPUESTA: los campos acordados y su hash. */
    static Map<String, Object> payload(Map<String, Object> d) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", String.valueOf(d.get("uuid")));
        p.put("tipo", d.get("tipo"));
        p.put("rucAcreedora", d.get("ruc_acreedora"));
        p.put("rucDeudora", d.get("ruc_deudora"));
        p.put("monedaIso", d.get("moneda_iso"));
        p.put("monto", ((BigDecimal) d.get("monto")).setScale(DeudaHash.escala(String.valueOf(d.get("moneda_iso")))).toPlainString());
        p.put("fechaDocumento", String.valueOf(d.get("fecha_documento")));
        p.put("fechaVencimiento", d.get("fecha_vencimiento") == null ? null : String.valueOf(d.get("fecha_vencimiento")));
        p.put("cuotas", d.get("cuotas"));
        p.put("interes", d.get("interes") == null ? null : ((BigDecimal) d.get("interes")).toPlainString());
        p.put("concepto", d.get("concepto"));
        p.put("hash", String.valueOf(d.get("hash_sha256")).trim());
        return p;
    }

    private static Map<String, Object> mensaje(Map<String, Object> d, String motivo) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("uuid", String.valueOf(d.get("uuid")));
        p.put("hash", String.valueOf(d.get("hash_sha256")).trim());
        if (motivo != null) p.put("motivo", motivo);
        return p;
    }

    private static String texto(JsonNode p, String campo) {
        return p != null && p.hasNonNull(campo) ? p.get(campo).asText() : null;
    }

    private static Long largo(Object o) {
        return o == null ? null : ((Number) o).longValue();
    }
}
