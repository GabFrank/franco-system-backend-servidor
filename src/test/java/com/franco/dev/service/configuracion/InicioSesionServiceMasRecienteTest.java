package com.franco.dev.service.configuracion;

import com.franco.dev.repository.configuracion.InicioSesionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * La sesion abierta que devuelve {@code usuario.inicioSesion} tiene que ser la
 * mas reciente, no la de id mas alto: cada sucursal numera sus sesiones por
 * separado y una sesion vieja de otra sucursal le ganaba a la de hoy (#749).
 */
class InicioSesionServiceMasRecienteTest {

    private InicioSesionRepository repository;
    private InicioSesionService service;
    private final Pageable pagina = PageRequest.of(0, 10);

    @BeforeEach
    void setUp() {
        repository = mock(InicioSesionRepository.class);
        service = new InicioSesionService(repository, mock(ApplicationEventPublisher.class));
    }

    @Test
    void sinSucursalUsaLaConsultaPorFecha() {
        service.findByUsuarioIdAndHoraFinIsNul(3L, null, pagina);

        verify(repository).findAbiertasMasRecientePrimero(3L, pagina);
        verify(repository, never()).findByUsuarioIdAndHoraFinIsNullOrderByIdDescSucursalIdDesc(anyLong(), any());
    }

    @Test
    void conSucursalUsaLaConsultaPorFecha() {
        service.findByUsuarioIdAndHoraFinIsNul(3L, 1L, pagina);

        verify(repository).findAbiertasMasRecientePrimero(3L, 1L, pagina);
        verify(repository, never())
                .findByUsuarioIdAndSucursalIdAndHoraFinIsNullOrderByIdDescSucursalIdDesc(anyLong(), anyLong(), any());
    }

    @Test
    void lasConsultasOrdenanPorFechaAntesQuePorId() {
        Arrays.stream(InicioSesionRepository.class.getMethods())
                .filter(m -> m.getName().equals("findAbiertasMasRecientePrimero"))
                .map(m -> m.getAnnotation(Query.class).value())
                .forEach(q -> assertTrue(q.contains(
                        "ORDER BY COALESCE(s.horaInicio, s.creadoEn) DESC NULLS LAST, s.id DESC"), q));
    }
}
