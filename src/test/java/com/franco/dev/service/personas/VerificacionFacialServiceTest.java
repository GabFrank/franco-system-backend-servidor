package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.personas.UsuarioSimilitudResult;
import com.franco.dev.graphql.personas.VerificacionRostroResult;
import com.franco.dev.graphql.personas.input.FrameFacialInput;
import com.franco.dev.repository.personas.UsuarioRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * La verificación del servidor da los mismos números que el desktop. Los valores esperados salen de correr
 * `embedding-galeria.model.ts` (promediarEmbeddingsConScore, extraerVectoresGaleria y sus constantes) y el coseno de
 * `face-recognition.service.ts` sobre estos mismos vectores (28/11).
 */
class VerificacionFacialServiceTest {

    private static final Long YO = 7L;
    private static final double[] MASTER = {0.9, 0.1, 0.3, -0.2, 0.5, 0.05};
    private static final double[] LEFT = {0.8, 0.2, 0.35, -0.1, 0.45, 0.1};
    private static final double[] FRONT = {0.95, 0.05, 0.25, -0.25, 0.55, 0.0};

    private static final double[] SIMILITUDES_DESKTOP =
            {0.99901685586089, 0.997770503177707, 0.9996908237254857, 0.1629888336495376, 0.9996531994763923};
    private static final double[] PROMEDIO_DESKTOP = {0.8132459505105102, 0.12022968942346438, 0.2813580253345688,
            -0.17263750276189754, 0.46118875737821197, 0.05014708413559881};
    private static final double SIMILITUD_FINAL_DESKTOP = 0.9994486116568333;

    private UsuarioEmbeddingCacheService cache;
    private VerificacionFacialService service;

    @BeforeEach
    void setUp() {
        cache = mock(UsuarioEmbeddingCacheService.class);
        service = new VerificacionFacialService(cache);
        when(cache.vectoresDeUsuarioActivo(YO)).thenReturn(Arrays.asList(MASTER, LEFT, FRONT));
        when(cache.findBestMatch(any(), any())).thenReturn(mejor(YO));
    }

    private static UsuarioSimilitudResult mejor(Long id) {
        Usuario u = new Usuario();
        u.setId(id);
        return new UsuarioSimilitudResult(u, 0.99, 0.5, 0.49);
    }

    private static FrameFacialInput frame(double score, double... v) {
        List<Double> e = new ArrayList<>();
        for (double x : v) e.add(x);
        return new FrameFacialInput(e, score);
    }

    /** Los frames del cálculo de referencia: 0-2 la persona, 3 otra persona, 4 la persona con puntaje bajo. */
    private static List<FrameFacialInput> framesDeReferencia() {
        return Arrays.asList(
                frame(0.9, 0.88, 0.12, 0.28, -0.22, 0.52, 0.03),
                frame(0.7, 0.85, 0.18, 0.33, -0.15, 0.47, 0.08),
                frame(0.65, 0.91, 0.09, 0.31, -0.18, 0.5, 0.06),
                frame(0.95, 0.1, 0.9, -0.3, 0.4, 0.05, 0.6),
                frame(0.5, 0.87, 0.11, 0.29, -0.2, 0.51, 0.04));
    }

    @Test
    void lasConstantesSonLasDelDesktop() {
        assertEquals(0.6, VerificacionFacialService.SCORE_MINIMO_FRAME);
        assertEquals(0.70, VerificacionFacialService.UMBRAL_SIMILITUD_FRAME);
        assertEquals(0.75, VerificacionFacialService.UMBRAL_SIMILITUD_FINAL);
        assertEquals(3, VerificacionFacialService.FRAMES_MINIMOS);
        assertEquals(0.45, VerificacionFacialService.SCORE_MINIMO_PROMEDIO);
    }

    @Test
    void cadaFrameDaLaMismaSimilitudQueElDesktop() {
        List<FrameFacialInput> frames = framesDeReferencia();
        for (int i = 0; i < frames.size(); i++) {
            double[] v = frames.get(i).getEmbedding().stream().mapToDouble(Double::doubleValue).toArray();
            assertEquals(SIMILITUDES_DESKTOP[i],
                    VerificacionFacialService.maximaSimilitud(v, Arrays.asList(MASTER, LEFT, FRONT)), 1e-12, "frame " + i);
        }
    }

    @Test
    void elPromedioYLaSimilitudFinalSonLasDelDesktop() {
        double[] promedio = VerificacionFacialService.promediarConScore(framesDeReferencia().subList(0, 3));
        assertArrayEquals(PROMEDIO_DESKTOP, promedio, 1e-12);
        assertEquals(SIMILITUD_FINAL_DESKTOP,
                VerificacionFacialService.maximaSimilitud(promedio, Arrays.asList(MASTER, LEFT, FRONT)), 1e-12);
    }

    @Test
    void apruebaConLosFramesDeLaPersonaYDejaAfueraElDeOtraYElDePuntajeBajo() {
        VerificacionRostroResult r = service.verificar(YO, framesDeReferencia());
        assertTrue(r.getTieneRegistro());
        assertTrue(r.getAprobado());
        assertEquals(3, r.getFramesValidos());
        assertFalse(r.getOtraPersona());
        assertEquals(1.0, r.getSimilitud());
        for (int i = 0; i < PROMEDIO_DESKTOP.length; i++) assertEquals(PROMEDIO_DESKTOP[i], r.getEmbedding().get(i), 1e-12);
        assertEquals((0.9 + 0.7 + 0.65) / 3, r.getScore(), 1e-12);
        assertFalse(r.getSinRespuesta());
        // Una por frame, en el orden recibido: el cliente muestra el % y reinicia con el frame que no alcanza.
        assertEquals(Arrays.asList(1.0, 1.0, 1.0, 0.16, 1.0), r.getSimilitudesFrames());
    }

