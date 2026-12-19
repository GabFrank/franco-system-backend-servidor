package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.rrhh.enums.FuncionarioDocumentoTipo;
import com.franco.dev.repository.rrhh.FuncionarioDocumentoRepository;
import com.franco.dev.repository.rrhh.FuncionarioUbicacionRepository;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.rrhh.dto.RrhhIncompletosPageDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** «Legajos por completar» mira los mismos datos que el pedido de vale, más los que carga RRHH (#794). */
class DashboardRrhhIncompletosTest {

    private static Funcionario funcionario(long id, boolean conSueldo) {
        Persona p = new Persona();
        p.setNombre("F" + id);
        p.setDocumento("1" + id);
        p.setNacimiento(LocalDateTime.of(1990, 1, 1, 0, 0));
        p.setSexo("M");
        p.setDireccion("X");
        p.setCiudad(new com.franco.dev.domain.general.Ciudad());
        p.setTelefono("0981123456");
        Funcionario f = new Funcionario();
        f.setId(id);
        f.setActivo(true);
        f.setPersona(p);
        f.setContactoEmergenciaNombre("MARIA");
        f.setContactoEmergenciaTelefono("0981654321");
        f.setCargo(new com.franco.dev.domain.empresarial.Cargo());
        f.setFechaIngreso(LocalDateTime.now());
        if (conSueldo) f.setSueldo(BigDecimal.TEN);
        return f;
    }

    @Test
    void sumaLaUbicacionALosDatosDeRrhh() {
        FuncionarioService funcionarios = mock(FuncionarioService.class);
        FuncionarioUbicacionRepository ubicaciones = mock(FuncionarioUbicacionRepository.class);
        when(funcionarios.findAll2()).thenReturn(Arrays.asList(
                funcionario(1, true), funcionario(2, true), funcionario(3, false)));
        when(ubicaciones.findFuncionariosConUbicacion()).thenReturn(Collections.singleton(1L));
        FuncionarioDocumentoRepository documentos = mock(FuncionarioDocumentoRepository.class);
        when(documentos.findFuncionariosConDocumento(FuncionarioDocumentoTipo.FOTO_PERFIL))
                .thenReturn(new java.util.HashSet<>(Arrays.asList(1L, 2L, 3L)));
        DashboardRrhhService service = new DashboardRrhhService(funcionarios, null, null, null, null, null, null,
                null, null, null, null, ubicaciones, documentos);

        RrhhIncompletosPageDto r = service.getFuncionariosIncompletos(0, 10);

        assertEquals(2, r.getTotal());
        assertEquals("Salario, Ubicación del domicilio", r.getItems().get(0).getFaltantes());
        assertEquals("Ubicación del domicilio", r.getItems().get(1).getFaltantes());
        // 12 de 13
        assertEquals(9, r.getItems().get(1).getScore());
    }
}
