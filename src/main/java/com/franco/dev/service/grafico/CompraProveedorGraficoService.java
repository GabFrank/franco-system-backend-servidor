package com.franco.dev.service.grafico;

import com.franco.dev.domain.grafico.CompraPorProveedor;
import com.franco.dev.domain.grafico.CompraProveedorDetalle;
import com.franco.dev.domain.grafico.CompraProveedorProducto;
import com.franco.dev.domain.grafico.DesglosePeriodoGrafico;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.repository.operaciones.LucroEnMonedaSql;
import com.franco.dev.repository.operaciones.VentasEnMonedaSql;
import com.franco.dev.service.financiero.MonedaDeSalida;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.franco.dev.service.grafico.GraficoPeriodoUtil.agregarDesglose;
import static com.franco.dev.service.grafico.GraficoPeriodoUtil.esMultiPeriodo;
import static com.franco.dev.utilitarios.DateUtils.stringToDate;
import static com.franco.dev.utilitarios.DateUtils.stringToFinDeRango;

/**
 * Gráfico Compras por Proveedor.
 *
 * <p>La compra es la <b>nota de recepción</b> (la factura del proveedor): el proveedor sale del
 * pedido y el mes de {@code nota_recepcion.fecha} (fecha de la factura, no de carga). El monto es
 * la suma de los ítems (cantidad × precio) sin bonificaciones ni ítems rechazados, pasado a
 * guaraníes con la cotización de la nota. En otra moneda (#807), la nota en esa moneda queda tal cual
 * y el resto va a la cotización del comercio vigente en la fecha de la factura. No se usa
 * {@code nota_recepcion.valor}: hay notas con valor 0 y otras que no coinciden con sus ítems, y así el
 * total cuadra con el desglose por producto.</p>
 *
 * <p>Los «productos del proveedor» son los que se le compraron alguna vez. Su venta es la venta
 * total del producto en el mes, sin repartirla entre proveedores: por eso cada producto dice a
 * cuántos proveedores más se les compra.</p>
 */
@Service
public class CompraProveedorGraficoService {

    static final int LIMITE_POR_DEFECTO = 10;
    static final int LIMITE_MAXIMO = 100;
    static final int MESES_EVOLUCION = 12;

    private static final String SQL_FROM_COMPRA =
            " FROM operaciones.nota_recepcion nr "
                    + "JOIN operaciones.pedido pd ON pd.id = nr.pedido_id "
                    + "JOIN operaciones.nota_recepcion_item i ON i.nota_recepcion_id = nr.id ";

    private static final String SQL_NOTA_VALIDA = " COALESCE(nr.es_nota_rechazo, false) = false ";

    private static final String SQL_ITEM_COMPRADO = SQL_NOTA_VALIDA
            + " AND COALESCE(i.es_bonificacion, false) = false "
            + " AND COALESCE(CAST(i.estado AS text), '') <> 'RECHAZADO' ";

    /**
     * Qué parte de cada compra se cuenta. Las notas se cargan todas en el central (sucursal 0) y se
     * reparten después ({@code nota_recepcion_item_distribucion}): sin filtro se cuenta el ítem
     * entero; con sucursales, solo la cantidad repartida a ellas (por sucursal de influencia, la
     * sucursal para la que se compró), al precio de la nota. {@code cantidad_en_nota} ya viene en
     * unidades (coincide con el movimiento de stock COMPRA): no se multiplica por la presentación.
     */
    static final class Alcance {
        final String from;
        final String cantidad;
        final String filtro;
        final boolean enMoneda;

        Alcance(String from, String cantidad, String filtro, boolean enMoneda) {
            this.enMoneda = enMoneda;
            this.from = from;
            this.cantidad = cantidad;
            this.filtro = filtro;
        }

        /** Monto en guaraníes o, con moneda de salida, en ella: NULL si no hay cotización para la fecha de la nota. */
        String monto() {
            String enNota = cantidad + " * COALESCE(i.precio_unitario_en_nota, 0) ";
            String gs = enNota + "* COALESCE(NULLIF(nr.cotizacion, 0), NULLIF(pd.cotizacion, 0), 1)";
            return enMoneda
                    ? "CASE WHEN nr.moneda_id = :salidaId THEN " + enNota + "ELSE " + gs + " / k.valor END"
                    : gs;
        }

