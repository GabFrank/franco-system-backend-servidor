package com.franco.dev.service.sifen.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Cada cancelacion lleva su propia respuesta: con la de otro evento se daria por cancelada una factura vigente. */
class SifenEventoParserCancelacionTest {

    @Test
    void laCancelacionRechazadaNoHeredaElAprobadoDeLaNominacion() {
        SifenEventoParser.EventoCancelacion evento = unica(
                evento("1", "rGEveNom") + respuesta("Aprobado") + evento("2", "rGeVeCan") + respuesta("Rechazado"));

        assertEquals("2", evento.getEventoId());
        assertEquals("Rechazado", evento.getEstadoResultado());
    }

    @Test
    void sinRespuestaPropiaQuedaSinEstado() {
        assertNull(unica(evento("1", "rGEveNom") + respuesta("Aprobado") + evento("2", "rGeVeCan")).getEstadoResultado());
    }

    @Test
    void conUnSoloEventoLaRespuestaEsLaSuyaEsteDondeEste() {
        assertEquals("Aprobado", unica(evento("1", "rGeVeCan") + respuesta("Aprobado")).getEstadoResultado());
        assertEquals("Aprobado", unica(respuesta("Aprobado") + evento("1", "rGeVeCan")).getEstadoResultado());
    }

    private static SifenEventoParser.EventoCancelacion unica(String contenido) {
        List<SifenEventoParser.EventoCancelacion> eventos = SifenEventoParser.extraerEventosCancelacion(
                "<rContDe><xContEv>" + contenido + "</xContEv></rContDe><!-- resto de la respuesta -->");
        assertEquals(1, eventos.size());
        return eventos.get(0);
    }

    private static String evento(String id, String tipo) {
        return "<rGesEve><rEve Id=\"" + id + "\"><gGroupTiEvt><" + tipo + "><Id>cdc</Id></" + tipo
                + "></gGroupTiEvt></rEve></rGesEve>";
    }

    private static String respuesta(String estado) {
        return "<rResEnviEventoDe><gResProcEVe><dEstRes>" + estado + "</dEstRes></gResProcEVe></rResEnviEventoDe>";
    }
}
