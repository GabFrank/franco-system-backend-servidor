package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.MotivoVale;
import com.franco.dev.domain.rrhh.Vale;
import com.franco.dev.fmc.service.PushNotificationService;
import com.franco.dev.service.administrativo.JornadaService;
import com.franco.dev.service.configuracion.NotificacionPreferenciaService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.builder.DatosFuncionario.Dato;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** #794: el vale que pide el funcionario desde la app. */
class SolicitarValeMobileTest {

    private static final BigDecimal MONTO = BigDecimal.valueOf(200_000);

    private final FuncionarioService funcionarios = mock(FuncionarioService.class);
    private final UsuarioService usuarios = mock(UsuarioService.class);
    private final ValeService vales = mock(ValeService.class);
    private final MotivoValeService motivos = mock(MotivoValeService.class);
    private final MisDatosService misDatos = mock(MisDatosService.class);
    private final ConfiguracionRrhhService config = mock(ConfiguracionRrhhService.class);
    private final MonedaService monedas = mock(MonedaService.class);
    private final Usuario usuario = new Usuario();
    private final Funcionario funcionario = new Funcionario();
    private final Moneda guarani = new Moneda();
    private RrhhMobileService service;

    @BeforeEach
    void setUp() {
        Persona p = new Persona();
        p.setId(3L);
        p.setNombre("ANA");
        usuario.setId(1L);
        usuario.setPersona(p);
        funcionario.setId(7L);
        funcionario.setPersona(p);
        when(usuarios.findById(1L)).thenReturn(Optional.of(usuario));
        when(funcionarios.findByPersonaId(3L)).thenReturn(funcionario);
        when(monedas.guarani()).thenReturn(guarani);
        when(vales.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new RrhhMobileService(funcionarios, usuarios, mock(LiquidacionSueldoService.class), vales,
                mock(VacacionService.class), motivos, mock(JornadaService.class), mock(PushNotificationService.class),
                mock(NotificacionPreferenciaService.class), misDatos, config, monedas);
    }

    private void exigir(Dato... faltan) {
        when(config.getBoolean(eq("VALE_EXIGIR_DATOS"), eq(false))).thenReturn(true);
        when(misDatos.faltantes(funcionario)).thenReturn(Arrays.asList(faltan));
    }

    @Test
    void conDatosFaltantesRechazaYDiceCuales() {
        exigir(Dato.TELEFONO, Dato.UBICACION);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.solicitarVale(1L, null, MONTO, false));
        assertEquals("Para pedir un vale completá: Teléfono, Ubicación del domicilio", e.getMessage());
        verify(vales, never()).save(any());
    }

    @Test
    void conDatosCompletosPasa() {
        exigir();
        assertNotNull(service.solicitarVale(1L, null, MONTO, false));
    }

    @Test
    void conElParametroApagadoNoExigeNada() {
        when(misDatos.faltantes(funcionario)).thenReturn(Collections.singletonList(Dato.UBICACION));
        assertNotNull(service.solicitarVale(1L, null, MONTO, false));
    }

    @Test
    void rechazaDecimalesEnGuaranies() {
        guarani.setDecimales(0);
        assertThrows(GraphQLException.class, () -> service.solicitarVale(1L, null, new BigDecimal("1000.5"), false));
        assertNotNull(service.solicitarVale(1L, null, new BigDecimal("1000.0"), false));
    }

    @Test
    void naceEnGuaraniesConUsuarioYMontoPedido() {
        Vale v = service.solicitarVale(1L, null, MONTO, true);
        assertSame(guarani, v.getMoneda());
        assertSame(usuario, v.getUsuario());
        assertEquals(MONTO, v.getMontoSolicitado());
    }

    @Test
    void rechazaUnMotivoInactivoOInexistente() {
        MotivoVale m = new MotivoVale();
        m.setActivo(false);
        when(motivos.findById(4L)).thenReturn(Optional.of(m));
        when(motivos.findById(5L)).thenReturn(Optional.empty());
        assertThrows(GraphQLException.class, () -> service.solicitarVale(1L, 4L, MONTO, false));
        assertThrows(GraphQLException.class, () -> service.solicitarVale(1L, 5L, MONTO, false));
        verify(vales, never()).save(any());
    }
}
