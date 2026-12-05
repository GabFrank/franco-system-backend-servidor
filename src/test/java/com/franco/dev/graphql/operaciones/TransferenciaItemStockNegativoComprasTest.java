package com.franco.dev.graphql.operaciones;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.operaciones.ConfiguracionTransferencia;
import com.franco.dev.domain.operaciones.Transferencia;
import com.franco.dev.domain.operaciones.TransferenciaItem;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.service.operaciones.ConfiguracionTransferenciaService;
import com.franco.dev.service.operaciones.MovimientoStockService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

/**
 * #729: el central bloquea un item nuevo desde COMPRAS con stock negativo cuando la configuración
 * no lo permite, igual que decidirAvisoStock del desktop (que ya no recibe el número sin el rol).
 */
class TransferenciaItemStockNegativoComprasTest {

    private static final Long PRODUCTO = 100L;
    private static final Long ORIGEN = 7L;

    private TransferenciaItemGraphQL resolver(double stock, Boolean permitir) {
        MovimientoStockService ms = mock(MovimientoStockService.class);
        when(ms.stockByProductoIdAndSucursalId(PRODUCTO, ORIGEN)).thenReturn(stock);
        ConfiguracionTransferenciaService config = mock(ConfiguracionTransferenciaService.class);
        ConfiguracionTransferencia c = new ConfiguracionTransferencia();
        c.setPermitirStockNegativo(permitir);
        when(config.findOrCreate()).thenReturn(c);
        TransferenciaItemGraphQL r = new TransferenciaItemGraphQL();
        ReflectionTestUtils.setField(r, "movimientoStockService", ms);
        ReflectionTestUtils.setField(r, "configuracionTransferenciaService", config);
        return r;
    }

    private static TransferenciaItem item(String origen) {
        Sucursal s = new Sucursal();
        s.setId(ORIGEN);
        s.setNombre(origen);
        Transferencia t = new Transferencia();
        t.setSucursalOrigen(s);
        Producto p = new Producto();
        p.setId(PRODUCTO);
        Presentacion pr = new Presentacion();
        pr.setProducto(p);
        TransferenciaItem i = new TransferenciaItem();
        i.setTransferencia(t);
        i.setPresentacionPreTransferencia(pr);
        return i;
    }

    @Test
    void negativoSinPermisoSeBloquea() {
        assertThrows(GraphQLException.class,
                () -> resolver(-5, false).validarStockNegativoDesdeCompras(item("COMPRAS")));
    }

    @Test
    void negativoConPermisoPasa() {
        assertDoesNotThrow(() -> resolver(-5, true).validarStockNegativoDesdeCompras(item("COMPRAS")));
    }

    @Test
    void ceroYPositivoPasanSinMirarLaConfiguracion() {
        assertDoesNotThrow(() -> resolver(0, false).validarStockNegativoDesdeCompras(item("COMPRAS")));
        assertDoesNotThrow(() -> resolver(3, false).validarStockNegativoDesdeCompras(item("COMPRAS")));
    }

    @Test
    void otraSucursalNoSeValidaAca() {
        // Fuera de COMPRAS el aviso con confirmación sigue en el cliente, como hasta ahora.
        assertDoesNotThrow(() -> resolver(-5, false).validarStockNegativoDesdeCompras(item("CENTRO")));
    }
}