        /** Notas que no se pueden convertir. */
        String sinCotizacion() {
            return enMoneda
                    ? "COUNT(DISTINCT nr.id) FILTER (WHERE nr.moneda_id <> :salidaId AND k.valor IS NULL)"
                    : "0";
        }
    }

    static Alcance alcance(List<Long> sucursales, MapSqlParameterSource params) {
        return alcance(sucursales, params, null);
    }

    /** Con {@code salida}, la consulta tiene que empezar con {@link #abrir}. */
    static Alcance alcance(List<Long> sucursales, MapSqlParameterSource params, MonedaDeSalida salida) {
        String cotiz = salida != null ? joinCotiz("nr.fecha") : "";
        if (salida != null) {
            params.addValue("salidaId", salida.getMonedaId());
        }
        if (sucursales == null) {
            return new Alcance(SQL_FROM_COMPRA + cotiz, "COALESCE(i.cantidad_en_nota, 0)", "", salida != null);
        }
        params.addValue("sucIds", sucursales);
        return new Alcance(
                SQL_FROM_COMPRA + cotiz + "JOIN operaciones.nota_recepcion_item_distribucion dist "
                        + "ON dist.nota_recepcion_item_id = i.id ",
                "COALESCE(dist.cantidad, 0)",
                "AND dist.sucursal_influencia_id IN (:sucIds) ",
                salida != null);
    }

    /** El WITH de las cotizaciones; en guaraníes ({@code salida} null) la consulta es la de siempre. */
    private static String abrir(MonedaDeSalida salida) {
        return salida != null ? LucroEnMonedaSql.COTIZ : "";
    }

    /** La cotización del comercio vigente en {@code fecha}. */
    private static String joinCotiz(String fecha) {
        return "LEFT JOIN cotiz k ON " + fecha + " >= k.desde AND (k.hasta IS NULL OR " + fecha + " < k.hasta) ";
    }

    private static double redondear(double monto, MonedaDeSalida salida) {
        return salida != null ? salida.redondear(monto) : monto;
    }

    private static void exigirCotizaciones(long notas, MonedaDeSalida salida) {
        if (salida != null) salida.exigirCotizaciones(notas, "compra", "compras", "de la compra");
    }

    private final NamedParameterJdbcTemplate jdbc;

    public CompraProveedorGraficoService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ gráfico principal

    public List<CompraPorProveedor> comprasPorProveedorMulti(
            List<PeriodoGraficoInput> periodos, List<Long> sucIds, Integer limit) {
        return comprasPorProveedorMulti(periodos, sucIds, limit, null, null);
    }

