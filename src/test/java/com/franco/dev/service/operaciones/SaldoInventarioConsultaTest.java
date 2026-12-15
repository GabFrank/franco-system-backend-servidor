package com.franco.dev.service.operaciones;

import com.franco.dev.domain.operaciones.dto.ProductoSaldoDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Listados de saldos del control de inventario (#676). Sin base: arma el SQL, los parametros y la
 * pagina. La comparacion contra los JPQL anteriores con datos reales esta en SaldosPaginadosIT y en
 * la prueba por API del PR.
 */
class SaldoInventarioConsultaTest {

    private NamedParameterJdbcTemplate jdbc;
    private SaldoInventarioConsulta consulta;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        consulta = new SaldoInventarioConsulta();
        ReflectionTestUtils.setField(consulta, "jdbc", jdbc);
    }

    // ---------- SQL: orden total (#674), filtros y suma antes del join ----------

    @Test
    void elOrdenTerminaEnUnaClaveUnica() {
        assertTrue(SaldoInventarioConsulta.sqlConSaldo(SaldoInventarioConsulta.Signo.POSITIVO, null, null)
                .contains("ORDER BY s.saldo DESC, s.producto_id ASC, s.sucursal_id ASC LIMIT"));
        assertTrue(SaldoInventarioConsulta.sqlConSaldo(SaldoInventarioConsulta.Signo.NEGATIVO, null, null)
                .contains("ORDER BY s.saldo ASC, s.producto_id ASC, s.sucursal_id ASC LIMIT"));
        assertTrue(SaldoInventarioConsulta.sqlFaltantes(null).trim()
                .endsWith("ORDER BY pag.descripcion ASC, pag.id ASC"));
        assertTrue(SaldoInventarioConsulta.sqlFaltantes(null)
                .contains("ORDER BY p.descripcion ASC, p.id ASC     LIMIT"));
    }

    @Test
    void sumaPorProductoYSucursalAntesDeTraerLaDescripcion() {
        String sql = SaldoInventarioConsulta.sqlConSaldo(SaldoInventarioConsulta.Signo.POSITIVO, 1L, null);
        int suma = sql.indexOf("GROUP BY ms.producto_id, ms.sucursal_id");
        int join = sql.indexOf("JOIN productos.producto p");
        assertTrue(suma > 0 && join > suma, sql);
        assertFalse(sql.contains("GROUP BY ms.producto_id, ms.sucursal_id, p.descripcion"), sql);
        assertTrue(sql.contains("COUNT(*) OVER () AS total"), sql);
    }

    @ParameterizedTest
    @EnumSource(SaldoInventarioConsulta.Signo.class)
    void losFiltrosSoloEntranSiVienen(SaldoInventarioConsulta.Signo signo) {
        String todas = SaldoInventarioConsulta.sqlConSaldo(signo, null, null);
        assertFalse(todas.contains(":sucursalId"), todas);
        assertFalse(todas.contains(":productoId"), todas);

        String ambos = SaldoInventarioConsulta.sqlConSaldo(signo, 3L, 7L);
        assertTrue(ambos.contains("AND ms.sucursal_id = :sucursalId"), ambos);
        assertTrue(ambos.contains("AND ms.producto_id = :productoId"), ambos);
        assertTrue(ambos.contains("HAVING SUM(ms.cantidad) " + signo.condicion), ambos);

        String contar = SaldoInventarioConsulta.sqlContarConSaldo(signo, 3L, 7L);
        assertTrue(contar.contains("HAVING SUM(ms.cantidad) " + signo.condicion), contar);
        assertFalse(contar.contains("LIMIT"), contar);
    }

    @Test
    void faltantesMismoCriterioQueAntes() {
        String sql = SaldoInventarioConsulta.sqlFaltantes(null);
        assertTrue(sql.contains("WHERE p.activo = true"), sql);
        assertFalse(sql.contains(":productoId"), sql);
        assertTrue(sql.contains("p.id NOT IN ("), sql);
        assertTrue(sql.contains("WHERE inv.sucursal_id = :sucursalId"), sql);
        assertTrue(sql.contains("ipi.creado_en BETWEEN :fechaInicio AND :fechaFin"), sql);
        assertTrue(sql.contains("ms.producto_id = pag.id AND ms.sucursal_id = :sucursalId"), sql);
        assertTrue(sql.contains("AND ms.estado = true), 0) AS saldo"), sql);
        assertTrue(SaldoInventarioConsulta.sqlFaltantes(9L).contains("AND p.id = :productoId"));
        assertTrue(SaldoInventarioConsulta.sqlContarFaltantes(9L).startsWith("SELECT COUNT(*) FROM productos.producto p"));
    }

    // ---------- Pagina ----------

    @Test
    void unaSolaConsultaCuandoHayFilas() throws Exception {
        devolver(fila(10L, "ARROZ", 1L, 5.5, 37L), fila(11L, "AZUCAR", 1L, 2.0, 37L));

        Page<ProductoSaldoDto> page = consulta.conCantidadPositiva(1L, null, PageRequest.of(1, 2));

        assertEquals(37, page.getTotalElements());
        assertEquals(19, page.getTotalPages());
        assertTrue(page.hasNext());
        assertEquals(2, page.getContent().size());
        ProductoSaldoDto a = page.getContent().get(0);
        assertEquals(10L, a.getProductoId());
        assertEquals("ARROZ", a.getProductoDescripcion());
        assertEquals(1L, a.getSucursalId());
        assertEquals(5.5, a.getSaldoTotal());
        verify(jdbc, never()).queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class));
    }

    @Test
    void parametrosConTipoParaQueLosNulosAnden() throws Exception {
        devolver();
        consulta.conCantidadNegativa(null, null, PageRequest.of(0, 15));

        MapSqlParameterSource p = parametros();
        assertNull(p.getValue("sucursalId"));
        assertEquals(Types.BIGINT, p.getSqlType("sucursalId"));
        assertEquals(Types.BIGINT, p.getSqlType("productoId"));
        assertEquals(15, p.getValue("size"));
        assertEquals(0L, p.getValue("offset"));
    }

    @Test
    void primeraPaginaVaciaEsCeroSinContarAparte() throws Exception {
        devolver();
        Page<ProductoSaldoDto> page = consulta.conCantidadPositiva(1L, null, PageRequest.of(0, 15));
        assertEquals(0, page.getTotalElements());
        assertFalse(page.hasNext());
        verify(jdbc, never()).queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class));
    }

    @Test
    void masAllaDelFinalCuentaAparteYDaElTotalReal() throws Exception {
        devolver();
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(40L);

        Page<ProductoSaldoDto> page = consulta.conCantidadPositiva(null, null, PageRequest.of(10, 15));

        assertEquals(40, page.getTotalElements());
        assertEquals(3, page.getTotalPages());
        assertFalse(page.hasNext());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertTrue(sql.getValue().startsWith("SELECT COUNT(*)"), sql.getValue());
        assertTrue(sql.getValue().contains("HAVING SUM(ms.cantidad) > 0"), sql.getValue());
    }

    @Test
    void faltantesLlevanLaSucursalPedidaYLasFechas() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(5L);
        when(rs.getString("descripcion")).thenReturn("SAL");
        when(rs.getDouble("saldo")).thenReturn(0.0);
        when(rs.getLong("total")).thenReturn(1L);
        devolver(rs);
        LocalDateTime ini = LocalDateTime.of(2026, 11, 1, 0, 0);
        LocalDateTime fin = LocalDateTime.of(2026, 11, 13, 23, 59, 59);

        Page<ProductoSaldoDto> page = consulta.faltantes(4L, null, ini, fin, PageRequest.of(0, 15));

        assertEquals(1, page.getTotalElements());
        ProductoSaldoDto f = page.getContent().get(0);
        assertEquals(5L, f.getProductoId());
        assertEquals(4L, f.getSucursalId());
        assertEquals(0.0, f.getSaldoTotal());
        MapSqlParameterSource p = parametros();
        assertEquals(Timestamp.valueOf(ini), p.getValue("fechaInicio"));
        assertEquals(Timestamp.valueOf(fin), p.getValue("fechaFin"));
        assertEquals(Types.TIMESTAMP, p.getSqlType("fechaFin"));
    }

    @Test
    void faltantesConFechaNulaNoRevienta() throws Exception {
        devolver();
        consulta.faltantes(4L, null, null, null, PageRequest.of(0, 15));
        MapSqlParameterSource p = parametros();
        assertNull(p.getValue("fechaInicio"));
        assertEquals(Types.TIMESTAMP, p.getSqlType("fechaInicio"));
    }

    // ---------- ayudas ----------

    private static ResultSet fila(long productoId, String descripcion, long sucursalId, double saldo, long total)
            throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("producto_id")).thenReturn(productoId);
        when(rs.getString("descripcion")).thenReturn(descripcion);
        when(rs.getLong("sucursal_id")).thenReturn(sucursalId);
        when(rs.getDouble("saldo")).thenReturn(saldo);
        when(rs.getLong("total")).thenReturn(total);
        return rs;
    }

    @SuppressWarnings("unchecked")
    private void devolver(ResultSet... filas) {
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<ProductoSaldoDto> mapper = inv.getArgument(2);
            List<ProductoSaldoDto> out = new ArrayList<>();
            for (int i = 0; i < filas.length; i++) {
                out.add(mapper.mapRow(filas[i], i));
            }
            return filas.length == 0 ? Collections.emptyList() : out;
        });
    }

    @SuppressWarnings("unchecked")
    private MapSqlParameterSource parametros() {
        ArgumentCaptor<SqlParameterSource> p = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(anyString(), p.capture(), any(RowMapper.class));
        return (MapSqlParameterSource) p.getValue();
    }
}
