package com.franco.dev.convenio;

import com.franco.dev.domain.financiero.enums.FuentePago;
import com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado;
import com.franco.dev.service.financiero.PagoProveedorService;
import com.franco.dev.service.operaciones.SolicitudPagoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * IT de #746 (F2b, pendiente de la auditoría de F2a): una solicitud de pago PRESTAMO o CONVENIO no se edita, no
 * cambia de estado, no se elimina, no se asigna a una caja y no se paga por ninguna de las vías comunes; una
 * GASTO con los mismos datos sigue pasando la misma guarda.
 *
 * NO corre en CI (no hay DB): se activa con -Dit.financiero=true.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles({"dev", "user-dev"})
@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "it.financiero", matches = "true")
class ConvenioBloqueoIT {

    private static final String MARCA = "IT-BLOQUEO-CONVENIO";

    @Autowired private SolicitudPagoService solicitudes;
    @Autowired private PagoProveedorService pagos;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        limpiar();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("ADMIN", "n/a", Collections.emptyList()));
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
        jdbc.update("delete from operaciones.solicitud_pago where numero_solicitud like ?", MARCA + "%");
    }

    private Long solicitud(String tipo) {
        Long moneda = jdbc.queryForObject("select id from financiero.moneda order by id limit 1", Long.class);
        return jdbc.queryForObject("insert into operaciones.solicitud_pago (estado, numero_solicitud, fecha_solicitud,"
                        + " moneda_id, monto_total, tipo) values (cast('SOLICITADO' as operaciones.solicitud_pago_estado),"
                        + " ?, now(), ?, 100000, ?) returning id", Long.class,
                MARCA + "-" + tipo + "-" + System.nanoTime(), moneda, tipo);
    }

    private static void bloqueada(Executable e) {
        Exception ex = assertThrows(Exception.class, e);
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("red de convenios"),
                "se esperaba el bloqueo del convenio y vino: " + ex);
    }

    private static PagoProveedorService.LineaPago lineaCaja(BigDecimal monto) {
        PagoProveedorService.LineaPago l = new PagoProveedorService.LineaPago();
        l.setFuente(FuentePago.CAJA_MAYOR);
        l.setCajaVirtualId(-1L);
        l.setMonto(monto);
        l.setMontoSolicitud(monto);
        return l;
    }

    private void todasLasViasBloqueadas(Long id) {
        BigDecimal cien = new BigDecimal("100000");
        bloqueada(() -> solicitudes.exigirEditable(id, EnumSet.allOf(SolicitudPagoEstado.class), "editar"));
        bloqueada(() -> solicitudes.actualizarEstado(id, SolicitudPagoEstado.CONCLUIDO));
        bloqueada(() -> solicitudes.cancelar(id, "motivo de prueba", null));
        bloqueada(() -> solicitudes.devolverACompras(id, "motivo de prueba", null));
        bloqueada(() -> solicitudes.eliminarSolicitud(id));
        bloqueada(() -> pagos.asignarACaja(id, null));
        bloqueada(() -> pagos.pagar(id, List.of(lineaCaja(cien)), null));
        PagoProveedorService.SolicitudConLineas s = new PagoProveedorService.SolicitudConLineas();
        s.setSolicitudId(id);
        s.setLineas(List.of(lineaCaja(cien)));
        bloqueada(() -> pagos.pagarLoteMixto(List.of(s), null));
        PagoProveedorService.PagoLote lote = new PagoProveedorService.PagoLote();
        lote.setSolicitudId(id);
        lote.setMonto(cien);
        bloqueada(() -> pagos.pagarLoteCajaMayor(-1L, List.of(lote), null));
        // Nada cambió.
        assertEquals("SOLICITADO", jdbc.queryForObject(
                "select cast(estado as text) from operaciones.solicitud_pago where id = ?", String.class, id));
        assertEquals(0, jdbc.queryForObject(
                "select coalesce(monto_pagado, 0) from operaciones.solicitud_pago where id = ?", BigDecimal.class, id).signum());
    }

    @Test
    void unPrestamoNoSeTocaPorLasViasComunes() {
        todasLasViasBloqueadas(solicitud("PRESTAMO"));
    }

    @Test
    void unaDeudaDeConvenioNoSeTocaPorLasViasComunes() {
        todasLasViasBloqueadas(solicitud("CONVENIO"));
    }

    @Test
    void unGastoSigueEditableComoAntes() {
        Long id = solicitud("GASTO");
        assertNotNull(solicitudes.exigirEditable(id, EnumSet.of(SolicitudPagoEstado.SOLICITADO), "editar"));
    }
}