    /**
     * Con {@code soloProveedorId} devuelve solo ese proveedor, pero su porcentaje sigue siendo sobre
     * lo comprado a todos (por eso se consulta todo y se filtra al final).
     */
    public List<CompraPorProveedor> comprasPorProveedorMulti(
            List<PeriodoGraficoInput> periodos, List<Long> sucIds, Integer limit, Long soloProveedorId,
            MonedaDeSalida salida) {
        if (periodos == null || periodos.isEmpty()) {
            throw new IllegalArgumentException("Se requiere al menos un período");
        }
        periodos = GraficoPeriodoUtil.sinPeriodosRepetidos(periodos);
        boolean multiPeriodo = esMultiPeriodo(periodos);
        List<Long> sucursales = sucursalesFiltro(sucIds);
        Map<Long, CompraPorProveedor> mapa = new LinkedHashMap<>();
        long[] sinCotizacion = {0};

        for (PeriodoGraficoInput periodo : periodos) {
            LocalDateTime inicio = stringToDate(periodo.getInicio());
            LocalDateTime fin = stringToFinDeRango(periodo.getFin());
            if (inicio == null || fin == null) {
                throw new IllegalArgumentException("Período sin fechas: " + periodo.getEtiqueta());
            }
            MapSqlParameterSource params = new MapSqlParameterSource()
                    .addValue("inicio", Timestamp.valueOf(inicio))
                    .addValue("fin", Timestamp.valueOf(fin));
            Alcance a = alcance(sucursales, params, salida);
            String sql = abrir(salida) + "SELECT pd.proveedor_id, SUM(" + a.monto() + ") AS total, "
                    + "COUNT(DISTINCT nr.id) AS notas, " + a.sinCotizacion() + " AS sin_cotizacion"
                    + a.from
                    + "WHERE" + SQL_ITEM_COMPRADO
                    + "AND pd.proveedor_id IS NOT NULL "
                    + "AND nr.fecha >= :inicio AND nr.fecha <= :fin "
                    + a.filtro
                    + "GROUP BY pd.proveedor_id";
            jdbc.query(sql, params, rs -> {
                long proveedorId = rs.getLong("proveedor_id");
                double total = redondear(rs.getDouble("total"), salida);
                sinCotizacion[0] += rs.getLong("sin_cotizacion");
                int notas = rs.getInt("notas");
                CompraPorProveedor item = mapa.computeIfAbsent(proveedorId, id -> {
                    CompraPorProveedor nuevo = new CompraPorProveedor();
                    nuevo.setProveedorId(id);
                    nuevo.setTotal(0.0);
                    nuevo.setCantidadNotas(0);
                    return nuevo;
                });
                item.setTotal(item.getTotal() + total);
                item.setCantidadNotas(item.getCantidadNotas() + notas);
                if (multiPeriodo) {
                    agregarDesglose(item.getDesglosePeriodos(), periodo.getEtiqueta(), total, (double) notas);
                }
            });
        }

        exigirCotizaciones(sinCotizacion[0], salida);

        List<CompraPorProveedor> resultado = ordenarYRecortar(mapa.values(), limit, soloProveedorId);
        Map<Long, String> nombres = nombresProveedores(
                resultado.stream().map(CompraPorProveedor::getProveedorId).collect(Collectors.toList()));
        resultado.forEach(c -> c.setNombre(nombres.getOrDefault(c.getProveedorId(),
                "Proveedor " + c.getProveedorId())));
        return resultado;
    }

    /** Calcula el porcentaje sobre todos los proveedores y después corta el top. */
    static List<CompraPorProveedor> ordenarYRecortar(Collection<CompraPorProveedor> todos, Integer limit) {
        return ordenarYRecortar(todos, limit, null);
    }

    /** Ídem, quedándose solo con {@code proveedorId} si viene (el porcentaje no cambia). */
    static List<CompraPorProveedor> ordenarYRecortar(Collection<CompraPorProveedor> todos, Integer limit,
                                                     Long proveedorId) {
        double totalGeneral = todos.stream().mapToDouble(c -> valor(c.getTotal())).sum();
        todos.forEach(c -> c.setPorcentaje(porcentaje(valor(c.getTotal()), totalGeneral)));
        return todos.stream()
                .filter(c -> valor(c.getTotal()) > 0)
                .filter(c -> proveedorId == null || proveedorId.equals(c.getProveedorId()))
                .sorted(Comparator.comparingDouble((CompraPorProveedor c) -> valor(c.getTotal())).reversed())
                .limit(limite(limit))
                .collect(Collectors.toList());
    }

    // ------------------------------------------------------------------ detalle de un proveedor

