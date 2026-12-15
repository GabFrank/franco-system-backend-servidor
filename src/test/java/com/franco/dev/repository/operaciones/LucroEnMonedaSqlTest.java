package com.franco.dev.repository.operaciones;

import com.franco.dev.repository.productos.ProductoRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #745: el lucro en otra moneda. Las consultas no se ejecutan en CI (se probaron a mano contra
 * bodega3 local con una venta en Gs, otra en US$ y costeo en dólares, 2026-12-14); este test fija las
 * reglas en el texto.
 */
class LucroEnMonedaSqlTest {

    private String sql(Class<?> repositorio, String metodo) {
        Method m = Arrays.stream(repositorio.getMethods())
                .filter(x -> x.getName().equals(metodo))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no existe " + metodo));
        Query query = m.getAnnotation(Query.class);
        assertNotNull(query, metodo + " debe declarar @Query");
        assertTrue(query.nativeQuery(), metodo + " es SQL nativo");
        return query.value().replaceAll("\\s+", " ");
    }

    private void reglasComunes(String sql) {
        assertTrue(sql.contains("CASE WHEN v.moneda_id = :salidaId AND v.cotizacion > 0 THEN v.cotizacion ELSE k.valor END AS cotiz"),
                "venta en la moneda de salida: su cotización; si no, la del comercio vigente");
        assertTrue(sql.contains("WHERE c.moneda_id = :salidaId AND c.activo IS NOT FALSE AND c.valor_en_gs > 0"),
                "cotización del comercio: valor_en_gs, no desactivada y positiva (findVigenteDelComercio)");
        assertTrue(sql.contains("LEFT JOIN cotiz k ON v.creado_en >= k.desde AND (k.hasta IS NULL OR v.creado_en < k.hasta)"),
                "la vigente al crearse la venta, no la de hoy");
        assertTrue(sql.contains("THEN vi.precio_en_moneda ELSE vi.precio / v.cotiz END"),
                "venta en la moneda de salida: el precio cobrado");
        assertTrue(sql.contains("WHEN cpv.moneda_costeo_id = :salidaId"),
                "costo real: el de costeo de la fila que regía al vender");
        assertTrue(sql.contains("WHEN cpv.costo_medio > 0 AND :partida > 0 THEN cpv.costo_medio / :partida"),
                "fila sin costeo desde que rige: cotización de partida (CosteoMoneda.puntoDePartida)");
        assertTrue(sql.contains("ELSE COALESCE(vi.costo_unitario, NULLIF(cpp.costo_medio, 0), cpp.ultimo_precio_compra, 0) / v.cotiz"),
                "antes del costeo: el costo de siempre a la cotización de la venta");
        assertTrue(sql.contains("WHERE :costeoDesde <= v.creado_en AND c.producto_id = vi.producto_id AND c.creado_en <= v.creado_en ORDER BY c.id DESC LIMIT 1"),
                "la fila vigente por el índice (producto_id, id DESC) y solo desde el costeo: por creado_en tardaba 53 s");
        assertTrue(sql.contains("COUNT(DISTINCT v.id) FILTER (WHERE v.cotiz IS NULL) AS sin_cotizacion"),
                "una venta sin cotización se cuenta para avisar, no suma 0 callada");
        assertTrue(sql.contains("AND (:filtrarSucursal = false OR v.sucursal_id IN (:sucursalIdList))"),
                "«Todas» no filtra por sucursal (#615)");
        assertTrue(sql.contains("WHERE cd.cobro_id = v.cobro_id AND cd.sucursal_id = v.sucursal_id"),
                "descuentos/aumentos por el índice (cobro_id, sucursal_id) (#615)");
    }

    @Test
    void lucroPorProductoEnMoneda() {
        String sql = sql(ProductoRepository.class, "findLucroPorProductoEnMoneda");
        reglasComunes(sql);
        assertTrue(sql.contains("GROUP BY pro.id, pro.descripcion"));
    }

    @Test
    void lucroPorFuncionarioEnMoneda() {
        String sql = sql(VentaItemRepository.class, "findLucroPorFuncionarioEnMoneda");
        reglasComunes(sql);
        assertTrue(sql.contains("GROUP BY u.id, per.nombre, u.nickname"));
    }

    @Test
    void costoPorItemDelDetalladoUsaLaMismaReglaQueElLucro() {
        String sql = sql(VentaItemRepository.class, "findCostoEnMonedaPorItem");
        assertTrue(sql.contains("WHERE v.id = :ventaId AND v.sucursal_id = :sucursalId"));
        assertTrue(sql.contains("CAST(:cotiz AS double precision) AS cotiz"), "la cotización la pone el service");
        assertTrue(sql.contains(("SELECT vi.id, " + LucroEnMonedaSql.COSTO_UNITARIO + " AS costo").replaceAll("\\s+", " ")));
        assertTrue(LucroEnMonedaSql.COLUMNAS.startsWith(
                "SUM(vi.cantidad * pre.cantidad * " + LucroEnMonedaSql.COSTO_UNITARIO + ") AS costo_total"));
    }
}
