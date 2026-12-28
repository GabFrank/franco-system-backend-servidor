package com.franco.dev.service.operaciones;

import com.franco.dev.service.financiero.CotizacionesDeVentas;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.VentaTarjetaService;
import com.franco.dev.domain.financiero.VentaTarjeta;
import com.franco.dev.config.multitenant.MultiTenantService;
import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.FacturaLegal;
import com.franco.dev.domain.financiero.MovimientoCaja;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.enums.EstadoDE;
import com.franco.dev.domain.financiero.enums.PdvCajaTipoMovimiento;
import com.franco.dev.domain.operaciones.*;
import com.franco.dev.domain.operaciones.dto.LucroPorFuncionarioDto;
import com.franco.dev.domain.operaciones.dto.VentaPorPeriodoV1Dto;
import com.franco.dev.domain.operaciones.enums.DeliveryEstado;
import com.franco.dev.domain.operaciones.enums.TipoMovimiento;
import com.franco.dev.domain.operaciones.enums.VentaEstado;
import com.franco.dev.repository.operaciones.VentaCancelacionRepository;
import com.franco.dev.repository.operaciones.VentaItemRepository;
import com.franco.dev.repository.operaciones.VentaRepository;
import com.franco.dev.repository.productos.ProductoRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.financiero.DocumentoElectronicoService;
import com.franco.dev.service.financiero.FacturaLegalService;
import com.franco.dev.service.financiero.MovimientoCajaService;
import com.franco.dev.service.financiero.VentaCreditoService;
import com.franco.dev.service.sifen.SifenEventoService;
import com.franco.dev.service.empresarial.SucursalService;

import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import com.franco.dev.utilitarios.Paginacion;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import javax.persistence.criteria.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static com.franco.dev.utilitarios.DateUtils.ajustarFinRangoGrafico;
import static com.franco.dev.utilitarios.DateUtils.stringToDate;
import static com.franco.dev.utilitarios.DateUtils.stringToFinDeRango;
import static java.time.temporal.ChronoUnit.DAYS;

@Service
@AllArgsConstructor
public class VentaService extends CrudService<Venta, VentaRepository, EmbebedPrimaryKey> {
    private final VentaRepository repository;

    @Autowired
    private EntityManager em;

    @Autowired(required = false)
    private com.franco.dev.eventos.EventoEmisor eventoEmisor;

    @Autowired
    @org.springframework.context.annotation.Lazy
    private com.franco.dev.service.financiero.TesoreriaSecurityService tesoreriaSecurityService;

    @Autowired
    private VentaCancelacionRepository ventaCancelacionRepository;

    @Autowired
    private MovimientoCajaService movimientoCajaService;

    @Autowired
    private CobroDetalleService cobroDetalleService;


    @Autowired
    private MovimientoStockService movimientoStockService;

    @Autowired
    private MovimientoStockLoteService movimientoStockLoteService;

    @Autowired
    private VentaItemService ventaItemService;

    @Autowired
    private MultiTenantService multiTenantService;

    @Autowired
    private DeliveryService deliveryService;

    @Autowired
    private VentaCreditoService ventaCreditoService;

    @Autowired
    private FacturaLegalService facturaLegalService;

    @Autowired
    private SifenEventoService sifenEventoService;

    @Autowired
    private DocumentoElectronicoService documentoElectronicoService;

    @Autowired
    private SucursalService sucursalService;

    @Autowired
    private VentaTarjetaService ventaTarjetaService;

    @Autowired
    private ProductoRepository productoRepository;

    @Autowired
    private VentaItemRepository ventaItemRepository;

    @Override
    public VentaRepository getRepository() {
        return repository;
    }

    // public List<Venta> findByAll(String texto){
    // texto = texto.replace(' ', '%');
    // return repository.findByProveedor(texto.toLowerCase());
    // }

    public Venta findByIdAndSucursalId(Long id, Long sucId) {
        return repository.findByIdAndSucursalId(id, sucId);
    }

    public Page<Venta> findByCajaId(EmbebedPrimaryKey id, Integer page, Integer size, Boolean asc, Long formaPago,
            VentaEstado estado, Boolean isDelivery, Long monedaId) {
        Pageable pagina = Paginacion.of(page, size);
        return findWithFiltersCriteria(null, id.getId(), id.getSucursalId(), formaPago, estado, pagina, isDelivery,
                monedaId, asc, null, null);
    }

    public List<Venta> findAllByCajaId(EmbebedPrimaryKey id) {
        List<Venta> aux = repository.findByCajaIdAndCajaSucursalId(id.getId(), id.getSucursalId());
        return aux;
    }

    @Override
    public Venta save(Venta entity) {
        Venta e = super.save(entity);
        return e;
    }

    @Override
    public Venta saveAndSend(Venta entity, Boolean recibir) {
        Venta e = super.save(entity);
        return e;
    }

    @Override
    public Venta saveAndSend(Venta entity, Long sucId) {
        Venta e = super.save(entity);
        return e;
    }

    public List<Venta> ventaPorPeriodoAndSucursal(String inicio, String fin, Long sucId) {
        LocalDateTime fechaInicio = stringToDate(inicio);
        LocalDateTime fechaFin = stringToDate(fin);
        List<Venta> ventaList = null;
        ventaList = repository.findBySucursalIdAndCreadoEnBetweenOrderByIdDesc(sucId, fechaInicio, fechaFin);
        return ventaList;
    }

    public List<VentaPorPeriodoV1Dto> ventaPorPeriodo(String inicio, String fin, Long sucId) {
        return ventaPorPeriodo(inicio, fin, sucId, null);
    }