    public CompraProveedorDetalle compraProveedorDetalle(
            Long proveedorId, String mes, List<Long> sucIds, Integer limit, MonedaDeSalida salida) {
        if (proveedorId == null) {
            throw new IllegalArgumentException("Falta el proveedor");
        }
        YearMonth ym = parsearMes(mes);
        List<Long> sucursales = sucursalesFiltro(sucIds);
        int limite = limite(limit);
        LocalDateTime inicio = ym.atDay(1).atStartOfDay();
        LocalDateTime finExclusivo = ym.plusMonths(1).atDay(1).atStartOfDay();

        CompraProveedorDetalle detalle = new CompraProveedorDetalle();
        detalle.setProveedorId(proveedorId);
        detalle.setMes(ym.toString());
        detalle.setNombre(nombresProveedores(List.of(proveedorId))
                .getOrDefault(proveedorId, "Proveedor " + proveedorId));

        // Serie de 13 meses: los 12 de la evolución + el mismo mes del año anterior.
        Map<String, double[]> serie = serieMensual(proveedorId, ym.minusMonths(MESES_EVOLUCION), ym, sucursales, salida);
        completarTotales(detalle, ym, serie);

        double totalComprasMes = totalComprasDelMes(inicio, finExclusivo, sucursales, salida);
        detalle.setTotalComprasMes(totalComprasMes);
        detalle.setParticipacion(porcentaje(valor(detalle.getTotal()), totalComprasMes));

        cargarCreditoContado(detalle, proveedorId, inicio, finExclusivo, sucursales, salida);
        cargarItems(detalle, proveedorId, inicio, finExclusivo, sucursales);
        cargarDevoluciones(detalle, proveedorId, inicio, finExclusivo, sucursales, salida);

        Map<Long, double[]> comprados = compradosDelMes(proveedorId, inicio, finExclusivo, sucursales, salida);
        Map<Long, double[]> vendidos = vendidosDelMes(proveedorId, inicio, finExclusivo, sucursales, salida);
        detalle.setProductosDelProveedor(contarProductosDelProveedor(proveedorId));

        List<Long> topComprados = topPorIndice(comprados, 1, limite);
        List<Long> topVendidos = topPorIndice(vendidos, 0, limite);
        Set<Long> mostrados = new LinkedHashSet<>(topComprados);
        mostrados.addAll(topVendidos);
        Map<Long, String> descripciones = descripcionesProductos(mostrados);
        Map<Long, Integer> otros = otrosProveedores(proveedorId, mostrados);

        detalle.setProductosComprados(armarProductos(topComprados, comprados, vendidos, descripciones, otros));
        detalle.setProductosVendidos(armarProductos(topVendidos, comprados, vendidos, descripciones, otros));
        return detalle;
    }

    static YearMonth parsearMes(String mes) {
        if (mes == null || mes.isBlank()) {
            throw new IllegalArgumentException("Falta el mes (yyyy-MM)");
        }
        String valor = mes.trim();
        try {
            return YearMonth.parse(valor.length() > 7 ? valor.substring(0, 7) : valor);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Mes inválido: " + mes + " (se espera yyyy-MM)");
        }
    }

    /** Total, notas, mes anterior, mismo mes del año anterior y la evolución de 12 meses con ceros. */
    static void completarTotales(CompraProveedorDetalle detalle, YearMonth ym, Map<String, double[]> serie) {
        double[] actual = serie.getOrDefault(ym.toString(), new double[2]);
        double anterior = serie.getOrDefault(ym.minusMonths(1).toString(), new double[2])[0];
        double anioAnterior = serie.getOrDefault(ym.minusMonths(12).toString(), new double[2])[0];
        detalle.setTotal(actual[0]);
        detalle.setCantidadNotas((int) actual[1]);
        detalle.setTotalMesAnterior(anterior);
        detalle.setVariacionMesAnterior(variacion(actual[0], anterior));
        detalle.setTotalMismoMesAnioAnterior(anioAnterior);
        detalle.setVariacionAnioAnterior(variacion(actual[0], anioAnterior));

        List<DesglosePeriodoGrafico> evolucion = new ArrayList<>();
        for (int i = MESES_EVOLUCION - 1; i >= 0; i--) {
            String etiqueta = ym.minusMonths(i).toString();
            double[] fila = serie.getOrDefault(etiqueta, new double[2]);
            evolucion.add(new DesglosePeriodoGrafico(etiqueta, fila[0], fila[1]));
        }
        detalle.setEvolucion(evolucion);
    }

