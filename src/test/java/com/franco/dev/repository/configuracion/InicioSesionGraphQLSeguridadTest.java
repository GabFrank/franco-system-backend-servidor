package com.franco.dev.repository.configuracion;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.configuracion.InicioSesion;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.fmc.service.PushNotificationService;
import com.franco.dev.graphql.configuracion.input.InicioSesionInput;
import com.franco.dev.service.configuracion.InicioSesionService;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.TesoreriaSecurityFalso;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Inicio de sesion (issue #177). Desktop, PWA y frc-mobile solo abren y cierran la sesion del usuario logueado;
 * antes cualquiera podia abrir, cerrar o reescribir (token de push incluido) la sesion de otro, y mandarle el
 * aviso «se inicio sesion en su cuenta». ADMIN puede todo.
 */
class InicioSesionGraphQLSeguridadTest {

    private static final long YO = 10L, OTRO = 20L;

    private final InicioSesionService service = mock(InicioSesionService.class);
    private final UsuarioService usuarioService = mock(UsuarioService.class);
    private final SucursalService sucursalService = mock(SucursalService.class);
    private final PushNotificationService push = mock(PushNotificationService.class);
    private final InicioSesionGraphQL resolver = new InicioSesionGraphQL();

    @BeforeEach
    void armar() {
        ReflectionTestUtils.setField(resolver, "service", service);
        ReflectionTestUtils.setField(resolver, "usuarioService", usuarioService);
        ReflectionTestUtils.setField(resolver, "sucursalService", sucursalService);
        ReflectionTestUtils.setField(resolver, "pushNotificationService", push);
        sesion(YO);
        when(usuarioService.findById(anyLong())).thenAnswer(i -> Optional.of(usuario(i.getArgument(0))));
        Sucursal s = new Sucursal();
        s.setId(3L);
        when(sucursalService.findById(3L)).thenReturn(Optional.of(s));
        when(service.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private void sesion(long usuarioId, String... roles) {
        ReflectionTestUtils.setField(resolver, "seg", new TesoreriaSecurityFalso(usuarioId, roles));
    }

    private static InicioSesionInput input(Long id, Long usuarioId) {
        InicioSesionInput in = new InicioSesionInput();
        in.setId(id);
        in.setUsuarioId(usuarioId);
        in.setSucursalId(3L);
        in.setIdDispositivo("PC-1");
        return in;
    }

    private void filaExistente(long id, long duenio) {
        InicioSesion fila = new InicioSesion();
        fila.setId(id);
        fila.setUsuario(usuario(duenio));
        when(service.findById(new EmbebedPrimaryKey(id, 3L))).thenReturn(Optional.of(fila));
    }

    @Test
    void abrirLaPropia_pasa() {
        InicioSesion s = resolver.saveInicioSesion(input(null, YO));
        assertEquals(YO, s.getUsuario().getId());
    }

    @Test
    void cerrarLaPropia_pasa() {
        filaExistente(5L, YO);
        InicioSesionInput in = input(5L, YO);
        in.setHoraFin("2026-12-03T10:00:00");
        assertDoesNotThrow(() -> resolver.saveInicioSesion(in));
        verify(service).save(any());
    }

    @Test
    void aNombreDeOtro_seRechaza() {
        assertThrows(GraphQLException.class, () -> resolver.saveInicioSesion(input(null, OTRO)));
        verify(service, never()).save(any());
    }

    @Test
    void reescribirLaFilaDeOtro_seRechaza_aunqueDigaQueEsMia() {
        filaExistente(6L, OTRO);
        assertThrows(GraphQLException.class, () -> resolver.saveInicioSesion(input(6L, YO)));
        verify(service, never()).save(any());
    }

    @Test
    void admin_puedeLaDeOtro() {
        sesion(1L, "ADMIN");
        filaExistente(6L, OTRO);
        assertDoesNotThrow(() -> resolver.saveInicioSesion(input(6L, OTRO)));
        assertDoesNotThrow(() -> resolver.saveInicioSesion(input(null, OTRO)));
    }

    @Test
    void notificar_soloAlPropio() {
        assertThrows(GraphQLException.class, () -> resolver.notificarInicioSesion(OTRO));
        verify(push, never()).sendPushNotificationToToken(any());
        assertEquals(true, resolver.notificarInicioSesion(YO));
        sesion(1L, "ADMIN");
        assertEquals(true, resolver.notificarInicioSesion(OTRO));
    }

    private static Usuario usuario(long id) {
        Usuario u = new Usuario();
        u.setId(id);
        return u;
    }
}