    /**
     * @param cotizaciones con moneda de salida (#745), cada venta suma a {@code valorTotalSalida} con su
     *                     propia cotización; null = en Gs, y {@code valorTotalSalida} es el mismo valorTotalGs.
     */
    public List<VentaPorPeriodoV1Dto> ventaPorPeriodo(String inicio, String fin, Long sucId,
                                                      CotizacionesDeVentas cotizaciones) {
        LocalDateTime fechaInicio = stringToDate(inicio);
        LocalDateTime fechaFin = stringToDate(fin);
        if (fechaInicio == null || fechaFin == null)
            return new ArrayList<>();

        List<VentaPorPeriodoV1Dto> res = new ArrayList<>();
        Map<String, VentaPorPeriodoV1Dto> map = new HashMap<>();
        long days = DAYS.between(fechaInicio, fechaFin);
        for (int i = 0; i < days; i++) {
            LocalDateTime d = fechaInicio.plusDays(i);
            VentaPorPeriodoV1Dto dto = new VentaPorPeriodoV1Dto();
            dto.setCreadoEn(d);
            dto.setCantVenta(0);
            String key = d.toLocalDate().toString();
            map.put(key, dto);
            res.add(dto);
        }

        // OPTIMIZACIÓN: Usar JOIN FETCH para traer CobroDetalle en una sola consulta
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Venta> cq = cb.createQuery(Venta.class);
        Root<Venta> root = cq.from(Venta.class);

        // Hacer JOIN FETCH con cobro
        Fetch<Venta, Cobro> cobroFetch = root.fetch("cobro", JoinType.LEFT);

        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.between(root.get("creadoEn"), fechaInicio, fechaFin));
        if (sucId != null)
            predicates.add(cb.equal(root.get("sucursalId"), sucId));
        predicates.add(cb.notEqual(root.get("estado"), VentaEstado.CANCELADA));
        predicates.add(cb.notEqual(root.get("estado"), VentaEstado.ABIERTA));
        cq.where(predicates.toArray(new Predicate[0]));
        cq.distinct(true); // Evitar duplicados por el JOIN

        List<Venta> allVentas = em.createQuery(cq).getResultList();

        // Obtener todos los IDs de cobros para hacer una sola consulta de CobroDetalle
        // Sin repetir: el mismo id en dos lotes cargaba dos veces sus movimientos
        Set<Long> idsSinRepetir = new LinkedHashSet<>();
        for (Venta v : allVentas) {
            if (v.getCobro() != null && v.getCobro().getId() != null) {
                idsSinRepetir.add(v.getCobro().getId());
            }
        }
        List<Long> cobroIds = new ArrayList<>(idsSinRepetir);

        // OPTIMIZACIÓN: Una sola consulta para todos los CobroDetalle. El id del cobro se repite entre
        // sucursales: se agrupan por sucursal + cobro, o con «Todas» se mezclaban los de otra sucursal.
        Map<String, List<CobroDetalle>> cobroDetalleMap = new HashMap<>();
        if (!cobroIds.isEmpty()) {
            // Dividir en lotes de 1000 para evitar problemas con IN clause muy grandes
            int batchSize = 1000;
            for (int i = 0; i < cobroIds.size(); i += batchSize) {
                int end = Math.min(i + batchSize, cobroIds.size());
                List<Long> batch = cobroIds.subList(i, end);

                CriteriaBuilder cb2 = em.getCriteriaBuilder();
                CriteriaQuery<CobroDetalle> cq2 = cb2.createQuery(CobroDetalle.class);
                Root<CobroDetalle> cdRoot = cq2.from(CobroDetalle.class);
                cdRoot.fetch("moneda", JoinType.LEFT); // Traer moneda también

                List<Predicate> cdPredicates = new ArrayList<>();
                cdPredicates.add(cdRoot.get("cobroId").in(batch));
                if (sucId != null) {
                    cdPredicates.add(cb2.equal(cdRoot.get("sucursalId"), sucId));
                }
                cq2.where(cdPredicates.toArray(new Predicate[0]));

                List<CobroDetalle> batchDetalles = em.createQuery(cq2).getResultList();

                // Agrupar por cobroId
                for (CobroDetalle cd : batchDetalles) {
                    String clave = cd.getSucursalId() + "/" + cd.getCobro().getId();
                    cobroDetalleMap.computeIfAbsent(clave, k -> new ArrayList<>()).add(cd);
                }
            }
        }