    /** ids ordenados de mayor a menor por {@code valores[indice]}, solo los que tienen algo. */
    static List<Long> topPorIndice(Map<Long, double[]> mapa, int indice, int limite) {
        return mapa.entrySet().stream()
                .filter(e -> e.getValue()[indice] > 0)
                .sorted((a, b) -> {
                    int cmp = Double.compare(b.getValue()[indice], a.getValue()[indice]);
                    return cmp != 0 ? cmp : Long.compare(a.getKey(), b.getKey());
                })
                .limit(limite)
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    static List<CompraProveedorProducto> armarProductos(
            List<Long> ids,
            Map<Long, double[]> comprados,
            Map<Long, double[]> vendidos,
            Map<Long, String> descripciones,
            Map<Long, Integer> otros) {
        List<CompraProveedorProducto> lista = new ArrayList<>();
        for (Long id : ids) {
            double[] c = comprados.getOrDefault(id, new double[2]);
            double[] v = vendidos.getOrDefault(id, new double[2]);
            lista.add(new CompraProveedorProducto(
                    id,
                    descripciones.getOrDefault(id, "Producto " + id),
                    c[0], c[1], v[0], v[1],
                    otros.getOrDefault(id, 0)));
        }
        return lista;
    }

    static Double variacion(double actual, double anterior) {
        if (anterior <= 0) {
            return null;
        }
        return redondear((actual - anterior) * 100.0 / anterior);
    }

    static double porcentaje(double parte, double total) {
        return total > 0 ? redondear(parte * 100.0 / total) : 0.0;
    }

    static int limite(Integer limit) {
        if (limit == null || limit <= 0) {
            return LIMITE_POR_DEFECTO;
        }
        return Math.min(limit, LIMITE_MAXIMO);
    }

    /** null = todas las sucursales. Ids nulos o menores a 1 se descartan, como en el resto de los gráficos. */
    static List<Long> sucursalesFiltro(List<Long> sucIds) {
        if (sucIds == null) {
            return null;
        }
        List<Long> ids = sucIds.stream().filter(id -> id != null && id > 0).distinct().collect(Collectors.toList());
        return ids.isEmpty() ? null : ids;
    }

    // ------------------------------------------------------------------ consultas

    private Map<String, double[]> serieMensual(Long proveedorId, YearMonth desde, YearMonth hasta,
                                               List<Long> sucursales, MonedaDeSalida salida) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("proveedorId", proveedorId)
                .addValue("inicio", Timestamp.valueOf(desde.atDay(1).atStartOfDay()))
                .addValue("fin", Timestamp.valueOf(hasta.plusMonths(1).atDay(1).atStartOfDay()));
        Alcance a = alcance(sucursales, params, salida);
        String sql = abrir(salida) + "SELECT TO_CHAR(nr.fecha, 'YYYY-MM') AS mes, SUM(" + a.monto() + ") AS total, "
                + "COUNT(DISTINCT nr.id) AS notas, " + a.sinCotizacion() + " AS sin_cotizacion"
                + a.from
                + "WHERE" + SQL_ITEM_COMPRADO
                + "AND pd.proveedor_id = :proveedorId "
                + "AND nr.fecha >= :inicio AND nr.fecha < :fin "
                + a.filtro
                + "GROUP BY TO_CHAR(nr.fecha, 'YYYY-MM')";
        Map<String, double[]> serie = new HashMap<>();
        long[] sinCotizacion = {0};
        jdbc.query(sql, params, rs -> {
            serie.put(rs.getString("mes"),
                    new double[]{redondear(rs.getDouble("total"), salida), rs.getDouble("notas")});
            sinCotizacion[0] += rs.getLong("sin_cotizacion");
        });
        exigirCotizaciones(sinCotizacion[0], salida);
        return serie;
    }

    private double totalComprasDelMes(LocalDateTime inicio, LocalDateTime fin, List<Long> sucursales,
                                      MonedaDeSalida salida) {
        MapSqlParameterSource params = rango(inicio, fin);
        Alcance a = alcance(sucursales, params, salida);
        String sql = abrir(salida) + "SELECT COALESCE(SUM(" + a.monto() + "), 0) AS total, "
                + a.sinCotizacion() + " AS sin_cotizacion"
                + a.from
                + "WHERE" + SQL_ITEM_COMPRADO
                + "AND nr.fecha >= :inicio AND nr.fecha < :fin "
                + a.filtro;
        double[] fila = jdbc.queryForObject(sql, params,
                (rs, n) -> new double[]{rs.getDouble("total"), rs.getDouble("sin_cotizacion")});
        exigirCotizaciones((long) fila[1], salida);
        return redondear(fila[0], salida);
    }

