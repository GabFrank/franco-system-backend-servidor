package com.franco.dev.service.operaciones;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.dto.StockPorTipoMovimientoDto;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.operaciones.MovimientoStock;
import com.franco.dev.domain.operaciones.dto.CantidadSugeridaPorSucursalDto;
import com.franco.dev.domain.operaciones.dto.ComprasPorSucursalDto;
import com.franco.dev.domain.operaciones.dto.VentasPorSucursalDto;
import com.franco.dev.domain.operaciones.dto.StockPorSucursalDto;
import com.franco.dev.domain.operaciones.TransferenciaItem;
import com.franco.dev.domain.operaciones.TransferenciaItemLote;
import com.franco.dev.domain.operaciones.dto.ProductoSaldoDto;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.domain.operaciones.enums.TipoMovimiento;
import com.franco.dev.domain.operaciones.enums.TransferenciaEstado;
import com.franco.dev.repository.operaciones.MovimientoStockRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.configuraciones.ModificacionService;
import com.franco.dev.service.empresarial.SucursalService;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
@AllArgsConstructor
public class MovimientoStockService extends CrudService<MovimientoStock, MovimientoStockRepository, EmbebedPrimaryKey> {
    private final MovimientoStockRepository repository;

    @Autowired
    private final ModificacionService modificacionService;

    @Autowired
    private SucursalService sucursalService;

    @Autowired
    private MovimientoStockLoteService movimientoStockLoteService;

    @Autowired
    private LoteFefoService loteFefoService;

    @Autowired
    private TransferenciaItemLoteService transferenciaItemLoteService;

    /** Listados de saldos del control de inventario: una sola suma por pagina (#676). */
    @Autowired
    private SaldoInventarioConsulta saldoInventarioConsulta;

    @Override
    public MovimientoStockRepository getRepository() {
        return repository;
    }

    public Double stockByProductoIdAndSucursalId(Long proId, Long sucId) {
        Float stock = repository.stockByProductoIdAndSucursalId(proId, sucId);
        if (stock == null)
            stock = Float.valueOf(0);
        return Double.valueOf(stock);
    }

    /** Stock de cada producto en la sucursal; los que no tienen movimientos quedan fuera (stock cero). */
    public Map<Long, Double> stockPorProductosEnSucursal(List<Long> productoIds, Long sucursalId) {
        Map<Long, Double> stock = new HashMap<>();
        if (productoIds == null || productoIds.isEmpty() || sucursalId == null) return stock;
        for (Object[] fila : repository.stockPorProductosEnSucursal(productoIds, sucursalId)) {
            if (fila[0] == null || fila[1] == null) continue;
            stock.put(((Number) fila[0]).longValue(), ((Number) fila[1]).doubleValue());
        }
        return stock;
    }

    /**
     * Existencia del producto en cada sucursal, en una sola consulta.
     *
     * Las sucursales sin movimientos no vienen en el resultado: no hay filas
     * que sumar. El llamador decide como mostrarlas — cero, normalmente.
     */
    public List<StockPorSucursalDto> stockPorSucursales(Long proId) {
        return repository.stockPorSucursales(proId);
    }

