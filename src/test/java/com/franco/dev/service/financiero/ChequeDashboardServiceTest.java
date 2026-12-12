package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.domain.financiero.Chequera;
import com.franco.dev.domain.financiero.enums.EstadoCheque;
import com.franco.dev.domain.financiero.enums.EstadoChequera;
import com.franco.dev.repository.financiero.ChequeRepository;
import com.franco.dev.repository.financiero.ChequeraRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Dashboard de cheques: agrupación por día de pago. */
class ChequeDashboardServiceTest {

    private ChequeRepository chequeRepository;
    private ChequeraRepository chequeraRepository;
    private ChequeDashboardService service;
    private ChequeGestionService chequeGestionService;

    @BeforeEach
    void setUp() {
        chequeRepository = mock(ChequeRepository.class);
        chequeraRepository = mock(ChequeraRepository.class);
        chequeGestionService = mock(ChequeGestionService.class);
        service = new ChequeDashboardService(chequeRepository, chequeraRepository, chequeGestionService);
    }

    private Cheque cheque(String fechaPago, double total) {
        Cheque c = new Cheque();
        c.setFechaPago(LocalDateTime.parse(fechaPago + "T00:00:00"));
        c.setTotal(total);
        return c;
    }

    @Test
    void resumen_por_dia_agrupa_y_suma_por_fecha_de_pago() {
        // El resumen pasa por el filtro del tablero (issue #601); sin tipo de fecha, por fecha de pago.
        when(chequeRepository.filtrarTablero(any(), any(), any(), any(), any(), anyBoolean(), any(), any(), any(), any(), any())).thenReturn(Arrays.asList(
                cheque("2026-08-12", 100000),
                cheque("2026-08-12", 50000),   // mismo día → se suma
                cheque("2026-08-20", 30000)
        ));

        List<ChequeDashboardService.ResumenDia> r = service.resumenPorDia(
                LocalDateTime.now(), LocalDateTime.now(), null, null, null);

        assertEquals(2, r.size());
        assertEquals("2026-08-12", r.get(0).getFecha());   // ordenado por fecha (TreeMap)
        assertEquals(150000.0, r.get(0).getTotal());
        assertEquals(2, r.get(0).getCantidad());
        assertEquals("2026-08-20", r.get(1).getFecha());
        assertEquals(30000.0, r.get(1).getTotal());
        assertEquals(1, r.get(1).getCantidad());
    }

    private void filtrarConTexto(String texto) {
        ChequeDashboardService.Filtro f = new ChequeDashboardService.Filtro();
        f.setDesde(LocalDateTime.now());
        f.setHasta(LocalDateTime.now());
        f.setTexto(texto);
        service.filtrar(f);
    }

    @Test
    void el_texto_llega_sin_acentos_y_en_mayusculas() {
        // Desk #767: «garcía» no encontraba «GARCIA» (ni al revés): el repositorio compara sin acentos.
        filtrarConTexto("  garcía ñandú ");
        verify(chequeRepository).filtrarTablero(any(), any(), any(), any(), any(), anyBoolean(), any(), any(),
                eq("%GARCIA NANDU%"), eq(""), any());
    }

    @Test
    void un_numero_pide_el_exacto_primero() {
        // Con «contiene» sobre todas las fechas, el tope de 500 podía dejar afuera el cheque con ese Nº justo.
        filtrarConTexto("0303644");
        verify(chequeRepository).filtrarTablero(any(), any(), any(), any(), any(), anyBoolean(), any(), any(),
                eq("%0303644%"), eq("303644"), any());
    }

    @Test
    void sin_texto_no_filtra() {
        filtrarConTexto("   ");
        verify(chequeRepository).filtrarTablero(any(), any(), any(), any(), any(), anyBoolean(), any(), any(),
                isNull(), eq(""), any());
    }

    private org.springframework.data.domain.Pageable paginaPedida(String orden, String direccion, int page, int size,
                                                                ChequeDashboardService.Filtro f) {
        org.mockito.ArgumentCaptor<org.springframework.data.domain.Pageable> pag =
                org.mockito.ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        service.paginar(f, page, size, orden, direccion);
        verify(chequeRepository).paginarTablero(any(), any(), any(), any(), any(), anyBoolean(), any(), any(), any(),
                pag.capture());
        return pag.getValue();
    }

