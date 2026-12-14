package com.franco.dev.convenio;

import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** F3 de la red de convenios (#746): reglas sin base. */
class ConvenioFuncionarioUnitTest {

    @Test
    void documentosDeRellenoNoIdentificanANadie() {
        assertTrue(ConvenioFuncionarioReceptor.esRelleno(null));
        assertTrue(ConvenioFuncionarioReceptor.esRelleno("123"));
        assertTrue(ConvenioFuncionarioReceptor.esRelleno("1212"));
        assertTrue(ConvenioFuncionarioReceptor.esRelleno("123123"));
        assertTrue(ConvenioFuncionarioReceptor.esRelleno("00000"));
        assertTrue(ConvenioFuncionarioReceptor.esRelleno("1111111"));
        assertTrue(ConvenioFuncionarioReceptor.esRelleno("1234567"));
        assertFalse(ConvenioFuncionarioReceptor.esRelleno("4452645"));
        assertFalse(ConvenioFuncionarioReceptor.esRelleno("80012345-6"));
    }

    @Test
    void elAltaLlevaSoloLosDatosAcordados() {
        Map<String, Object> f = new HashMap<>();
        f.put("id", 182L);
        f.put("documento", "3.995.311");
        f.put("nombre", "JOSE GIMENEZ");
        f.put("fecha_ingreso", Timestamp.valueOf("2024-03-01 00:00:00"));
        f.put("sueldo", 1);
        Map<String, Object> p = ConvenioFuncionarioEmisor.payloadAlta(f, 7);
        assertEquals("182", p.get("idRemoto"));
        assertEquals("CI", p.get("tipoDoc"));
        assertEquals("3995311", p.get("documentoCanonico"));
        assertEquals(7L, p.get("version"));
        assertEquals("2024-03-01", p.get("fechaIngreso"));
        assertEquals(java.util.Set.of("idRemoto", "tipoDoc", "documento", "documentoCanonico", "nombre", "version", "fechaIngreso"), p.keySet());
    }

    @Test
    void documentoInvalidoViajaSinCanonicoParaQueseRevise() {
        Map<String, Object> f = new HashMap<>();
        f.put("id", 5L);
        f.put("documento", "S/D");
        Map<String, Object> p = ConvenioFuncionarioEmisor.payloadAlta(f, 1);
        assertNull(p.get("documentoCanonico"));
    }
}
