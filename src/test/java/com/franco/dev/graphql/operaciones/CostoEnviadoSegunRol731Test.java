package com.franco.dev.graphql.operaciones;

import com.franco.dev.domain.operaciones.DevolucionItem;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.graphql.operaciones.input.DevolucionItemInput;
import com.franco.dev.service.productos.PrecioSecurityFalso;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

/** #731: el costo que manda el cliente al guardar solo vale con rol de costo. */
class CostoEnviadoSegunRol731Test {

    private static <T> T sinConstructor(Class<T> c) {
        return new ObjenesisStd().newInstance(c);
    }

    @Test
    void costoDeDevolucionDelClienteSoloConRol() {
        DevolucionItemGraphQL r = sinConstructor(DevolucionItemGraphQL.class);
        Presentacion pres = new Presentacion();
        pres.setId(9L);
        DevolucionItem existente = new DevolucionItem();
        existente.setPresentacion(pres);
        existente.setCostoUnitario(6000.0);
        DevolucionItemInput input = new DevolucionItemInput();
        input.setCostoUnitario(1.0);
        input.setPresentacionId(9L);

        ReflectionTestUtils.setField(r, "precioSeg", new PrecioSecurityFalso("VER PRECIO COSTO"));
        assertEquals(1.0, r.costoUnitarioSegunRol(input, existente));

        ReflectionTestUtils.setField(r, "precioSeg", new PrecioSecurityFalso("VER TRANSFERENCIA"));
        assertEquals(6000.0, r.costoUnitarioSegunRol(input, existente)); // conserva el que había
        input.setPresentacionId(10L);
        assertNull(r.costoUnitarioSegunRol(input, existente)); // otra presentación: lo calcula el central
        assertNull(r.costoUnitarioSegunRol(input, null)); // ítem nuevo: lo calcula el central
    }

    @Test
    void costoDeTransferenciaDesdeComprasSeIgnoraSinRol() {
        TransferenciaItemGraphQL r = sinConstructor(TransferenciaItemGraphQL.class);
        ReflectionTestUtils.setField(r, "precioSeg", new PrecioSecurityFalso("CREAR TRANSFERENCIA"));
        assertNull(r.costoSegunRol(9000.0));
        ReflectionTestUtils.setField(r, "precioSeg", new PrecioSecurityFalso("EDITAR PRODUCTOS"));
        assertEquals(9000.0, r.costoSegunRol(9000.0));
        assertNull(r.costoSegunRol(null));
    }
}