        // Procesar ventas con los datos ya cargados
        for (Venta v : allVentas) {
            String key = v.getCreadoEn().toLocalDate().toString();
            VentaPorPeriodoV1Dto dto = map.get(key);
            if (dto == null)
                continue;

            dto.setCantVenta(dto.getCantVenta() + 1);
            Double cotizacion = cotizaciones != null ? cotizaciones.cotizacionDe(v) : null;

            if (v.getCobro() != null && v.getCobro().getId() != null) {
                List<CobroDetalle> detalles = cobroDetalleMap.get(v.getSucursalId() + "/" + v.getCobro().getId());
                if (detalles != null) {
                    for (CobroDetalle cd : detalles) {
                        procesarCobroDetalle(dto, cd);
                        if (cotizaciones != null) {
                            dto.addTotalSalida(valorEnSalida(cd, cotizaciones.getSalida().getMonedaId(), cotizacion));
                        }
                    }
                }
            }
        }
        if (cotizaciones != null) cotizaciones.exigirCotizaciones();
        for (VentaPorPeriodoV1Dto dto : res) {
            dto.setValorTotalSalida(cotizaciones != null
                    ? cotizaciones.getSalida().redondear(dto.getValorTotalSalida()) : dto.getValorTotalGs());
        }
        return res;
    }

    /**
     * Un movimiento del cobro en la moneda de salida (#745), con los mismos signos y monedas que
     * {@link #procesarCobroDetalle}: lo cobrado en esa moneda va tal cual; lo demás, su valor en Gs a la
     * cotización de la venta. Sin cotización suma 0 (el reporte se corta igual).
     */
    static double valorEnSalida(CobroDetalle cd, Long salidaId, Double cotizacion) {
        if (cd.getMoneda() == null || cd.getMoneda().getDenominacion() == null) return 0.0;
        String den = cd.getMoneda().getDenominacion();
        boolean gs = den.contains("GUARANI");
        if (!gs && !den.contains("REAL") && !den.contains("DOLAR")) return 0.0;
        double valor = cd.getValor() != null ? cd.getValor() : 0.0;
        if (cd.getDescuento() != null && cd.getDescuento()) valor *= -1;
        if (salidaId != null && salidaId.equals(cd.getMoneda().getId())) return valor;
        if (cotizacion == null || cotizacion <= 0) return 0.0;
        double cambio = cd.getCambio() != null ? cd.getCambio() : 1.0;
        return (gs ? valor : valor * cambio) / cotizacion;
    }

    private void procesarCobroDetalle(VentaPorPeriodoV1Dto dto, CobroDetalle cd) {
        Double cambio = cd.getCambio() != null ? cd.getCambio() : 1.0;
        double valor = cd.getValor() != null ? cd.getValor() : 0.0;
        if (cd.getDescuento() != null && cd.getDescuento())
            valor *= -1;

        String den = cd.getMoneda().getDenominacion();
        if (den.contains("GUARANI")) {
            dto.addGs(valor);
            dto.addTotalGs(valor);
        } else if (den.contains("REAL")) {
            dto.addRs(valor);
            dto.addTotalGs(valor * cambio);
        } else if (den.contains("DOLAR")) {
            dto.addDs(valor);
            dto.addTotalGs(valor * cambio);
        }
    }

    @Transactional()
    public Boolean cancelarVenta(Venta venta) {
        return cancelarVenta(venta, false);
    }

    /**
     * @param facturaYaCanceladaEnSifen quien llama ya mando el evento de cancelacion de la factura y
     *                                  SIFEN lo acepto (cancelarFacturaLegal): aca no se reenvia.
     */
    @Transactional()
    public Boolean cancelarVenta(Venta venta, boolean facturaYaCanceladaEnSifen) {
        try {
            if (venta.getEstado() == VentaEstado.CANCELADA) {
                venta.setEstado(VentaEstado.CONCLUIDA);
            } else {
                venta.setEstado(VentaEstado.CANCELADA);
            }
            venta = this.save(venta);
            List<MovimientoCaja> movimientoCajaList = movimientoCajaService.findByTipoMovimientoAndReferencia(
                    PdvCajaTipoMovimiento.VENTA, venta.getCobro().getId(), venta.getSucursalId());
            for (MovimientoCaja mov : movimientoCajaList) {
                if (venta.getEstado() == VentaEstado.CANCELADA) {
                    mov.setActivo(false);
                } else {
                    mov.setActivo(true);
                }
                movimientoCajaService.save(mov);
            }
            List<VentaItem> ventaItemList = ventaItemService.findByVentaId(venta.getId(), venta.getSucursalId());
            for (VentaItem vi : ventaItemList) {
                MovimientoStock movStock = movimientoStockService
                        .findByTipoMovimientoAndReferenciaAndSucursalIdAndProductoId(TipoMovimiento.VENTA, vi.getId(),
                                vi.getSucursalId(), vi.getProducto().getId());
                if (movStock != null) {
                    if (venta.getEstado() == VentaEstado.CANCELADA) {
                        movStock.setEstado(false);
                    } else {
                        movStock.setEstado(true);
                    }
                    movStock = movimientoStockService.save(movStock);
                    // El desglose por lote sigue al movimiento: anulada, sus unidades vuelven al
                    // lote; reactivada, se vuelven a descontar. Igual que hace la filial.
                    movimientoStockLoteService.sincronizarEstado(movStock);
                }
            }
            // La venta con tarjeta sigue a la venta: cancelada, su cupon queda libre para otra; reactivada,
            // vuelve al estado que le corresponde por sus datos. Baja a la filial por central_filialN_pub.
            List<VentaTarjeta> tarjetasCambiadas = new ArrayList<>();
            for (VentaTarjeta vt : ventaTarjetaService.findAllByVentaIdAndSucursalId(venta.getId(),
                    venta.getSucursalId())) {
                String nuevo = estadoTarjetaParaVenta(vt, venta.getEstado(),
                        () -> ventaTarjetaService.cuponCompletadoEnOtra(vt));
                if ("PENDIENTE".equals(nuevo) && "CANCELADO".equals(vt.getEstado()) && tieneCupon(vt)) {
                    // Unico rastro de cuales se degradaron: un PENDIENTE con datos de cupon no se distingue
                    // de uno legitimo (#195).
                    log.warning("[venta_tarjeta] reactivar la venta " + venta.getId() + "/" + venta.getSucursalId()
                            + ": el cobro " + vt.getId() + " queda PENDIENTE porque su cupon ya esta COMPLETADO en otra venta");
                }
                if (!nuevo.equals(vt.getEstado())) {
                    vt.setEstado(nuevo);
                    ventaTarjetaService.save(vt);
                    tarjetasCambiadas.add(vt);
                }
            }
            Delivery delivery = venta.getDelivery();
            if (delivery != null) {
                if (venta.getEstado() == VentaEstado.CANCELADA) {
                    delivery.setEstado(DeliveryEstado.CANCELADO);
                } else {
                    delivery.setEstado(DeliveryEstado.CONCLUIDO);
                }
                deliveryService.save(delivery);
            }
            VentaCredito ventaCredito = ventaCreditoService.findByVentaIdAndSucId(venta.getId(), venta.getSucursalId());
            if (ventaCredito != null) {
                ventaCreditoService.cancelarVentaCredito(ventaCredito.getId(), ventaCredito.getSucursalId(), venta);
            }

            // Quien la cancelo o reactivo (V274.1). Antes de la baja de la factura, que puede mandar el evento a
            // SIFEN: si esto fallara despues, quedaria la factura cancelada en SIFEN y la venta no.
            ventaCancelacionRepository.save(new VentaCancelacion(venta, usuarioActual()));
            // Solo al cancelar. Reactivar no toca la factura: un documento cancelado en SIFEN no
            // revive, y antes este bloque volvia a mandar el evento de cancelacion.
            if (venta.getEstado() == VentaEstado.CANCELADA) {
                darDeBajaFactura(venta, facturaYaCanceladaEnSifen);
            }
            // Aviso por webhook (srv #587): en la misma TX; si falla el INSERT, la cancelacion sigue
            final Venta v = venta;
            if (eventoEmisor != null && eventoEmisor.encendido()) eventoEmisor.emitirProyeccionDe(v.getSucursalId(), com.franco.dev.eventos.EventosCentral.tipoCancelacion(v),
                    v.getEstado() == VentaEstado.CANCELADA ? "media" : "baja", usuarioActualId(), "venta/" + v.getId(),
                    () -> com.franco.dev.eventos.EventosCentral.ventaCancelada(v, tarjetasCambiadas, usuarioActual()),
                    () -> com.franco.dev.eventos.EventosCentral.atributosVentaCancelada(v));
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            throw new GraphQLException("No se pudo cancelar la venta");
        }
    }

    private com.franco.dev.domain.personas.Usuario usuarioActual() {
        try {
            return tesoreriaSecurityService.currentUsuario();
        } catch (Exception e) {
            return null;
        }
    }

    private Long usuarioActualId() {
        com.franco.dev.domain.personas.Usuario u = usuarioActual();
        return u != null ? u.getId() : null;
    }

    /** Que se hace con la factura legal de una venta que se cancela. */
    enum BajaFactura { INACTIVAR, CANCELAR_EN_SIFEN, DEJAR_ACTIVA }

    /**
     * La venta se cancela siempre; la factura queda inactiva solo si fiscalmente dejo de valer.
     * <p>
     * Papel: no hay nada en SIFEN, se inactiva. Electronica: manda el documento. CANCELADO ya esta;
     * RECHAZADO nunca valio; APROBADO hay que cancelarlo en SIFEN y recien si lo acepta se inactiva.
     * PENDIENTE o EN_LOTE (o sin documento en el central) todavia no se puede cancelar y SIFEN lo
     * puede aprobar despues: la factura queda activa, que es lo que es, y se resuelve desde el
     * listado de facturas (cancelarla una vez aprobada, o nota de credito pasadas las 48 h).
     * <p>
     * Antes se inactivaba siempre, tambien cuando SIFEN rechazaba el evento: quedaban facturas
     * vigentes en SIFEN que el sistema mostraba canceladas (#408).
     */
    static BajaFactura bajaDeFactura(boolean electronica, EstadoDE estadoDe, boolean yaCanceladaEnSifen) {
        if (!electronica || yaCanceladaEnSifen) return BajaFactura.INACTIVAR;
        if (estadoDe == EstadoDE.CANCELADO || estadoDe == EstadoDE.RECHAZADO) return BajaFactura.INACTIVAR;
        if (estadoDe == EstadoDE.APROBADO) return BajaFactura.CANCELAR_EN_SIFEN;
        return BajaFactura.DEJAR_ACTIVA;
    }

    /** La usan {@link #cancelarVenta} y el reintento (ReintentoCancelacionScheduler). */
    public void darDeBajaFactura(Venta venta, boolean yaCanceladaEnSifen) {
        FacturaLegal facturaLegal = facturaLegalService.findByVentaIdAndSucursalId(venta.getId(),
                venta.getSucursalId());
        if (facturaLegal == null) {
            return;
        }
        boolean electronica = facturaLegal.getCdc() != null && !facturaLegal.getCdc().isEmpty();
        EstadoDE estadoDe = null;
        if (electronica && !yaCanceladaEnSifen) {
            try {
                estadoDe = documentoElectronicoService
                        .findByFacturaLegalId(facturaLegal.getId(), facturaLegal.getSucursalId())
                        .map(DocumentoElectronico::getEstado).orElse(null);
            } catch (Exception e) {
                // Sin poder leer el documento no se sabe si la factura vale: queda activa.
                log.warning("No se pudo leer el documento electronico de la factura " + facturaLegal.getId()
                        + " (sucursal " + facturaLegal.getSucursalId() + "): " + e.getMessage());
            }
        }

        BajaFactura baja = bajaDeFactura(electronica, estadoDe, yaCanceladaEnSifen);
        if (baja == BajaFactura.CANCELAR_EN_SIFEN) {
            try {
                sifenEventoService.cancelarDE(facturaLegal.getCdc(), "Cancelación de venta");
                baja = BajaFactura.INACTIVAR;
            } catch (Exception e) {
                // No se frena la cancelacion de la venta, pero la factura sigue vigente en SIFEN.
                log.warning("SIFEN no acepto cancelar la factura " + facturaLegal.getId() + " (sucursal "
                        + facturaLegal.getSucursalId() + ", CDC " + facturaLegal.getCdc() + ") de la venta "
                        + venta.getId() + ": " + e.getMessage());
                baja = BajaFactura.DEJAR_ACTIVA;
            }
        }

        if (baja == BajaFactura.INACTIVAR) {
            facturaLegal.setActivo(false);
            facturaLegalService.save(facturaLegal);
        } else {
            log.warning("La venta " + venta.getId() + " (sucursal " + venta.getSucursalId()
                    + ") se cancela pero su factura " + facturaLegal.getId() + " queda ACTIVA: documento electronico "
                    + estadoDe + ", CDC " + facturaLegal.getCdc());
        }
    }

    /**
     * El estado de una venta con tarjeta cuando su venta se cancela o se reactiva.
     * <p>
     * Cancelada -> CANCELADO, sea cual sea el estado anterior: un COMPLETADO tambien, porque el cupon
     * de una venta cancelada tiene que quedar libre para cobrar otra (decidido 2026-09-28).
     * <p>
     * Reactivada -> lo que corresponde por los datos que la fila conserva, porque el estado anterior
     * no se guarda: con datos del cupon, COMPLETADO; sin cupon pero marcada sin conciliar,
     * NO_COMPLETADO; si no, PENDIENTE. Una fila que no estaba CANCELADO no se toca al reactivar.
     */
    static String estadoTarjetaParaVenta(VentaTarjeta vt, VentaEstado estadoVenta) {
        return estadoTarjetaParaVenta(vt, estadoVenta, () -> false);
    }

    /**
     * Como el de arriba, pero al reactivar no revive un cupon que mientras tanto se uso en otra venta
     * (#195): mientras esta estuvo cancelada su cupon quedo libre, y devolverla a COMPLETADO dejaba dos
     * cobros con el mismo cupon, que bajan al filial por la replica. En ese caso vuelve a PENDIENTE con
     * los datos del cupon conservados: el cajero la registra con su cupon real (o la deja sin conciliar)
     * desde el filial, que la valida.
     * <p>
     * El supplier se evalua solo cuando la respuesta iba a ser COMPLETADO: cancelar no consulta nada.
     */
    static String estadoTarjetaParaVenta(VentaTarjeta vt, VentaEstado estadoVenta,
                                         java.util.function.BooleanSupplier cuponUsadoEnOtra) {
        if (estadoVenta == VentaEstado.CANCELADA) return "CANCELADO";
        if (!"CANCELADO".equals(vt.getEstado())) return vt.getEstado();
        if (tieneCupon(vt)) return cuponUsadoEnOtra.getAsBoolean() ? "PENDIENTE" : "COMPLETADO";
        if (vt.getNoCompletadoEn() != null) return "NO_COMPLETADO";
        return "PENDIENTE";
    }

    private static boolean tieneCupon(VentaTarjeta vt) {
        return noVacio(vt.getCodigoAutorizacion()) || noVacio(vt.getNumeroBoleta())
                || noVacio(vt.getQrCrudo()) || vt.getMontoEscaneado() != null;
    }

    private static boolean noVacio(String s) {
        return s != null && !s.trim().isEmpty();
    }

    public List<VentaPorSucursal> ventaPorSucursal(String fechaInicio, String fechaFin) {
        LocalDateTime inicio = stringToDate(fechaInicio);
        LocalDateTime fin = ajustarFinRangoGrafico(fechaFin, stringToDate(fechaFin));
        List<Object[]> results = productoRepository.findTotalVentaPorSucursal(inicio, fin);
        List<VentaPorSucursal> list = new ArrayList<>();
        for (Object[] obj : results) {
            VentaPorSucursal dto = new VentaPorSucursal();
            dto.setSucId(obj[0] != null ? ((Number) obj[0]).longValue() : null);
            dto.setNombre(obj[1] != null ? String.valueOf(obj[1]) : "");
            dto.setTotal(obj[2] != null ? ((Number) obj[2]).doubleValue() : 0.0);
            dto.setCantidadVentas(obj[3] != null ? ((Number) obj[3]).doubleValue() : 0.0);
            list.add(dto);
        }
        return list;
    }

    public List<VentaPorCiudad> ventaPorCiudad(String fechaInicio, String fechaFin) {
        LocalDateTime inicio = stringToDate(fechaInicio);
        LocalDateTime fin = ajustarFinRangoGrafico(fechaFin, stringToDate(fechaFin));
        List<Object[]> results = productoRepository.findTotalVentaPorCiudad(inicio, fin);
        List<VentaPorCiudad> list = new ArrayList<>();
        for (Object[] obj : results) {
            VentaPorCiudad dto = new VentaPorCiudad();
            Long rawId = obj[0] != null ? ((Number) obj[0]).longValue() : null;
            dto.setCiudadId(rawId != null && rawId == -1L ? null : rawId);
            dto.setNombre(obj[1] != null ? String.valueOf(obj[1]) : "Sin Ciudad");
            dto.setTotal(obj[2] != null ? ((Number) obj[2]).doubleValue() : 0.0);
            dto.setCantidadVentas(obj[3] != null ? ((Number) obj[3]).doubleValue() : 0.0);
            list.add(dto);
        }
        return list;
    }

    public List<VentaPorSucursal> ventaPorSucursalAndUsuario(Long usuarioId, String inicio, String fin) {
        LocalDateTime fechaInicio = stringToDate(inicio);
        LocalDateTime fechaFin = stringToDate(fin);
        List<VentaPorSucursal> ventaPorSucursales = new ArrayList<>();
        List<Venta> ventas = repository.findByUsuarioIdAndCreadoEnBetweenOrderByIdDesc(usuarioId, fechaInicio,
                fechaFin);
        for (Venta v : ventas) {
            VentaPorSucursal vps = null;
            for (VentaPorSucursal vpsAux : ventaPorSucursales) {
                if (vpsAux.getSucId().equals(v.getSucursalId())) {
                    vps = vpsAux;
                }
            }
            if (vps == null) {
                vps = new VentaPorSucursal();
                vps.setSucId(v.getSucursalId());
                vps.setNombre("Sucursal " + v.getSucursalId());
                if (sucursalService != null) {
                    java.util.Optional<com.franco.dev.domain.empresarial.Sucursal> s = sucursalService
                            .findById(v.getSucursalId());
                    if (s.isPresent())
                        vps.setNombre(s.get().getNombre());
                }
                vps.setTotal(0.0);
                ventaPorSucursales.add(vps);
            }
            if (v.getEstado().equals(VentaEstado.CONCLUIDA)) {
                vps.setTotal(vps.getTotal() + v.getTotalGs());
            }
        }

        return ventaPorSucursales;
    }

    public List<VentaPorFuncionario> ventasPorFuncionario(String inicio, String fin, Long sucId, Long usuarioId) {
        LocalDateTime fechaInicio = stringToDate(inicio);
        LocalDateTime fechaFin = stringToDate(fin);
        List<Object[]> results;
        Pageable top100 = PageRequest.of(0, 100);
        if (sucId != null && usuarioId != null) {
            results = repository.getVentasPorFuncionario(fechaInicio, fechaFin, sucId, usuarioId, top100);
        } else if (sucId != null) {
            results = repository.getVentasPorFuncionarioBySucursal(fechaInicio, fechaFin, sucId, top100);
        } else if (usuarioId != null) {
            results = repository.getVentasPorFuncionarioByUsuario(fechaInicio, fechaFin, usuarioId, top100);
        } else {
            results = repository.getVentasPorFuncionarioAll(fechaInicio, fechaFin, top100);
        }
        List<VentaPorFuncionario> list = new ArrayList<>();

        for (Object[] obj : results) {
            VentaPorFuncionario vpf = new VentaPorFuncionario();
            vpf.setId(obj[0] != null ? ((Number) obj[0]).longValue() : null);
            vpf.setFuncionario(obj[1] != null ? String.valueOf(obj[1]) : "");
            vpf.setTotal(obj[2] != null ? ((Number) obj[2]).doubleValue() : 0.0);
            vpf.setCantidad(obj[3] != null ? ((Number) obj[3]).longValue() : 0L);

            // Fetch Sucursales
            if (sucId != null) {
                sucursalService.findById(sucId).ifPresent(s -> vpf.setSucursales(s.getNombre()));
            } else {
                List<String> sucursalIds = repository.findSucursalesByUsuario(vpf.getId(), fechaInicio, fechaFin);
                if (sucursalIds != null && !sucursalIds.isEmpty()) {
                    List<String> nombres = new ArrayList<>();
                    for (String sId : sucursalIds) {
                        try {
                            Long susIdLong = Long.parseLong(sId);
                            sucursalService.findById(susIdLong).ifPresent(s -> nombres.add(s.getNombre()));
                        } catch (Exception e) {
                        }
                    }
                    vpf.setSucursales(String.join(", ", nombres));
                }
            }
            list.add(vpf);
        }
        return list;
    }

    public Page<Venta> onSearch(Long idVenta, Long idCaja, Pageable pageable, Boolean asc, Long sucId, Long formaPago,
            VentaEstado estado, Boolean isDelivery, Long monedaId, Boolean conDescuento, Boolean conAumento) {
        return findWithFiltersCriteria(idVenta, idCaja, sucId, formaPago, estado, pageable, isDelivery, monedaId, asc,
                conDescuento, conAumento);
    }

    public Page<Venta> findWithFiltersCriteria(Long idVenta, Long id, Long sucId, Long formaPagoId, VentaEstado estado,
            Pageable pageable, Boolean isDelivery, Long monedaId, Boolean isAsc, Boolean conDescuento,
            Boolean conAumento) {
        // asc es opcional en el schema: sin asc, la mas reciente primero, como manda el desktop (#628).
        // Antes "isAsc == false" desempaquetaba el Boolean y con null daba NullPointerException.
        Sort sort = Boolean.TRUE.equals(isAsc) ? Sort.by("id").ascending() : Sort.by("id").descending();
        Pageable newPageable = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);

        return this.repository.findAll((root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            Join<Venta, PdvCaja> cajaJoin = root.join("caja", JoinType.INNER);

            // Add the predicates
            predicates.add(cb.equal(cajaJoin.get("id"), id));
            predicates.add(cb.equal(root.get("sucursalId"), sucId));

            if (idVenta != null) {
                predicates.add(cb.equal(root.get("id"), idVenta));
            }

            if (formaPagoId != null || monedaId != null || (conDescuento != null && conDescuento)
                    || (conAumento != null && conAumento)) {
                Subquery<Long> cobroDetalleSubquery = query.subquery(Long.class);
                Root<CobroDetalle> cobroDetalleRoot = cobroDetalleSubquery.from(CobroDetalle.class);

                List<Predicate> subqueryPredicates = new ArrayList<>();

                subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("cobro"), root.get("cobro")));
                subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("sucursalId"), root.get("sucursalId")));

                if (formaPagoId != null) {
                    subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("formaPago").get("id"), formaPagoId));
                }

                if (monedaId != null) {
                    subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("moneda").get("id"), monedaId));
                }

                if (conDescuento != null && conDescuento == true) {
                    subqueryPredicates.add(cb.isTrue(cobroDetalleRoot.get("descuento")));
                }

                if (conAumento != null && conAumento == true) {
                    subqueryPredicates.add(cb.isTrue(cobroDetalleRoot.get("aumento")));
                }

                cobroDetalleSubquery.select(cobroDetalleRoot.get("id"))
                        .where(subqueryPredicates.toArray(new Predicate[0]));

                predicates.add(cb.exists(cobroDetalleSubquery));
            }

            if (estado != null) {
                predicates.add(cb.equal(root.get("estado"), estado));
            }

            if (isDelivery != null) {
                Join<Venta, Delivery> deliveryJoin = root.join("delivery", JoinType.LEFT);
                if (isDelivery == true) {
                    predicates.add(cb.isNotNull(deliveryJoin.get("id")));
                } else {
                    predicates.add(cb.isNull(deliveryJoin.get("id")));
                }
            }

            // Combine predicates with AND
            return cb.and(predicates.toArray(new Predicate[0]));
        }, newPageable);
    }

    public List<com.franco.dev.domain.operaciones.VentaPorHora> ventasPorHora(String fecha, Long sucId) {
        java.time.LocalDate date = java.time.LocalDate.parse(fecha);
        LocalDateTime inicio = date.atStartOfDay();
        LocalDateTime fin = date.atTime(java.time.LocalTime.MAX);
        List<Object[]> results = sucId != null
                ? repository.ventasPorHora(inicio, fin, sucId)
                : repository.ventasPorHoraSinSucursal(inicio, fin);
        List<com.franco.dev.domain.operaciones.VentaPorHora> list = new ArrayList<>();
        for (Object[] obj : results) {
            com.franco.dev.domain.operaciones.VentaPorHora dto = new com.franco.dev.domain.operaciones.VentaPorHora();
            dto.setHora(obj[0] != null ? ((Number) obj[0]).intValue() : null);
            dto.setTotal(obj[1] != null ? ((Number) obj[1]).doubleValue() : 0.0);
            dto.setCantidad(obj[2] != null ? ((Number) obj[2]).longValue() : 0L);
            list.add(dto);
        }
        return list;
    }

    public List<com.franco.dev.domain.operaciones.VentaPorMes> ventasPorMes(Integer anio, Long sucId) {
        LocalDateTime inicio = LocalDateTime.of(anio, 1, 1, 0, 0);
        LocalDateTime fin = LocalDateTime.of(anio, 12, 31, 23, 59, 59);
        List<Object[]> results = sucId != null
                ? repository.ventasPorMes(inicio, fin, sucId)
                : repository.ventasPorMesSinSucursal(inicio, fin);
        List<com.franco.dev.domain.operaciones.VentaPorMes> list = new ArrayList<>();
        for (Object[] obj : results) {
            com.franco.dev.domain.operaciones.VentaPorMes dto = new com.franco.dev.domain.operaciones.VentaPorMes();
            dto.setMes(obj[0] != null ? ((Number) obj[0]).intValue() : null);
            dto.setTotal(obj[1] != null ? ((Number) obj[1]).doubleValue() : 0.0);
            dto.setCantidad(obj[2] != null ? ((Number) obj[2]).longValue() : 0L);
            dto.setEfvo(obj[3] != null ? ((Number) obj[3]).doubleValue() : 0.0);
            dto.setTarjeta(obj[4] != null ? ((Number) obj[4]).doubleValue() : 0.0);
            dto.setOtros(obj[5] != null ? ((Number) obj[5]).doubleValue() : 0.0);
            list.add(dto);
        }
        return list;
    }

    public Page<Venta> onGenericSearch(Long idVenta, Long idCaja, Pageable pageable, Boolean asc, Long sucId,
            Long formaPago,
            VentaEstado estado, Boolean isDelivery, Long monedaId, Boolean conDescuento, Boolean conAumento,
            Boolean conObservacion, Long clienteId, String fechaInicio, String fechaFin) {
        return findWithGenericFiltersCriteria(idVenta, idCaja, sucId, formaPago, estado, pageable, isDelivery, monedaId,
                asc,
                conDescuento, conAumento, conObservacion, clienteId, fechaInicio, fechaFin);
    }

    /**
     * Orden de la lista de ventas (ventasGenericFilter).
     *
     * Sin rango de fechas, por nro. de venta: es la busqueda por numero en todo el historico. Al
     * filtrar por nro. todas las filas comparten el id (la PK es compuesta: id + sucursal_id), por eso
     * se desempata por creadoEn desc para que la mas reciente quede primera; sucursalId cierra el orden
     * para que la paginacion sea determinista.
     *
     * Con rango de fechas, por fecha (#636): ordenar por id obligaba a PostgreSQL a recorrer venta_pk
     * hacia atras descartando todas las ventas mas nuevas que el rango (marzo 2024: 983 ms y 2,8 M filas
     * descartadas; por fecha, 0,16 ms con idx_venta_creado_en o idx_venta_sucursal_creado_en). Sin
     * nullsLast: haria que el indice no sirva para ordenar, y dentro del rango creado_en nunca es nulo.
     */
    static Sort ordenListaVentas(Boolean isAsc, boolean conRangoDeFechas) {
        boolean asc = isAsc == Boolean.TRUE;
        if (conRangoDeFechas) {
            return asc
                    ? Sort.by(Sort.Order.asc("creadoEn"), Sort.Order.asc("id"), Sort.Order.asc("sucursalId"))
                    : Sort.by(Sort.Order.desc("creadoEn"), Sort.Order.desc("id"), Sort.Order.desc("sucursalId"));
        }
        return asc
                ? Sort.by(Sort.Order.asc("id"), Sort.Order.desc("creadoEn").nullsLast(),
                        Sort.Order.desc("sucursalId"))
                : Sort.by(Sort.Order.desc("id"), Sort.Order.desc("creadoEn").nullsLast(),
                        Sort.Order.desc("sucursalId"));
    }

    public Page<Venta> findWithGenericFiltersCriteria(Long idVenta, Long id, Long sucId, Long formaPagoId,
            VentaEstado estado,
            Pageable pageable, Boolean isDelivery, Long monedaId, Boolean isAsc, Boolean conDescuento,
            Boolean conAumento, Boolean conObservacion, Long clienteId, String fechaInicio, String fechaFin) {
        Pageable newPageable = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                ordenListaVentas(isAsc, fechaInicio != null && fechaFin != null));

        return this.repository.findAll((root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            // Add the predicates
            if (id != null) {
                Join<Venta, PdvCaja> cajaJoin = root.join("caja", JoinType.INNER);
                predicates.add(cb.equal(cajaJoin.get("id"), id));
            }

            if (sucId != null) {
                predicates.add(cb.equal(root.get("sucursalId"), sucId));
            }

            if (idVenta != null) {
                predicates.add(cb.equal(root.get("id"), idVenta));
            }

            if (clienteId != null) {
                predicates.add(cb.equal(root.get("cliente").get("id"), clienteId));
            }

            if (fechaInicio != null && fechaFin != null) {
                LocalDateTime start = stringToDate(fechaInicio);
                LocalDateTime end = stringToFinDeRango(fechaFin);
                predicates.add(cb.between(root.get("creadoEn"), start, end));
            }

            if (formaPagoId != null || monedaId != null || (conDescuento != null && conDescuento)
                    || (conAumento != null && conAumento)) {
                Subquery<Long> cobroDetalleSubquery = query.subquery(Long.class);
                Root<CobroDetalle> cobroDetalleRoot = cobroDetalleSubquery.from(CobroDetalle.class);

                List<Predicate> subqueryPredicates = new ArrayList<>();

                subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("cobro"), root.get("cobro")));
                subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("sucursalId"), root.get("sucursalId")));

                if (formaPagoId != null) {
                    subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("formaPago").get("id"), formaPagoId));
                }

                if (monedaId != null) {
                    subqueryPredicates.add(cb.equal(cobroDetalleRoot.get("moneda").get("id"), monedaId));
                }

                if (conDescuento != null && conDescuento == true) {
                    subqueryPredicates.add(cb.isTrue(cobroDetalleRoot.get("descuento")));
                }

                if (conAumento != null && conAumento == true) {
                    subqueryPredicates.add(cb.isTrue(cobroDetalleRoot.get("aumento")));
                }

                cobroDetalleSubquery.select(cobroDetalleRoot.get("id"))
                        .where(subqueryPredicates.toArray(new Predicate[0]));

                predicates.add(cb.exists(cobroDetalleSubquery));
            }

            if (estado != null) {
                predicates.add(cb.equal(root.get("estado"), estado));
            }

            if (isDelivery != null) {
                Join<Venta, Delivery> deliveryJoin = root.join("delivery", JoinType.LEFT);
                if (isDelivery == true) {
                    predicates.add(cb.isNotNull(deliveryJoin.get("id")));
                } else {
                    predicates.add(cb.isNull(deliveryJoin.get("id")));
                }
            }

            if (conObservacion != null && conObservacion == true) {
                Subquery<Long> ventaObservacionSubquery = query.subquery(Long.class);
                Root<VentaObservacion> ventaObservacionRoot = ventaObservacionSubquery.from(VentaObservacion.class);

                ventaObservacionSubquery.select(ventaObservacionRoot.get("id"))
                        .where(cb.equal(ventaObservacionRoot.get("venta"), root));

                predicates.add(cb.exists(ventaObservacionSubquery));
            }

            // Combine predicates with AND
            return cb.and(predicates.toArray(new Predicate[0]));
        }, newPageable);
    }

    /**
     * Lucro por funcionario. Una lista de sucursales nula, vacía o que solo trae {@code null} (lo que
     * manda «Todas» en el desktop) no filtra por sucursal (#615): antes {@code [null]} llegaba a la
     * consulta como {@code IN (NULL)} y el reporte salía vacío.
     */
    public List<LucroPorFuncionarioDto> findLucroPorFuncionarios(String inicio, String fin, List<Long> sucIdList,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId) {
        return findLucroPorFuncionarios(inicio, fin, sucIdList, usuarioIdList, productoIdList, subfamiliaId,
                familiaId, null);
    }

    /**
     * Igual, en {@code salida} (#745). {@code null} = la moneda de la empresa: la consulta de siempre.
     * En otra moneda cada venta se convierte con su cotización y el costo es el real en esa moneda
     * (ver {@link com.franco.dev.repository.operaciones.LucroEnMonedaSql}).
     */
    public List<LucroPorFuncionarioDto> findLucroPorFuncionarios(String inicio, String fin, List<Long> sucIdList,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId,
            MonedaDeSalida salida) {
        List<Long> sucursales = idsSinNulos(sucIdList);
        List<Long> usuarios = idsSinNulos(usuarioIdList);
        List<Long> productos = idsSinNulos(productoIdList);

        boolean filtrarSucursal = !sucursales.isEmpty();
        boolean filtrarUsuario = !usuarios.isEmpty();
        boolean filtrarProducto = !productos.isEmpty();

        // Hibernate no acepta un IN vacío: sin filtro va un relleno que el flag deja sin efecto.
        List<Object[]> rows = salida == null
                ? ventaItemRepository.findLucroPorFuncionarioNative(
                        filtrarSucursal ? sucursales : Arrays.asList(-1L),
                        stringToDate(inicio),
                        stringToDate(fin),
                        filtrarUsuario ? usuarios : Arrays.asList(-1L),
                        filtrarProducto ? productos : Arrays.asList(-1L),
                        subfamiliaId,
                        familiaId,
                        filtrarSucursal,
                        filtrarUsuario,
                        filtrarProducto)
                : ventaItemRepository.findLucroPorFuncionarioEnMoneda(
                        salida.getMonedaId(), salida.getCosteoDesde(), salida.getPartida(),
                        filtrarSucursal ? sucursales : Arrays.asList(-1L),
                        stringToDate(inicio),
                        stringToDate(fin),
                        filtrarUsuario ? usuarios : Arrays.asList(-1L),
                        filtrarProducto ? productos : Arrays.asList(-1L),
                        subfamiliaId,
                        familiaId,
                        filtrarSucursal,
                        filtrarUsuario,
                        filtrarProducto);
        if (salida != null) {
            // Columna 7: ventas sin cotización. Cada venta es de un solo funcionario: la suma es exacta.
            long sinCotizacion = 0;
            for (Object[] row : rows) {
                sinCotizacion += row.length > 7 && row[7] != null ? ((Number) row[7]).longValue() : 0L;
            }
            salida.exigirCotizaciones(sinCotizacion);
        }
        int decimales = salida != null ? salida.getDecimales() : 0;

        List<LucroPorFuncionarioDto> result = new ArrayList<>();
        for (Object[] row : rows) {
            LucroPorFuncionarioDto dto = new LucroPorFuncionarioDto();
            dto.setUsuarioId(row[0] != null ? ((Number) row[0]).longValue() : null);
            dto.setNombreFuncionario(row[1] != null ? row[1].toString() : "");
            dto.setCostoTotal(row[2] != null ? ((Number) row[2]).doubleValue() : 0.0);
            dto.setCantidad(row[3] != null ? ((Number) row[3]).doubleValue() : 0.0);
            dto.setTotalVenta(row[4] != null ? ((Number) row[4]).doubleValue() : 0.0);
            dto.setTotalDescuento(row[5] != null ? ((Number) row[5]).doubleValue() : 0.0);
            dto.setTotalAumento(row[6] != null ? ((Number) row[6]).doubleValue() : 0.0);
            result.add(dto);
        }

        for (LucroPorFuncionarioDto dto : result) {
            if (dto.getCantidad() != null && dto.getCantidad() > 0) {
                dto.setCostoUnitario(dto.getCostoTotal() / dto.getCantidad());

                if (dto.getTotalVenta() > 0 && dto.getCantidad() > 0) {
                    dto.setVentaMedia(dto.getTotalVenta() / dto.getCantidad());
                } else {
                    dto.setVentaMedia(0.0);
                }

                if (dto.getTotalDescuento() != null) {
                    dto.setTotalDescuento(MonedaDeSalida.redondear(dto.getTotalDescuento(), decimales));
                }
                if (dto.getTotalAumento() != null) {
                    dto.setTotalAumento(MonedaDeSalida.redondear(dto.getTotalAumento(), decimales));
                }

                dto.setLucro(MonedaDeSalida.redondear(dto.getTotalVenta() - dto.getCostoTotal()
                        - (dto.getTotalDescuento() != null ? dto.getTotalDescuento() : 0.0)
                        + (dto.getTotalAumento() != null ? dto.getTotalAumento() : 0.0), decimales));

                if (dto.getCostoTotal() > 0) {
                    dto.setMargen((dto.getLucro() / dto.getCostoTotal()) * 100);
                } else {
                    dto.setMargen(0.0);
                }

                if (dto.getTotalVenta() > 0) {
                    dto.setPercent((dto.getLucro() / dto.getTotalVenta()) * 100);
                } else {
                    dto.setPercent(0.0);
                }
            } else {
                dto.setCostoUnitario(0.0);
                dto.setVentaMedia(0.0);
                dto.setLucro(0.0);
                dto.setMargen(0.0);
                dto.setPercent(0.0);
            }
        }

        result.sort((dto1, dto2) -> dto2.getTotalVenta().compareTo(dto1.getTotalVenta()));
        return result;
    }

    private static List<Long> idsSinNulos(List<Long> ids) {
        if (ids == null) {
            return new ArrayList<>();
        }
        List<Long> r = new ArrayList<>();
        for (Long id : ids) {
            if (id != null && !r.contains(id)) {
                r.add(id);
            }
        }
        return r;
    }
}

// dropdown de moneda no aparece (revisar porque)