    private void cargarCreditoContado(CompraProveedorDetalle detalle, Long proveedorId,
                                      LocalDateTime inicio, LocalDateTime fin, List<Long> sucursales, MonedaDeSalida salida) {
        MapSqlParameterSource params = rango(inicio, fin).addValue("proveedorId", proveedorId);
        Alcance a = alcance(sucursales, params, salida);
        String sql = abrir(salida) + "SELECT "
                + "COALESCE(SUM(CASE WHEN COALESCE(pd.plazo_credito, 0) > 0 THEN " + a.monto() + " END), 0) AS credito, "
                + "COALESCE(SUM(CASE WHEN COALESCE(pd.plazo_credito, 0) > 0 THEN 0 ELSE " + a.monto() + " END), 0) AS contado"
                + a.from
                + "WHERE" + SQL_ITEM_COMPRADO
                + "AND pd.proveedor_id = :proveedorId "
                + "AND nr.fecha >= :inicio AND nr.fecha < :fin "
                + a.filtro;
        jdbc.query(sql, params, rs -> {
            detalle.setTotalCredito(redondear(rs.getDouble("credito"), salida));
            detalle.setTotalContado(redondear(rs.getDouble("contado"), salida));
        });
    }

    /** Ítems bonificados y rechazados del mes (todos los ítems de notas válidas; con sucursales, los repartidos a ellas). */
    private void cargarItems(CompraProveedorDetalle detalle, Long proveedorId,
                             LocalDateTime inicio, LocalDateTime fin, List<Long> sucursales) {
        MapSqlParameterSource params = rango(inicio, fin).addValue("proveedorId", proveedorId);
        Alcance a = alcance(sucursales, params);
        // DISTINCT: con filtro de sucursal un ítem aparece una vez por cada reparto.
        String sql = "SELECT COUNT(DISTINCT i.id) AS total, "
                + "COUNT(DISTINCT i.id) FILTER (WHERE CAST(i.estado AS text) = 'RECHAZADO') AS rechazados, "
                + "COUNT(DISTINCT i.id) FILTER (WHERE COALESCE(i.es_bonificacion, false)) AS bonificados, "
                + "COALESCE(SUM(CASE WHEN COALESCE(i.es_bonificacion, false) THEN " + a.cantidad + " END), 0) AS unidades_bonif"
                + a.from
                + "WHERE" + SQL_NOTA_VALIDA
                + "AND pd.proveedor_id = :proveedorId "
                + "AND nr.fecha >= :inicio AND nr.fecha < :fin "
                + a.filtro;
        jdbc.query(sql, params, rs -> {
            int total = rs.getInt("total");
            int rechazados = rs.getInt("rechazados");
            detalle.setItemsTotales(total);
            detalle.setItemsRechazados(rechazados);
            detalle.setPorcentajeRechazo(porcentaje(rechazados, total));
            detalle.setItemsBonificados(rs.getInt("bonificados"));
            detalle.setUnidadesBonificadas(rs.getDouble("unidades_bonif"));
        });
    }

    private void cargarDevoluciones(CompraProveedorDetalle detalle, Long proveedorId,
                                    LocalDateTime inicio, LocalDateTime fin, List<Long> sucursales, MonedaDeSalida salida) {
        MapSqlParameterSource params = rango(inicio, fin).addValue("proveedorId", proveedorId);
        if (salida != null) params.addValue("salidaId", salida.getMonedaId());
        String sql = abrir(salida) + "SELECT COUNT(DISTINCT d.id) AS cantidad, "
                + "COALESCE(SUM(COALESCE(di.cantidad, 0) * COALESCE(di.costo_unitario, 0)" + (salida != null ? " / k.valor" : "") + "), 0) AS monto, "
                + (salida != null ? "COUNT(DISTINCT d.id) FILTER (WHERE k.valor IS NULL)" : "0") + " AS sin_cotizacion "
                + "FROM operaciones.devolucion d "
                + "LEFT JOIN operaciones.devolucion_item di ON di.devolucion_id = d.id "
                + (salida != null ? joinCotiz("d.fecha") : "")
                + "WHERE d.proveedor_id = :proveedorId "
                + "AND CAST(d.tipo AS text) = 'CON_PROVEEDOR' "
                + "AND COALESCE(CAST(d.estado AS text), '') <> 'CANCELADA' "
                + "AND d.fecha >= :inicio AND d.fecha < :fin "
                + filtroSucursal("d.sucursal_origen_id", sucursales, params);
        jdbc.query(sql, params, rs -> {
            detalle.setDevoluciones(rs.getInt("cantidad"));
            detalle.setMontoDevoluciones(redondear(rs.getDouble("monto"), salida));
            if (salida != null) {
                salida.exigirCotizaciones(rs.getLong("sin_cotizacion"), "devolución", "devoluciones", "de la devolución");
            }
        });
    }

