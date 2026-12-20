package com.franco.dev.fmc.service;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.rrhh.Vale;
import com.franco.dev.fmc.event.ValeResultadoEvent;
import com.franco.dev.fmc.model.PushNotificationRequest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** #794: lo que lee el funcionario cuando su vale se paga o se rechaza. */
class ValeResultadoTemplateTest {

    private PushNotificationRequest aviso(String monto, String simbolo, int decimales, String rechazo) {
        return aviso(monto, null, simbolo, decimales, rechazo);
    }

    private PushNotificationRequest aviso(String monto, String pedido, String simbolo, int decimales, String rechazo) {
        Moneda m = new Moneda();
        m.setSimbolo(simbolo);
        m.setDecimales(decimales);
        Vale v = new Vale();
        v.setMoneda(m);
        v.setMonto(new BigDecimal(monto));
        v.setMontoSolicitado(pedido != null ? new BigDecimal(pedido) : null);
        v.setMotivoRechazo(rechazo);
        return new NotificationTemplateService().valeResultado(new ValeResultadoEvent(this, v));
    }

    @Test
    void pagadoYRechazado() {
        PushNotificationRequest pagado = aviso("300000.00", "Gs.", 0, null);
        assertEquals("Vale pagado", pagado.getTitle());
        assertEquals("Tu vale de Gs. 300.000 fue pagado.", pagado.getMessage());
        assertEquals("RRHH_VALE_RESULTADO", pagado.getType());

        PushNotificationRequest rechazado = aviso("100", "R$", 2, "Ya tenés dos vales");
        assertEquals("Vale rechazado", rechazado.getTitle());
        assertEquals("Tu vale de R$ 100,00 fue rechazado: Ya tenés dos vales", rechazado.getMessage());
    }

    @Test
    void conMontoMenorDiceTambienLoPedido() {
        assertEquals("Tu vale de Gs. 300.000 fue pagado. Habías pedido Gs. 500.000.",
                aviso("300000", "500000.00", "Gs.", 0, null).getMessage());
        assertEquals("Tu vale de Gs. 500.000 fue pagado.",
                aviso("500000", "500000.00", "Gs.", 0, null).getMessage());
        assertEquals("Tu vale de Gs. 500.000 fue rechazado: No hay saldo",
                aviso("300000", "500000.00", "Gs.", 0, "No hay saldo").getMessage());
    }
}