    @Test
    void sinRespuestaDelUnoANNoAprueba() {
        when(cache.findBestMatch(any(), any())).thenReturn(null);
        VerificacionRostroResult r = service.verificar(YO, framesDeReferencia());
        assertFalse(r.getAprobado());
        assertTrue(r.getSinRespuesta());
        assertFalse(r.getOtraPersona());
    }

    @Test
    void sinTresFramesValidosNoApruebaYDevuelveLaDelMejorFrame() {
        VerificacionRostroResult r = service.verificar(YO, framesDeReferencia().subList(2, 5));
        assertTrue(r.getTieneRegistro());
        assertFalse(r.getAprobado());
        assertEquals(1, r.getFramesValidos());
        assertEquals(1.0, r.getSimilitud());
        assertNull(r.getEmbedding());
        assertEquals(Arrays.asList(1.0, 0.16, 1.0), r.getSimilitudesFrames());
        verify(cache, never()).findBestMatch(any(), any());
    }

    @Test
    void framesDeOtraPersonaNoAprueban() {
        List<FrameFacialInput> otra = Arrays.asList(
                frame(0.9, 0.1, 0.9, -0.3, 0.4, 0.05, 0.6),
                frame(0.9, 0.12, 0.88, -0.28, 0.42, 0.04, 0.61),
                frame(0.9, 0.09, 0.91, -0.31, 0.39, 0.06, 0.58));
        VerificacionRostroResult r = service.verificar(YO, otra);
        assertFalse(r.getAprobado());
        assertEquals(0, r.getFramesValidos());
    }

    @Test
    void siSepareceMasAOtroEnroladoNoAprueba() {
        when(cache.findBestMatch(any(), any())).thenReturn(mejor(99L));
        VerificacionRostroResult r = service.verificar(YO, framesDeReferencia());
        assertFalse(r.getAprobado());
        assertTrue(r.getOtraPersona());
    }

    @Test
    void sinGaleriaONoActivoDiceSinRegistroYNoAprueba() {
        when(cache.vectoresDeUsuarioActivo(8L)).thenReturn(Collections.emptyList());
        VerificacionRostroResult r = service.verificar(8L, framesDeReferencia());
        assertFalse(r.getTieneRegistro());
        assertFalse(r.getAprobado());
    }

    @Test
    void rechazaDatosInvalidos() {
        assertThrows(GraphQLException.class, () -> service.verificar(null, framesDeReferencia()));
        assertThrows(GraphQLException.class, () -> service.verificar(YO, Collections.emptyList()));
        assertThrows(GraphQLException.class, () -> service.verificar(YO,
                Collections.singletonList(frame(0.9, 0.1, Double.NaN))));
        assertThrows(GraphQLException.class, () -> service.verificar(YO,
                Arrays.asList(frame(0.9, 0.1, 0.2), frame(0.9, 0.1, 0.2, 0.3))));
        List<FrameFacialInput> muchos = new ArrayList<>();
        for (int i = 0; i <= VerificacionFacialService.MAX_FRAMES; i++) muchos.add(frame(0.9, 0.1, 0.2));
        assertThrows(GraphQLException.class, () -> service.verificar(YO, muchos));
    }

    @Test
    void tieneRegistroFacialLeeDeLaBase() {
        when(cache.vectoresDesdeBase(YO)).thenReturn(Collections.singletonList(MASTER));
        when(cache.vectoresDesdeBase(8L)).thenReturn(Collections.emptyList());
        assertTrue(service.tieneRegistroFacial(YO));
        assertFalse(service.tieneRegistroFacial(8L));
        verify(cache, never()).vectoresDeUsuarioActivo(anyLong());
    }

    /** El caché: en un miss se lee de la base; inactivo o sin galería → vacío; galería sin master igual cuenta. */
    @Test
    void elCacheLeeDeLaBaseSoloUsuariosActivos() {
        UsuarioRepository repo = mock(UsuarioRepository.class);
        UsuarioEmbeddingCacheService real = new UsuarioEmbeddingCacheService(repo, new EmbeddingGaleriaService());
        when(repo.findById(1L)).thenReturn(Optional.of(usuario(1L, true,
                "{\"master\":[],\"gallery\":[{\"pose\":\"front\",\"embedding\":[0.1,0.2],\"score\":0.9}]}")));
        when(repo.findById(2L)).thenReturn(Optional.of(usuario(2L, false,
                "{\"master\":[0.1,0.2],\"gallery\":[{\"pose\":\"front\",\"embedding\":[0.1,0.2],\"score\":0.9}]}")));
        when(repo.findById(3L)).thenReturn(Optional.of(usuario(3L, true, null)));
        assertEquals(1, real.vectoresDeUsuarioActivo(1L).size());
        assertTrue(real.vectoresDeUsuarioActivo(2L).isEmpty());
        assertTrue(real.vectoresDeUsuarioActivo(3L).isEmpty());
        assertTrue(real.vectoresDesdeBase(99L).isEmpty());
    }

    private static Usuario usuario(Long id, boolean activo, String galeriaJson) {
        Persona p = new Persona();
        p.setEmbedding(galeriaJson);
        Usuario u = new Usuario();
        u.setId(id);
        u.setActivo(activo);
        u.setPersona(p);
        return u;
    }
}