    /** producto → [unidades compradas, monto] en el mes. */
    private Map<Long, double[]> compradosDelMes(Long proveedorId, LocalDateTime inicio, LocalDateTime fin,
                                                List<Long> sucursales, MonedaDeSalida salida) {
        MapSqlParameterSource params = rango(inicio, fin).addValue("proveedorId", proveedorId);
        Alcance a = alcance(sucursales, params, salida);
        String sql = abrir(salida) + "SELECT i.producto_id, SUM(" + a.cantidad + ") AS unidades, SUM(" + a.monto() + ") AS total"
                + a.from
                + "WHERE" + SQL_ITEM_COMPRADO
                + "AND i.producto_id IS NOT NULL "
                + "AND pd.proveedor_id = :proveedorId "
                + "AND nr.fecha >= :inicio AND nr.fecha < :fin "
                + a.filtro
                + "GROUP BY i.producto_id";
        Map<Long, double[]> mapa = new HashMap<>();
        jdbc.query(sql, params, rs -> {
            mapa.put(rs.getLong("producto_id"), new double[]{rs.getDouble("unidades"), redondear(rs.getDouble("total"), salida)});
        });
        return mapa;
    }

    /**
     * producto → [unidades vendidas, monto] en el mes, de los productos que se le compraron alguna vez
     * al proveedor. Mismo criterio que Productos Vendidos (venta CONCLUIDA, ítem activo, precio menos
     * descuento).
     *
     * <p>Rendimiento (medido en bodega3, 12 M de ítems de venta): los productos van como arreglo
     * ({@code = ANY}) y no como {@code IN (subconsulta)}. Con la subconsulta el planificador lee
     * entera {@code venta_item} (≈330 mil páginas; 30-50 s con la tabla fuera de caché); con el
     * arreglo usa {@code idx_venta_item_fecha_producto} (≈17 mil páginas, 5 s en frío). El rango
     * sobre {@code venta.creado_en}, con un día de margen, evita recorrer toda la tabla de ventas.</p>
     */
    private Map<Long, double[]> vendidosDelMes(Long proveedorId, LocalDateTime inicio, LocalDateTime fin,
                                               List<Long> sucursales, MonedaDeSalida salida) {
        MapSqlParameterSource params = rango(inicio, fin)
                .addValue("proveedorId", proveedorId)
                .addValue("ventaInicio", Timestamp.valueOf(inicio.minusDays(1)))
                .addValue("ventaFin", Timestamp.valueOf(fin.plusDays(1)));
        if (salida != null) params.addValue("salidaId", salida.getMonedaId());
        String monto = salida != null ? VentasEnMonedaSql.MONTO_ITEM
                : "(vi.precio * vi.cantidad) - COALESCE(vi.descuento_unitario * vi.cantidad, 0)";
        String desde = "FROM operaciones.venta_item vi "
                + "JOIN productos.presentacion pre ON pre.id = vi.presentacion_id "
                + "JOIN operaciones.venta v ON vi.venta_id = v.id AND vi.sucursal_id = v.sucursal_id "
                + (salida != null ? VentasEnMonedaSql.JOIN_COTIZ : "")
                + "WHERE v.estado = 'CONCLUIDA' AND vi.activo = true "
                + "AND vi.creado_en >= :inicio AND vi.creado_en < :fin "
                + "AND v.creado_en >= :ventaInicio AND v.creado_en < :ventaFin "
                + filtroSucursal("vi.sucursal_id", sucursales, params)
                + "AND vi.producto_id = ANY(CAST((SELECT array_agg(t.producto_id) FROM ("
                + SQL_PRODUCTOS_DEL_PROVEEDOR + ") t) AS bigint[])) ";
        String sql = abrir(salida) + "SELECT vi.producto_id, SUM(vi.cantidad * pre.cantidad) AS unidades, "
                + "SUM(" + monto + ") AS total, "
                + (salida != null ? VentasEnMonedaSql.VENTAS_SIN_COTIZACION : "0") + " AS sin_cotizacion "
                + desde + "GROUP BY vi.producto_id";
        Map<Long, double[]> mapa = new HashMap<>();
        boolean[] faltan = {false};
        jdbc.query(sql, params, rs -> {
            mapa.put(rs.getLong("producto_id"), new double[]{rs.getDouble("unidades"), redondear(rs.getDouble("total"), salida)});
            faltan[0] |= rs.getLong("sin_cotizacion") > 0;
        });
        if (faltan[0]) {
            // Una venta con varios productos está en varias filas: para el aviso se cuentan de nuevo, sin repetir.
            salida.exigirCotizaciones(jdbc.queryForObject(
                    abrir(salida) + "SELECT " + VentasEnMonedaSql.VENTAS_SIN_COTIZACION + " " + desde, params, Long.class));
        }
        return mapa;
    }

