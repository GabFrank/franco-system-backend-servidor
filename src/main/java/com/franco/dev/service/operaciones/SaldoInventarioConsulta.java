package com.franco.dev.service.operaciones;

import com.franco.dev.domain.operaciones.dto.ProductoSaldoDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Los tres listados de saldos del control de inventario (PWA, Inventario &gt; Control), issue #676.
 *
 * Antes eran tres JPQL paginados en MovimientoStockRepository. Dos problemas:
 * <ul>
 *   <li>Agrupaban por la descripcion del producto DESPUES del join, y Postgres recorria todos los
 *   movimientos por el indice (producto_id, sucursal_id) saltando por la tabla: con "Todas las
 *   sucursales" ~19 s por consulta en bodega3 (8 M movimientos).</li>
 *   <li>Sin countQuery, Spring derivaba el conteo de la misma consulta: cada pagina volvia a sumar
 *   todo una segunda vez y traia una fila por grupo solo para contarlas.</li>
 * </ul>
 *
 * Aca se suma primero por (producto, sucursal), recien despues se trae la descripcion, y el total
 * sale en la misma pasada con {@code COUNT(*) OVER ()}. El conjunto de filas, el orden (con el
 * desempate de #674), los valores y el total son los mismos que antes.
 *
 * Los "faltantes" se ordenan por descripcion: se pagina sobre los productos (barato) y se suman
 * los movimientos solo de los de la pagina.
 *
 * Una pagina mas alla del final no trae filas y por lo tanto tampoco el total: ese caso, raro,
 * hace un conteo aparte para que getTotalElements siga dando el numero real.
 */
@Service
public class SaldoInventarioConsulta {

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    enum Signo {
        POSITIVO("> 0", "DESC"),
        NEGATIVO("< 0", "ASC");

        final String condicion;
        final String orden;

        Signo(String condicion, String orden) {
            this.condicion = condicion;
            this.orden = orden;
        }
    }

    public Page<ProductoSaldoDto> conCantidadPositiva(Long sucursalId, Long productoId, Pageable pageable) {
        return conSaldo(Signo.POSITIVO, sucursalId, productoId, pageable);
    }

    public Page<ProductoSaldoDto> conCantidadNegativa(Long sucursalId, Long productoId, Pageable pageable) {
        return conSaldo(Signo.NEGATIVO, sucursalId, productoId, pageable);
    }

    /** Saldo por producto y sucursal, de toda la red si sucursalId es nulo. */
    static String sumaPorProductoYSucursal(Signo signo, Long sucursalId, Long productoId) {
        return "SELECT ms.producto_id, ms.sucursal_id, SUM(ms.cantidad) AS saldo " +
                "FROM operaciones.movimiento_stock ms " +
                "WHERE ms.estado = true " +
                (sucursalId != null ? "AND ms.sucursal_id = :sucursalId " : "") +
                (productoId != null ? "AND ms.producto_id = :productoId " : "") +
                "GROUP BY ms.producto_id, ms.sucursal_id " +
                "HAVING SUM(ms.cantidad) " + signo.condicion;
    }

    static String sqlConSaldo(Signo signo, Long sucursalId, Long productoId) {
        return "SELECT s.producto_id, p.descripcion, s.sucursal_id, s.saldo, COUNT(*) OVER () AS total " +
                "FROM (" + sumaPorProductoYSucursal(signo, sucursalId, productoId) + ") s " +
                "JOIN productos.producto p ON p.id = s.producto_id " +
                "ORDER BY s.saldo " + signo.orden + ", s.producto_id ASC, s.sucursal_id ASC " +
                "LIMIT :size OFFSET :offset";
    }

    static String sqlContarConSaldo(Signo signo, Long sucursalId, Long productoId) {
        return "SELECT COUNT(*) " +
                "FROM (" + sumaPorProductoYSucursal(signo, sucursalId, productoId) + ") s " +
                "JOIN productos.producto p ON p.id = s.producto_id";
    }

    private Page<ProductoSaldoDto> conSaldo(Signo signo, Long sucursalId, Long productoId, Pageable pageable) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("sucursalId", sucursalId, Types.BIGINT)
                .addValue("productoId", productoId, Types.BIGINT);
        long[] total = {-1};
        List<ProductoSaldoDto> filas = jdbc.query(sqlConSaldo(signo, sucursalId, productoId),
                pagina(params, pageable),
                (rs, n) -> {
                    total[0] = rs.getLong("total");
                    return new ProductoSaldoDto(rs.getLong("producto_id"), rs.getString("descripcion"),
                            rs.getLong("sucursal_id"), rs.getDouble("saldo"));
                });
        return armarPagina(filas, pageable, total[0],
                () -> contar(sqlContarConSaldo(signo, sucursalId, productoId), params));
    }

    /**
     * Productos activos sin ningun item de inventario cargado en la sucursal entre las fechas, con su
     * saldo en esa sucursal (0 si no tiene movimientos). Orden por descripcion e id.
     */
    public Page<ProductoSaldoDto> faltantes(Long sucursalId, Long productoId, LocalDateTime fechaInicio,
                                            LocalDateTime fechaFin, Pageable pageable) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("sucursalId", sucursalId, Types.BIGINT)
                .addValue("productoId", productoId, Types.BIGINT)
                .addValue("fechaInicio", fechaInicio != null ? Timestamp.valueOf(fechaInicio) : null, Types.TIMESTAMP)
                .addValue("fechaFin", fechaFin != null ? Timestamp.valueOf(fechaFin) : null, Types.TIMESTAMP);
        long[] total = {-1};
        List<ProductoSaldoDto> filas = jdbc.query(sqlFaltantes(productoId), pagina(params, pageable),
                (rs, n) -> {
                    total[0] = rs.getLong("total");
                    return new ProductoSaldoDto(rs.getLong("id"), rs.getString("descripcion"),
                            sucursalId, rs.getDouble("saldo"));
                });
        return armarPagina(filas, pageable, total[0], () -> contar(sqlContarFaltantes(productoId), params));
    }

    /** Productos activos sin inventario en la sucursal y el periodo; mismo criterio que el JPQL anterior. */
    static String productosFaltantes(Long productoId) {
        return "FROM productos.producto p " +
                "WHERE p.activo = true " +
                (productoId != null ? "AND p.id = :productoId " : "") +
                "AND p.id NOT IN (" +
                "    SELECT DISTINCT pr.producto_id " +
                "    FROM operaciones.inventario_producto_item ipi " +
                "    JOIN productos.presentacion pr ON pr.id = ipi.presentacion_id " +
                "    JOIN operaciones.inventario_producto ip ON ip.id = ipi.inventario_producto_id " +
                "    JOIN operaciones.inventario inv ON inv.id = ip.inventario_id " +
                "    WHERE inv.sucursal_id = :sucursalId " +
                "    AND ipi.creado_en BETWEEN :fechaInicio AND :fechaFin" +
                ") ";
    }

    static String sqlFaltantes(Long productoId) {
        return "WITH pag AS (" +
                "    SELECT p.id, p.descripcion, COUNT(*) OVER () AS total " +
                productosFaltantes(productoId) +
                "    ORDER BY p.descripcion ASC, p.id ASC " +
                "    LIMIT :size OFFSET :offset" +
                ") " +
                "SELECT pag.id, pag.descripcion, pag.total, " +
                "       COALESCE((SELECT SUM(ms.cantidad) FROM operaciones.movimiento_stock ms " +
                "                 WHERE ms.producto_id = pag.id AND ms.sucursal_id = :sucursalId " +
                "                 AND ms.estado = true), 0) AS saldo " +
                "FROM pag " +
                "ORDER BY pag.descripcion ASC, pag.id ASC";
    }

    static String sqlContarFaltantes(Long productoId) {
        return "SELECT COUNT(*) " + productosFaltantes(productoId);
    }

    /** size y offset de la pagina; el conteo aparte recibe los mismos parametros y los ignora. */
    private static MapSqlParameterSource pagina(MapSqlParameterSource params, Pageable pageable) {
        return params
                .addValue("size", pageable.getPageSize(), Types.INTEGER)
                .addValue("offset", pageable.getOffset(), Types.BIGINT);
    }

    private long contar(String sql, MapSqlParameterSource params) {
        Long n = jdbc.queryForObject(sql, params, Long.class);
        return n != null ? n : 0L;
    }

    /**
     * Arma la pagina con el total de la ventana. Sin filas: en la primera pagina el total es 0; mas
     * alla del final hace falta contar aparte (como hacia Spring con el count derivado).
     */
    static Page<ProductoSaldoDto> armarPagina(List<ProductoSaldoDto> filas, Pageable pageable, long totalVentana,
                                              LongSupplier contarAparte) {
        long total;
        if (!filas.isEmpty()) {
            total = totalVentana;
        } else if (pageable.getOffset() == 0) {
            total = 0;
        } else {
            total = contarAparte.getAsLong();
        }
        return new PageImpl<>(new ArrayList<>(filas), pageable, total);
    }
}