    private static String orden(org.springframework.data.domain.Sort sort) {
        StringBuilder sb = new StringBuilder();
        sort.forEach(o -> sb.append(sb.length() > 0 ? ", " : "").append(o.getProperty()).append(' ').append(o.getDirection()));
        return sb.toString();
    }

    @Test
    void la_columna_elegida_ordena_y_el_id_desempata() {
        // El Sort va después del «exacto primero» de la query: si el id fuera antes, la columna no ordenaría nada.
        assertEquals("total DESC, id DESC", orden(paginaPedida("monto", "desc", 0, 25, new ChequeDashboardService.Filtro()).getSort()));
    }

    @Test
    void cada_columna_del_tablero_tiene_su_expresion() {
        assertEquals("ch.nombre ASC, id DESC", orden(ChequeDashboardService.ordenTablero("chequera", "asc", "")));
        assertEquals("upper(coalesce(c.beneficiario, pe.nombre)) ASC, id DESC",
                orden(ChequeDashboardService.ordenTablero("beneficiario", null, "")));
        assertEquals("coalesce(c.fechaEntrega, c.creadoEn) DESC, id DESC",
                orden(ChequeDashboardService.ordenTablero("fechaEmision", "DESC", "")));
        assertEquals("numero ASC, id DESC", orden(ChequeDashboardService.ordenTablero("numero", "asc", "")));
        assertEquals("fechaPago ASC, id DESC", orden(ChequeDashboardService.ordenTablero("fechaPago", "asc", "")));
        assertEquals("estado ASC, id DESC", orden(ChequeDashboardService.ordenTablero("estado", "asc", "")));
    }

    /** El JPQL que arma Spring con la query real de paginarTablero y el Sort del servicio (sin base: lo que llega a Hibernate). */
    private static String jpqlOrdenado(String orden, String direccion, String exacto) {
        String query = "select c from Cheque c left join c.chequera ch left join c.proveedor pr left join pr.persona pe "
                + ChequeRepository.WHERE_TABLERO;
        String jpql = org.springframework.data.jpa.repository.query.QueryUtils.applySorting(query,
                ChequeDashboardService.ordenTablero(orden, direccion, exacto), "c");
        return jpql.substring(jpql.lastIndexOf(" like :texto) ") + " like :texto) ".length()).trim();
    }

    @Test
    void el_orden_llega_a_la_query_con_un_solo_order_by_y_un_solo_alias() {
        // Spring antepone el alias a las propiedades sin paréntesis ni alias de join («c.id» quedaba «c.c.id»), y no ve
        // un «order by case …» ya escrito en la query (agregaba un segundo order by).
        assertEquals("order by c.total desc, c.id desc", jpqlOrdenado("monto", "desc", ""));
        assertEquals("order by c.id desc", jpqlOrdenado(null, null, ""));
        assertEquals("order by ch.nombre asc, c.id desc", jpqlOrdenado("chequera", "asc", ""));
        assertEquals("order by upper(coalesce(c.beneficiario, pe.nombre)) asc, c.id desc",
                jpqlOrdenado("beneficiario", "asc", ""));
        assertEquals("order by coalesce(c.fechaEntrega, c.creadoEn) desc, c.id desc", jpqlOrdenado("fechaEmision", "desc", ""));
        assertEquals("order by c.numero asc, c.id desc", jpqlOrdenado("numero", "asc", ""));
        assertEquals("order by c.fechaPago asc, c.id desc", jpqlOrdenado("fechaPago", "asc", ""));
        assertEquals("order by c.estado asc, c.id desc", jpqlOrdenado("estado", "asc", ""));
    }

    @Test
    void un_numero_va_primero_aunque_se_ordene_por_otra_columna() {
        assertEquals("order by case when str(c.numero) = '303644' then 0 else 1 end asc, c.total desc, c.id desc",
                jpqlOrdenado("monto", "desc", "303644"));
        // Solo dígitos: cualquier otra cosa no entra a la expresión.
        assertEquals("order by c.id desc", jpqlOrdenado(null, null, "1' or '1'='1"));
    }

    @Test
    void sin_columna_o_desconocida_va_del_mas_nuevo_al_mas_viejo() {
        // La columna va a la query sin validar: lo que no está en la lista no llega.
        assertEquals("id DESC", orden(ChequeDashboardService.ordenTablero(null, "asc", "")));
        assertEquals("id DESC", orden(ChequeDashboardService.ordenTablero("c.id; drop table x", "asc", "")));
    }

