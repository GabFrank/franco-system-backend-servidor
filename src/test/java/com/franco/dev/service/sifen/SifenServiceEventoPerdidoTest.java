package com.franco.dev.service.sifen;

import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.EventoCancelacionDE;
import com.franco.dev.domain.financiero.enums.EstadoEvento;
import com.franco.dev.service.financiero.EventoCancelacionDEService;
import com.franco.dev.service.sifen.util.SifenEventoParser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SIFEN cancelo el documento pero la respuesta se perdio: al consultarlo aparece un evento que no esta
 * en la base. Se creaba sin documento_electronico_id (NOT NULL), el INSERT fallaba y el catch lo
 * escondia: el documento seguia APROBADO para siempre.
 */
class SifenServiceEventoPerdidoTest {

    @Test
    void elEventoRecuperadoSeGuardaConSuDocumento() {
        EventoCancelacionDEService eventos = mock(EventoCancelacionDEService.class);
        when(eventos.findByEventoId(any(), anyLong())).thenReturn(Optional.empty());
        SifenService service = new SifenService(null, null, null, null, null, null, null, null, null, null, null);
        ReflectionTestUtils.setField(service, "eventoCancelacionDEService", eventos);

        DocumentoElectronico de = new DocumentoElectronico();
        de.setId(7L);
        de.setSucursalId(24L);
        SifenEventoParser.EventoCancelacion enSifen = new SifenEventoParser.EventoCancelacion();
        enSifen.setEventoId("123");
        enSifen.setEstadoResultado("Aprobado");

        service.procesarEventoCancelacion(de, enSifen);

        ArgumentCaptor<EventoCancelacionDE> guardado = ArgumentCaptor.forClass(EventoCancelacionDE.class);
        verify(eventos).save(guardado.capture());
        assertEquals(7L, guardado.getValue().getDocumentoElectronicoId());
        assertEquals(24L, guardado.getValue().getSucursalId());
        assertEquals(EstadoEvento.APROBADO, guardado.getValue().getEstado());
    }
}