    /**
     * Los insumos de la cantidad sugerida del producto en cada sucursal, en DOS consultas.
     *
     * El diálogo de ítem de compra necesita, por sucursal, cuanto se vendio y cuantas compras hubo
     * entre que fechas. Hasta ahora los sacaba bajandose los movimientos: dos requests encadenados
     * por sucursal —el de ventas recien salia cuando volvia el de compras—, cada uno con
     * {@code size: 1000}. Con 10 distribuciones eran 20 idas y vueltas y decenas de miles de filas
     * al navegador para terminar en cuatro numeros por fila.
     *
     * Son dos consultas y no una con {@code CASE} adentro de los agregados a proposito:
     * {@code tipo_movimiento} es un enum de Postgres, y un {@code SUM(case ...)} proyectado a un
     * DTO deja el tipo de retorno —{@code Double} o {@code BigDecimal}— a merced de como lo infiera
     * Hibernate. Lo que habia que bajar son los requests HTTP, no las consultas: las dos salen en
     * el mismo request y usan el mismo indice.
     *
     * A diferencia de {@code findByFilters}, que es lo que usaba el cliente, acá se filtra
     * {@code estado = true}: una venta cancelada o una transferencia rechazada no son consumo.
     *
     * Una sucursal sin movimientos en el rango no vuelve en la lista —no hay filas que agrupar—;
     * el llamador la muestra en cero.
     */
    public List<CantidadSugeridaPorSucursalDto> cantidadSugeridaPorSucursales(Long productoId,
            LocalDateTime inicio, LocalDateTime fin, List<Long> sucursalList) {
        Map<Long, CantidadSugeridaPorSucursalDto> porSucursal = new TreeMap<>();

        for (VentasPorSucursalDto fila : repository.ventasPorSucursal(productoId, inicio, fin, sucursalList)) {
            filaDe(porSucursal, fila.getSucursalId())
                    .setTotalVentas(fila.getTotalVentas() != null ? fila.getTotalVentas() : 0.0);
        }

        for (ComprasPorSucursalDto fila : repository.comprasPorSucursal(productoId, inicio, fin, sucursalList)) {
            CantidadSugeridaPorSucursalDto destino = filaDe(porSucursal, fila.getSucursalId());
            destino.setCantidadCompras(fila.getCantidadCompras() != null ? fila.getCantidadCompras() : 0L);
            destino.setPrimeraCompra(fila.getPrimeraCompra());
            destino.setUltimaCompra(fila.getUltimaCompra());
        }

        return new ArrayList<>(porSucursal.values());
    }

    /**
     * La fila de esa sucursal, creandola en cero si todavia no esta. Una sucursal puede venir en
     * una sola de las dos consultas —vendio pero no compro, o al reves— y en ese caso el otro lado
     * vale cero, no null: es lo que el cliente espera para hacer la cuenta.
     */
    private CantidadSugeridaPorSucursalDto filaDe(Map<Long, CantidadSugeridaPorSucursalDto> acc, Long sucursalId) {
        return acc.computeIfAbsent(sucursalId,
                id -> new CantidadSugeridaPorSucursalDto(id, 0.0, 0L, null, null));
    }

    public Double stockByProductoId(Long proId) {
        return sumarStockDeSucursales(proId, null);
    }

    public Double stockByProductoIdExcluyendoNombresSucursal(Long proId, List<String> nombresExcluidos) {
        return sumarStockDeSucursales(proId, nombresExcluidos);
    }

    /**
     * Suma solo las sucursales con stock del signo pedido (el cero no entra en ninguno): la cantidad
     * del reporte de productos con el filtro POSITIVO/NEGATIVO, que trae los productos con alguna
     * sucursal de ese signo. El signo se mira en el {@code double} de cada sucursal, antes del
     * redondeo a {@code Float} que se conserva de {@link #sumarStockDeSucursales}.
     */
    public Double stockDelSignoExcluyendoNombresSucursal(Long proId, boolean positivo, List<String> nombresExcluidos) {
        Set<Long> sucursalesQueCuentan = sucursalService.findAll2().stream()
                .filter(s -> nombresExcluidos.stream().noneMatch(nombre -> nombre.equalsIgnoreCase(s.getNombre())))
                .map(Sucursal::getId)
                .collect(Collectors.toSet());

        double total = 0.0;
        for (StockPorSucursalDto fila : repository.stockPorSucursales(proId)) {
            Double cantidad = fila.getCantidad();
            if (cantidad == null || !sucursalesQueCuentan.contains(fila.getSucursalId())) {
                continue;
            }
            if (positivo ? cantidad > 0 : cantidad < 0) {
                total += cantidad.floatValue();
            }
        }
        return total;
    }