    private static final String SQL_PRODUCTOS_DEL_PROVEEDOR =
            "SELECT DISTINCT i.producto_id"
                    + SQL_FROM_COMPRA
                    + "WHERE pd.proveedor_id = :proveedorId AND i.producto_id IS NOT NULL";

    private Integer contarProductosDelProveedor(Long proveedorId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM (" + SQL_PRODUCTOS_DEL_PROVEEDOR + ") t",
                new MapSqlParameterSource("proveedorId", proveedorId), Integer.class);
        return n != null ? n : 0;
    }

    private Map<Long, Integer> otrosProveedores(Long proveedorId, Collection<Long> productoIds) {
        Map<Long, Integer> mapa = new HashMap<>();
        if (productoIds.isEmpty()) {
            return mapa;
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("proveedorId", proveedorId)
                .addValue("productoIds", productoIds);
        String sql = "SELECT i.producto_id, COUNT(DISTINCT pd.proveedor_id) AS otros"
                + SQL_FROM_COMPRA
                + "WHERE i.producto_id IN (:productoIds) AND pd.proveedor_id <> :proveedorId "
                + "GROUP BY i.producto_id";
        jdbc.query(sql, params, rs -> {
            mapa.put(rs.getLong("producto_id"), rs.getInt("otros"));
        });
        return mapa;
    }

    private Map<Long, String> descripcionesProductos(Collection<Long> productoIds) {
        Map<Long, String> mapa = new HashMap<>();
        if (productoIds.isEmpty()) {
            return mapa;
        }
        jdbc.query("SELECT id, descripcion FROM productos.producto WHERE id IN (:ids)",
                new MapSqlParameterSource("ids", productoIds),
                rs -> {
                    mapa.put(rs.getLong("id"), rs.getString("descripcion"));
                });
        return mapa;
    }

    private Map<Long, String> nombresProveedores(Collection<Long> proveedorIds) {
        Map<Long, String> mapa = new HashMap<>();
        if (proveedorIds.isEmpty()) {
            return mapa;
        }
        jdbc.query("SELECT pr.id, pe.nombre FROM personas.proveedor pr "
                        + "LEFT JOIN personas.persona pe ON pe.id = pr.persona_id WHERE pr.id IN (:ids)",
                new MapSqlParameterSource("ids", proveedorIds),
                rs -> {
                    String nombre = rs.getString("nombre");
                    if (nombre != null && !nombre.isBlank()) {
                        mapa.put(rs.getLong("id"), nombre);
                    }
                });
        return mapa;
    }

    private static MapSqlParameterSource rango(LocalDateTime inicio, LocalDateTime fin) {
        return new MapSqlParameterSource()
                .addValue("inicio", Timestamp.valueOf(inicio))
                .addValue("fin", Timestamp.valueOf(fin));
    }

    private static String filtroSucursal(String columna, List<Long> sucursales, MapSqlParameterSource params) {
        if (sucursales == null) {
            return "";
        }
        params.addValue("sucIds", sucursales);
        return "AND " + columna + " IN (:sucIds) ";
    }

    private static double valor(Double v) {
        return v != null ? v : 0.0;
    }

    private static double redondear(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