    @Test
    void pagina_y_tamano_fuera_de_rango_se_recortan() {
        org.springframework.data.domain.Pageable p = paginaPedida(null, null, -3, 999999, new ChequeDashboardService.Filtro());
        assertEquals(0, p.getPageNumber());
        assertEquals(5000, p.getPageSize());
        org.mockito.Mockito.reset(chequeRepository);
        assertEquals(1, paginaPedida(null, null, 2, 0, new ChequeDashboardService.Filtro()).getPageSize());
    }

    @Test
    void sin_rango_la_pagina_no_limita_por_fecha() {
        // Las puntas nulas se reemplazan por topes: un LocalDateTime nulo en «between» no trae nada.
        service.paginar(new ChequeDashboardService.Filtro(), 0, 25, null, null);
        verify(chequeRepository).paginarTablero(any(), argThat(d -> d.getYear() == 1900), argThat(h -> h.getYear() == 9999),
                any(), any(), anyBoolean(), any(), any(), any(), any());
    }

    @Test
    void el_resumen_suma_todo_el_filtro_y_la_lista_sigue_con_tope() {
        // Con el tope de la lista, más de 500 cheques en el filtro hacían que el KPI sumara de menos.
        service.resumenPorDia(new ChequeDashboardService.Filtro());
        verify(chequeRepository).filtrarTablero(any(), argThat(d -> d.getYear() == 1900), argThat(h -> h.getYear() == 9999),
                any(), any(), anyBoolean(), any(), any(), any(), any(), argThat(p -> p.isUnpaged()));
        filtrarConTexto(null);
        verify(chequeRepository).filtrarTablero(any(), any(), any(), any(), any(), anyBoolean(), any(), any(), any(), any(),
                argThat(p -> p.isPaged() && p.getPageSize() == 500));
    }

    private static Chequera chequera(long id, EstadoChequera estado) {
        Chequera ch = new Chequera();
        ch.setId(id);
        ch.setEstado(estado);
        return ch;
    }

    @Test
    void la_chequera_agotada_con_cheques_pendientes_sigue_en_los_saldos() {
        // Antes solo entraban las ACTIVA: al agotarse la chequera su diferido desaparecía de lo pendiente.
        Chequera activa = chequera(1L, EstadoChequera.ACTIVA);
        Chequera agotada = chequera(2L, EstadoChequera.AGOTADA);
        Chequera agotadaSinPendientes = chequera(3L, EstadoChequera.AGOTADA);
        Cheque diferido = cheque("2026-12-20", 200000);
        diferido.setChequera(agotada);
        Cheque emitido = cheque("2026-11-12", 300000);
        emitido.setChequera(agotada);
        when(chequeraRepository.findByEstadoOrderByIdDesc(EstadoChequera.ACTIVA)).thenReturn(Collections.singletonList(activa));
        when(chequeRepository.filtrarPorFechaPago(any(), any(), isNull(), isNull(), eq(EstadoCheque.DIFERIDO)))
                .thenReturn(Collections.singletonList(diferido));
        when(chequeRepository.filtrarPorFechaPago(any(), any(), isNull(), isNull(), eq(EstadoCheque.EMITIDO)))
                .thenReturn(Collections.singletonList(emitido));
        // Un diferido con pago después de «hasta»: no suma a lo pendiente, pero su chequera igual entra.
        Chequera agotadaFutura = chequera(4L, EstadoChequera.AGOTADA);
        Cheque futuro = cheque("2027-03-01", 700000);
        futuro.setChequera(agotadaFutura);
        LocalDateTime hasta = LocalDateTime.parse("2026-12-31T23:59:00");
        when(chequeRepository.filtrarPorFechaPago(any(), argThat(h -> h != null && h.getYear() == 9999), isNull(), isNull(),
                eq(EstadoCheque.DIFERIDO))).thenReturn(Arrays.asList(diferido, futuro));

        List<ChequeDashboardService.SaldoChequera> r = service.saldosPorChequera(hasta, null);

        assertEquals(3, r.size());
        assertEquals(1L, r.get(0).getChequera().getId());
        assertEquals(0.0, r.get(0).getPendienteHastaFecha());
        assertEquals(2L, r.get(2).getChequera().getId());
        assertEquals(500000.0, r.get(2).getPendienteHastaFecha());
        assertEquals(4L, r.get(1).getChequera().getId());
        assertEquals(0.0, r.get(1).getPendienteHastaFecha());
        assertTrue(r.stream().noneMatch(x -> x.getChequera() == agotadaSinPendientes));
    }
}