    /**
     * Existencia total del producto, sumando el desglose por sucursal de UNA consulta agrupada.
     *
     * Antes esto era un bucle que preguntaba {@code stockByProductoIdAndSucursalId} una vez por
     * sucursal: con 31 sucursales en la tabla eran 31 consultas por producto, y {@code findAll2()}
     * se repetía en cada vuelta del caller. Donde más pesaba era al finalizar una recepción física
     * ({@code CostosPorProductoService.aplicarCostoCompra} llama acá una vez por ítem recibido):
     * una recepción de 101 ítems disparaba 3.131 consultas dentro de la transacción de cierre.
     *
     * El total no cambia. Se conservan a propósito las dos rarezas del bucle viejo:
     *
     * - Una sucursal sin movimientos vale cero. No vuelve en el GROUP BY —no hay filas que sumar—
     *   y sumar cero es lo mismo que no sumarla.
     * - Los movimientos de una sucursal que no está en la tabla no cuentan. El bucle nunca los
     *   preguntaba porque iteraba sobre {@code findAll2()}; la consulta agrupada sí los trae, así
     *   que hay que filtrarlos o el total sube.
     *
     * También se conserva el redondeo: cada subtotal pasaba por {@code Float} (la firma del
     * repositorio devuelve {@code Float}) antes de ensancharse a {@code double}. Ese redondeo entra
     * en el denominador del costo medio, y acá el objetivo era sacar consultas, no mover números.
     */
    private Double sumarStockDeSucursales(Long proId, List<String> nombresExcluidos) {
        Set<Long> sucursalesQueCuentan = sucursalService.findAll2().stream()
                .filter(s -> nombresExcluidos == null || nombresExcluidos.stream()
                        .noneMatch(nombre -> nombre.equalsIgnoreCase(s.getNombre())))
                .map(Sucursal::getId)
                .collect(Collectors.toSet());

        double finalStock = 0.0;
        for (StockPorSucursalDto fila : repository.stockPorSucursales(proId)) {
            if (fila.getCantidad() == null || !sucursalesQueCuentan.contains(fila.getSucursalId())) {
                continue;
            }
            finalStock += fila.getCantidad().floatValue();
        }
        return finalStock;
    }

    public Double stockByProductoIdExecptMovStockId(Long proId, Long movId, Long sucId) {
        Float stock = repository.stockByProductoIdExeptMovimientoId(proId, movId, sucId);
        return Double.valueOf(stock != null ? stock : 0);
    }

    public Double stockByProductoIdAndSucursalIdAntesDeFecha(Long proId, Long sucId, LocalDateTime fecha) {
        Float stock = repository.stockByProductoIdAndSucursalIdAntesDeFecha(proId, sucId, fecha);
        return Double.valueOf(stock != null ? stock : 0);
    }

    public Page<MovimientoStock> findMovimientoStockWithFilters(LocalDateTime inicio,
            LocalDateTime fin,
            List<Long> sucursalList,
            Long productoId,
            List<TipoMovimiento> tipoMovimientoList,
            Long usuarioId,
            Pageable pageable) {
        List<String> stringEnum = null;
        if (tipoMovimientoList != null) {
            stringEnum = tipoMovimientoList.stream()
                    .map(Enum::name)
                    .collect(Collectors.toList());
        }

        return repository.findByFilters(inicio, fin, sucursalList, productoId, stringEnum, usuarioId, pageable);
    }

    @Override
    @Transactional
    public MovimientoStock save(MovimientoStock entity) {
        boolean esNuevo = entity.getId() == null;
        if (esNuevo) {
            entity.setCreadoEn(LocalDateTime.now());
            entity.setId(repository.siguienteId());
        }
        // Lo que había antes, para el historial de un ajuste editado (antes se comparaba el movimiento consigo mismo).
        MovimientoStock anterior = !esNuevo && entity.getTipoMovimiento() == TipoMovimiento.AJUSTE
                ? ModificacionService.copiaParaAuditoria(repository.findById(
                        new com.franco.dev.domain.EmbebedPrimaryKey(entity.getId(), entity.getSucursalId())).orElse(null))
                : null;
        MovimientoStock e = super.save(entity);

        if (e != null && e.getTipoMovimiento() == TipoMovimiento.AJUSTE) {
            try {
                if (esNuevo) {
                    modificacionService.registrarInsercion(e, "AJUSTE_STOCK", "operaciones", "movimiento_stock");
                } else {
                    modificacionService.registrarActualizacion(anterior, e, "AJUSTE_STOCK", "operaciones",
                            "movimiento_stock");
                }
            } catch (Exception ex) {
                log.warning("Error registrando auditoría de ajuste de stock: " + ex.getMessage());
            }
        }

        return e;
    }

    @Override
    public Boolean delete(MovimientoStock entity) {
        Boolean ok = super.delete(entity);
        return ok;
    }

    public List<MovimientoStock> ultimosMovimientos(Long proId, TipoMovimiento tm, Integer limit) {
        if (tm == null) {
            tm = TipoMovimiento.COMPRA;
        }
        if (limit < 1) {
            limit = 1;
        }
        return repository.ultimosMovimientosPorProductoId(proId, tm.toString(), limit);
    }

