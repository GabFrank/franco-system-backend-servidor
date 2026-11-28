package com.franco.dev.service.personas;

import com.franco.dev.graphql.personas.UsuarioSimilitudResult;
import com.franco.dev.graphql.personas.VerificacionRostroResult;
import com.franco.dev.graphql.personas.input.FrameFacialInput;
import graphql.GraphQLException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Verificación 1:1 de un rostro contra la galería de un usuario, en el servidor.
 *
 * <p>Es la regla que el desktop aplicaba al marcar horario (`confirmarVerificacionFinal`), con sus mismos valores
 * (`embedding-galeria.model.ts`, calibrados el 2026-11-12): cada frame tiene que pasar calidad y parecido por su
 * cuenta, se promedian los que pasan ponderando por puntaje, y el promedio tiene que llegar al umbral final. Además
 * el rostro no tiene que parecerse más a otro enrolado (1:N). Así el cliente no necesita la galería.</p>
 */
@Service
public class VerificacionFacialService {

    /** `SCORE_MINIMO_FRAME_VERIFICACION` del desktop. */
    static final double SCORE_MINIMO_FRAME = 0.6;
    /** `UMBRAL_SIMILITUD_FRAME_VERIFICACION`: un frame suelto es más ruidoso que el promedio. */
    static final double UMBRAL_SIMILITUD_FRAME = 0.70;
    /** `FRAMES_MINIMOS_VERIFICACION`. */
    static final int FRAMES_MINIMOS = 3;
    /** `SCORE_MINIMO_DETECCION`: el piso que usa `promediarEmbeddingsConScore`. */
    static final double SCORE_MINIMO_PROMEDIO = 0.45;
    /** Umbral final sobre el promedio (`UMBRAL_SIMILITUD_VERIFICACION` del desktop). */
    static final double UMBRAL_SIMILITUD_FINAL = EmbeddingGaleriaService.MIN_SIMILITUD_PROPIA;
    static final int MAX_FRAMES = 30;
    static final int MAX_DIMENSION = 4096;

    private final UsuarioEmbeddingCacheService cache;

    public VerificacionFacialService(UsuarioEmbeddingCacheService cache) {
        this.cache = cache;
    }

    public boolean tieneRegistroFacial(Long usuarioId) {
        return !cache.vectoresDesdeBase(usuarioId).isEmpty();
    }

    public VerificacionRostroResult verificar(Long usuarioId, List<FrameFacialInput> frames) {
        validar(usuarioId, frames);
        List<double[]> galeria = cache.vectoresDeUsuarioActivo(usuarioId);
        if (galeria.isEmpty()) {
            return new VerificacionRostroResult(false, false, null, 0, false, false, null, null, null);
        }

        List<FrameFacialInput> validos = new ArrayList<>();
        List<Double> similitudesFrames = new ArrayList<>(frames.size());
        double mejorFrame = 0.0;
        for (FrameFacialInput frame : frames) {
            double similitud = maximaSimilitud(toArray(frame.getEmbedding()), galeria);
            similitudesFrames.add(redondear(similitud));
            mejorFrame = Math.max(mejorFrame, similitud);
            if (frame.getScore() >= SCORE_MINIMO_FRAME && similitud >= UMBRAL_SIMILITUD_FRAME) {
                validos.add(frame);
            }
        }
        if (validos.size() < FRAMES_MINIMOS) {
            return new VerificacionRostroResult(true, false, redondear(mejorFrame), validos.size(), false, false,
                    similitudesFrames, null, null);
        }

        double[] promedio = promediarConScore(validos);
        double similitud = maximaSimilitud(promedio, galeria);
        List<Double> promedioLista = toList(promedio);
        UsuarioSimilitudResult mejor = cache.findBestMatch(promedioLista, null);
        // Sin respuesta del 1:N (p. ej. el caché recargándose) no se aprueba: el cliente reintenta, como antes.
        boolean sinRespuesta = mejor == null || mejor.getUsuario() == null;
        boolean otraPersona = !sinRespuesta && !usuarioId.equals(mejor.getUsuario().getId());
        boolean aprobado = similitud >= UMBRAL_SIMILITUD_FINAL && !sinRespuesta && !otraPersona;
        double score = validos.stream().mapToDouble(FrameFacialInput::getScore).average().orElse(0.0);
        return new VerificacionRostroResult(true, aprobado, redondear(similitud), validos.size(), otraPersona,
                sinRespuesta, similitudesFrames, promedioLista, score);
    }

    private static void validar(Long usuarioId, List<FrameFacialInput> frames) {
        if (usuarioId == null || frames == null || frames.isEmpty() || frames.size() > MAX_FRAMES) {
            throw new GraphQLException("Datos de captura facial inválidos.");
        }
        Integer dimension = null;
        for (FrameFacialInput frame : frames) {
            List<Double> e = frame == null ? null : frame.getEmbedding();
            if (e == null || e.isEmpty() || e.size() > MAX_DIMENSION || frame.getScore() == null
                    || !Double.isFinite(frame.getScore())
                    || (dimension != null && dimension != e.size())
                    || e.stream().anyMatch(v -> v == null || !Double.isFinite(v))) {
                throw new GraphQLException("Datos de captura facial inválidos.");
            }
            dimension = e.size();
        }
    }

    /** Coseno máximo contra master + galería, con piso en 0 (como el desktop y `calcularMaximaSimilitud`). */
    static double maximaSimilitud(double[] consulta, List<double[]> galeria) {
        double maxima = 0.0;
        for (double[] referencia : galeria) {
            maxima = Math.max(maxima, EmbeddingGaleriaService.cosineSimilarity(consulta, referencia));
        }
        return maxima;
    }

    /** `promediarEmbeddingsConScore` del desktop: promedio ponderado por puntaje y normalizado. */
    static double[] promediarConScore(List<FrameFacialInput> frames) {
        int dim = frames.get(0).getEmbedding().size();
        double[] promedio = new double[dim];
        double pesoTotal = 0.0;
        for (FrameFacialInput frame : frames) {
            if (frame.getScore() < SCORE_MINIMO_PROMEDIO) continue;
            double peso = frame.getScore();
            pesoTotal += peso;
            for (int i = 0; i < dim; i++) promedio[i] += frame.getEmbedding().get(i) * peso;
        }
        if (pesoTotal == 0.0) return promedio;
        double magnitud = 0.0;
        for (int i = 0; i < dim; i++) {
            promedio[i] /= pesoTotal;
            magnitud += promedio[i] * promedio[i];
        }
        magnitud = Math.sqrt(magnitud);
        if (magnitud > 0) for (int i = 0; i < dim; i++) promedio[i] /= magnitud;
        return promedio;
    }

    private static double[] toArray(List<Double> valores) {
        double[] v = new double[valores.size()];
        for (int i = 0; i < v.length; i++) v[i] = valores.get(i);
        return v;
    }

    private static List<Double> toList(double[] valores) {
        List<Double> l = new ArrayList<>(valores.length);
        for (double v : valores) l.add(v);
        return l;
    }

    private static double redondear(double valor) {
        return Math.round(valor * 100.0) / 100.0;
    }
}