    public List<MovimientoStock> findByTipoMovimientoAndReferenciaAndSucursalId(TipoMovimiento tipoMovimiento,
            Long referencia, Long sucId) {
        return repository.findByTipoMovimientoAndReferenciaAndSucursalId(tipoMovimiento, referencia, sucId);
    }

    public MovimientoStock findByTipoMovimientoAndReferenciaAndSucursalIdAndProductoId(TipoMovimiento tipoMovimiento,
            Long referencia, Long sucId, Long proId) {
        List<MovimientoStock> movimientoStockList = repository
                .findByTipoMovimientoAndReferenciaAndSucursalIdAndProductoId(tipoMovimiento, referencia, sucId, proId);
        if (movimientoStockList == null || movimientoStockList.isEmpty()) {
            return null;
        }
        if (movimientoStockList.size() > 1) {
            // Delete duplicates, keep the first one
            for (int i = 1; i < movimientoStockList.size(); i++) {
                try {
                    repository.delete(movimientoStockList.get(i));
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }
        return movimientoStockList.get(0);
    }

    public List<MovimientoStock> findListByTipoMovimientoAndReferenciaEstadoTrue(TipoMovimiento tipoMovimiento,
            Long referencia) {
        return repository.findByTipoMovimientoAndReferenciaAndEstadoTrue(tipoMovimiento, referencia);
    }

    public List<MovimientoStock> findByDate(String inicio, String fin) {
        return repository.findByDate(inicio, fin);
    }

    public Double findStockWithFilters(LocalDateTime inicio,
            LocalDateTime fin,
            List<Long> sucursalList,
            Long productoId,
            List<TipoMovimiento> tipoMovimientoList,
            Long usuarioId) {
        List<String> stringEnum = null;
        if (tipoMovimientoList != null) {
            stringEnum = tipoMovimientoList.stream()
                    .map(Enum::name)
                    .collect(Collectors.toList());
        }
        Double stock = repository.findStockWithFilters(inicio, fin, sucursalList, productoId, stringEnum, usuarioId);
        return stock == null ? 0 : stock;
    }

    public List<StockPorTipoMovimientoDto> findStockPorTipoMovimiento(LocalDateTime inicio,
            LocalDateTime fin,
            List<Long> sucursalList,
            Long productoId,
            List<TipoMovimiento> tipoMovimientoList,
            Long usuarioId) {
        List<String> stringEnum = null;
        if (tipoMovimientoList != null) {
            stringEnum = tipoMovimientoList.stream()
                    .map(Enum::name)
                    .collect(Collectors.toList());
        }
        return repository.findStockPorTipoMovimiento(inicio, fin, sucursalList, productoId, stringEnum, usuarioId);
    }

    @Transactional
    public List<MovimientoStock> createMovimientoFromTransferenciaItem(TransferenciaItem e) {
        // Antes de tocar ningún movimiento: la salida se vuelve a repartir por lote en cada etapa, y
        // si el lock se pidiera recién al repartir, esta transacción esperaría con la fila de la
        // salida ya tomada (#463).
        if (Boolean.TRUE.equals(e.getPresentacionPreTransferencia().getProducto().getLote())) {
            loteFefoService.bloquearSaldo(e.getTransferencia().getSucursalOrigen().getId());
        }
        TransferenciaItem finalE = e;
        MovimientoStock movimientoStockSalida = findByTipoMovimientoAndReferenciaAndSucursalIdAndProductoId(
                TipoMovimiento.TRANSFERENCIA,
                finalE.getId(),
                finalE.getTransferencia().getSucursalOrigen().getId(),
                finalE.getPresentacionPreTransferencia().getProducto().getId());
        MovimientoStock movimientoStockEntrada = findByTipoMovimientoAndReferenciaAndSucursalIdAndProductoId(
                TipoMovimiento.TRANSFERENCIA,
                finalE.getId(),
                finalE.getTransferencia().getSucursalDestino().getId(),
                finalE.getPresentacionPreTransferencia().getProducto().getId());
        Boolean esRechazado = false;
        esRechazado = e.getMotivoRechazoPreparacion() != null || e.getMotivoRechazoPreTransferencia() != null
                || e.getMotivoRechazoRecepcion() != null || e.getMotivoRechazoTransporte() != null;
        MovimientoStock ms = null;

        // Un ítem rechazado sin cantidad o presentación en la etapa (des-verificado y rechazado después)
        // no mueve stock: su movimiento queda inactivo y no se crea uno nuevo (#474).
        switch (e.getTransferencia().getEtapa()) {
            case PREPARACION_MERCADERIA:
                if (e.getCantidadPreparacion() == null || e.getPresentacionPreparacion() == null) {
                    movimientoStockSalida = sinCantidad(e, esRechazado, movimientoStockSalida, "preparacion");
                    break;
                }
                ms = movimientoStockSalida != null ? movimientoStockSalida : new MovimientoStock();
                ms.setEstado(!esRechazado);
                ms.setSucursalId(e.getTransferencia().getSucursalOrigen().getId());
                ms.setCantidad(e.getCantidadPreparacion() * e.getPresentacionPreparacion().getCantidad() * -1);
                ms.setProducto(e.getPresentacionPreparacion().getProducto());
                ms.setReferencia(e.getId());
                ms.setTipoMovimiento(TipoMovimiento.TRANSFERENCIA);
                ms.setCreadoEn(LocalDateTime.now());
                ms.setUsuario(e.getUsuario());
                movimientoStockSalida = save(ms);
                break;
            case RECEPCION_EN_VERIFICACION:
                if (e.getCantidadRecepcion() == null || e.getPresentacionRecepcion() == null) {
                    movimientoStockEntrada = sinCantidad(e, esRechazado, movimientoStockEntrada, "recepcion");
                } else {
                    ms = movimientoStockEntrada != null ? movimientoStockEntrada : new MovimientoStock();
                    ms.setEstado(!esRechazado);
                    ms.setSucursalId(e.getTransferencia().getSucursalDestino().getId());
                    ms.setCantidad(e.getCantidadRecepcion() * e.getPresentacionRecepcion().getCantidad());
                    ms.setProducto(e.getPresentacionRecepcion().getProducto());
                    ms.setReferencia(e.getId());
                    ms.setTipoMovimiento(TipoMovimiento.TRANSFERENCIA);
                    ms.setCreadoEn(LocalDateTime.now());
                    ms.setUsuario(e.getUsuario());
                    movimientoStockEntrada = save(ms);
                }
                if (movimientoStockSalida != null) {
                    movimientoStockSalida.setEstado(!esRechazado);
                    movimientoStockSalida = save(movimientoStockSalida);
                }
                break;
            case TRANSPORTE_VERIFICACION:
                // Sin salida, transporte nunca generó movimiento: se sigue salteando como antes.
                if (movimientoStockSalida == null) {
                    break;
                }
                if (e.getCantidadTransporte() == null || e.getPresentacionTransporte() == null) {
                    movimientoStockSalida = sinCantidad(e, esRechazado, movimientoStockSalida, "transporte");
                } else {
                    ms = movimientoStockSalida;
                    ms.setCantidad(e.getCantidadTransporte() * e.getPresentacionTransporte().getCantidad() * -1);
                    ms.setProducto(e.getPresentacionTransporte().getProducto());
                    ms.setEstado(!esRechazado);
                    movimientoStockSalida = save(ms);
                }
                break;
        }

        if (e.getTransferencia().getEstado() == TransferenciaEstado.CANCELADA) {
            if (movimientoStockSalida != null) {
                movimientoStockSalida.setEstado(false);
                save(movimientoStockSalida);
            }
            if (movimientoStockEntrada != null) {
                movimientoStockEntrada.setEstado(false);
                save(movimientoStockEntrada);
            }
        }

        // Desglose por lote. Solo para productos con control de lote: el resto del flujo queda
        // exactamente igual que antes.
        desglosarTransferenciaPorLote(e, movimientoStockSalida, movimientoStockEntrada);

        List<MovimientoStock> res = new ArrayList<>();
        res.add(movimientoStockSalida);
        res.add(movimientoStockEntrada);
        return res;
    }

    /**
     * Sin rechazo, una etapa sin cantidad es un ítem sin verificar: se corta como antes cortaba la
     * NullPointerException, para que un avance de etapa no lo deje pasar sin mover stock.
     */
    private MovimientoStock sinCantidad(TransferenciaItem e, boolean esRechazado, MovimientoStock ms, String etapa) {
        if (!esRechazado) {
            throw new GraphQLException("El item " + e.getId() + " no tiene cantidad verificada en " + etapa
                    + ": verificalo o rechazalo antes de seguir.");
        }
        if (ms == null) return null;
        ms.setEstado(false);
        return save(ms);
    }

    /**
     * Mantiene el desglose por lote de una transferencia alineado con sus movimientos agregados.
     *
     * La salida en la sucursal origen se resuelve por FEFO. La entrada en destino replica
     * exactamente los mismos lotes que salieron: el lote viaja con la mercadería, no se crea uno
     * nuevo. Eso sale gratis del diseño, porque operaciones.lote no tiene sucursal — transferir es
     * mover cantidad de (lote, origen) a (lote, destino).
     *
     * Se recalcula en cada etapa porque las cantidades cambian (preparación, transporte,
     * recepción) y puede haber rechazos parciales.
     */
    private void desglosarTransferenciaPorLote(TransferenciaItem item,
                                               MovimientoStock salida,
                                               MovimientoStock entrada) {
        Producto producto = item.getPresentacionPreTransferencia() != null
                ? item.getPresentacionPreTransferencia().getProducto()
                : null;
        if (producto == null || !Boolean.TRUE.equals(producto.getLote())) {
            return;
        }

        // Salida: primero los lotes que eligio el operador, el faltante por FEFO.
        if (salida != null && salida.getId() != null) {
            if (Boolean.TRUE.equals(salida.getEstado()) && salida.getCantidad() != null
                    && salida.getCantidad() < 0) {
                double cantidadSalida = Math.abs(salida.getCantidad());
                // Primero se borra el desglose anterior de ESTE movimiento: el saldo por lote sale
                // del ledger, y si las filas viejas siguen ahí el movimiento se descuenta a sí
                // mismo y la asignación se calcula contra un stock que en realidad está libre.
                movimientoStockLoteService.limpiarDesglose(salida);
                List<LoteFefoService.AsignacionLote> preferencias = preferenciasDeLote(item);
                List<LoteFefoService.AsignacionLote> asignaciones = loteFefoService.asignarConPreferencia(
                        producto.getId(), salida.getSucursalId(), cantidadSalida, preferencias);
                advertirSiSeCompletoPorFefo(item, preferencias, asignaciones);
                asignaciones = completarSinLote(asignaciones, cantidadSalida);
                movimientoStockLoteService.reemplazarDesglose(
                        salida, producto, asignaciones, item.getId(), -1);
            } else {
                movimientoStockLoteService.sincronizarEstado(salida);
            }
        }

        // Entrada: los mismos lotes que salieron, recortados a la cantidad efectivamente recibida.
        if (entrada != null && entrada.getId() != null) {
            if (Boolean.TRUE.equals(entrada.getEstado()) && entrada.getCantidad() != null
                    && entrada.getCantidad() > 0 && salida != null && salida.getId() != null) {
                List<LoteFefoService.AsignacionLote> recibidos = recortarAsignaciones(
                        movimientoStockLoteService.findByMovimientoStock(
                                salida.getId(), salida.getSucursalId()),
                        entrada.getCantidad());
                movimientoStockLoteService.reemplazarDesglose(
                        entrada, producto, recibidos, item.getId(), 1);
            } else {
                movimientoStockLoteService.sincronizarEstado(entrada);
            }
        }
    }

    /**
     * Lo que FEFO no alcanzó a cubrir con lotes reales se registra como una fila "SIN LOTE"
     * (lote nulo), igual que hace la venta en la filial. Así el desglose siempre suma la cantidad
     * del movimiento y la parte sin trazar queda a la vista en origen y en destino, en vez de
     * desaparecer del libro de lotes.
     */
    static List<LoteFefoService.AsignacionLote> completarSinLote(
            List<LoteFefoService.AsignacionLote> asignaciones, double cantidad) {
        List<LoteFefoService.AsignacionLote> resultado = asignaciones != null
                ? new ArrayList<>(asignaciones) : new ArrayList<>();
        double cubierto = 0;
        for (LoteFefoService.AsignacionLote a : resultado) {
            if (a != null && a.getCantidad() != null) cubierto += a.getCantidad();
        }
        double faltante = cantidad - cubierto;
        if (faltante > 0.0001) {
            resultado.add(new LoteFefoService.AsignacionLote(
                    null, LoteFefoService.NUMERO_LOTE_SIN_TRAZAR, faltante));
        }
        return resultado;
    }

    /**
     * Lotes que el operador eligió a mano para este ítem, en orden de prioridad.
     *
     * Devuelve vacío cuando no eligió ninguno, que es el caso de toda transferencia anterior a
     * esta funcionalidad y de todo producto donde el operador no toca nada. Con la lista vacía,
     * la asignación queda en FEFO puro, igual que antes.
     */
    private List<LoteFefoService.AsignacionLote> preferenciasDeLote(TransferenciaItem item) {
        List<LoteFefoService.AsignacionLote> preferencias = new ArrayList<>();
        if (item == null || item.getId() == null) {
            return preferencias;
        }
        for (TransferenciaItemLote fila : transferenciaItemLoteService.asignacionVigente(item.getId())) {
            if (fila.getLote() == null || fila.getLote().getId() == null) {
                continue;
            }
            preferencias.add(new LoteFefoService.AsignacionLote(
                    fila.getLote().getId(), fila.getNumeroLote(), fila.getCantidad()));
        }
        return preferencias;
    }

    /**
     * Deja rastro cuando la elección manual no alcanzó y hubo que completar por FEFO.
     *
     * No corta la operación a propósito: el criterio del sistema es que el stock agregado manda y
     * la mercadería igual sale. El aviso al operador lo da la pantalla antes de guardar; esto es
     * la red de seguridad para poder auditarlo después.
     */
    private void advertirSiSeCompletoPorFefo(TransferenciaItem item,
                                             List<LoteFefoService.AsignacionLote> preferencias,
                                             List<LoteFefoService.AsignacionLote> asignaciones) {
        if (preferencias.isEmpty() || asignaciones == null) {
            return;
        }
        List<Long> preferidos = preferencias.stream()
                .map(LoteFefoService.AsignacionLote::getLoteId)
                .collect(Collectors.toList());
        boolean completadoPorFefo = asignaciones.stream()
                .anyMatch(a -> a.getLoteId() != null && !preferidos.contains(a.getLoteId()));
        if (completadoPorFefo) {
            log.warning("Transferencia item " + item.getId() + ": los lotes elegidos a mano no "
                    + "cubrieron la cantidad y el resto se completo por FEFO.");
        }
    }

    /**
     * Recorta el desglose de la salida a la cantidad realmente recibida en destino, respetando el
     * orden FEFO en el que salió. Si en el camino se rechaza mercadería, lo que no llegó es lo
     * último de la lista: los lotes de vencimiento más lejano.
     */
    static List<LoteFefoService.AsignacionLote> recortarAsignaciones(
            List<com.franco.dev.domain.operaciones.MovimientoStockLote> filasSalida,
            Double cantidadRecibida) {
        List<LoteFefoService.AsignacionLote> resultado = new ArrayList<>();
        if (filasSalida == null || cantidadRecibida == null || cantidadRecibida <= 0) {
            return resultado;
        }
        double pendiente = cantidadRecibida;
        for (com.franco.dev.domain.operaciones.MovimientoStockLote fila : filasSalida) {
            if (pendiente <= 0.0001) break;
            if (fila.getCantidad() == null) continue;
            double disponible = Math.abs(fila.getCantidad());
            if (disponible <= 0) continue;
            double aTomar = Math.min(disponible, pendiente);
            // La fila "SIN LOTE" de la salida (lote nulo) viaja igual: llega como "SIN LOTE".
            resultado.add(new LoteFefoService.AsignacionLote(
                    fila.getLote() != null ? fila.getLote().getId() : null,
                    fila.getLote() != null ? fila.getNumeroLote() : LoteFefoService.NUMERO_LOTE_SIN_TRAZAR,
                    aTomar));
            pendiente -= aTomar;
        }
        return resultado;
    }

    public Page<ProductoSaldoDto> findProductosConCantidadPositiva(Long sucursalId, Long productoId,
            Pageable pageable) {
        return saldoInventarioConsulta.conCantidadPositiva(sucursalId, productoId, pageable);
    }

    public Page<ProductoSaldoDto> findProductosConCantidadNegativa(Long sucursalId, Long productoId,
            Pageable pageable) {
        return saldoInventarioConsulta.conCantidadNegativa(sucursalId, productoId, pageable);
    }

    public Page<ProductoSaldoDto> findProductosFaltantes(Long sucursalId, Long productoId, LocalDateTime fechaInicio,
            LocalDateTime fechaFin, Pageable pageable) {
        return saldoInventarioConsulta.faltantes(sucursalId, productoId, fechaInicio, fechaFin, pageable);
    }

}