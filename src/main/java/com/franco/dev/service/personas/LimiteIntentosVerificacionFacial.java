package com.franco.dev.service.personas;

import com.franco.dev.graphql.personas.VerificacionRostroResult;
import graphql.GraphQLException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tope de verificaciones por sesión y persona en una ventana de tiempo. Cada intento se cuenta al empezar (así una
 * ráfaga en paralelo no pasa entera); una aprobación reinicia la cuenta y uno sin registro facial devuelve su lugar.
 * En memoria: un proceso por instancia del central.
 */
@Component
public class LimiteIntentosVerificacionFacial {

    static final int MAX_RECHAZOS = 60;
    /** La búsqueda 1:N cuenta todas las consultas (la cámara consulta seguido mientras hay una cara). */
    static final int MAX_BUSQUEDAS = 300;
    static final long VENTANA_MS = 10 * 60 * 1000L;
    /** Por encima de esta cantidad de claves se purgan las vencidas. */
    static final int MAX_CLAVES = 5000;
    static final String MENSAJE = "Demasiados intentos de verificación para esta persona. Espere unos minutos e intente de nuevo.";
    static final String MENSAJE_GENERAL = "Demasiados intentos de verificación facial. Espere unos minutos e intente de nuevo.";
    /** Cada consulta lleva su propia cuenta. */
    public static final String VERIFICAR = "verificar";
    public static final String BUSCAR = "buscar";
    public static final String INCORPORAR = "incorporar";

    private final Map<String, Deque<Long>> rechazos = new ConcurrentHashMap<>();
    private Clock clock = Clock.systemUTC();

    /** Cuenta el intento, o lanza si la sesión agotó los de esa persona. */
    public void exigirDisponible(Long usuarioId) {
        exigirDisponible(VERIFICAR, usuarioId);
    }

    /** Como {@link #exigirDisponible(Long)} para otra consulta; {@code usuarioId} null = sin persona elegida. */
    public void exigirDisponible(String ambito, Long usuarioId) {
        long ahora = clock.millis();
        if (rechazos.size() > MAX_CLAVES) purgar(ahora);
        String clave = clave(ambito, usuarioId);
        while (true) {
            Deque<Long> d = rechazos.computeIfAbsent(clave, k -> new ArrayDeque<>());
            synchronized (d) {
                // La purga pudo sacarla del mapa entre el computeIfAbsent y el lock: se vuelve a tomar.
                if (rechazos.get(clave) != d) continue;
                vencer(d, ahora);
                if (d.size() >= (BUSCAR.equals(ambito) ? MAX_BUSQUEDAS : MAX_RECHAZOS)) throw new GraphQLException(VERIFICAR.equals(ambito) ? MENSAJE : MENSAJE_GENERAL);
                d.addLast(ahora);
                return;
            }
        }
    }

    /** Aprobado: borra la cuenta. Sin registro facial: devuelve el lugar del intento. */
    public void registrar(Long usuarioId, VerificacionRostroResult r) {
        if (Boolean.TRUE.equals(r.getAprobado())) {
            rechazos.remove(clave(VERIFICAR, usuarioId));
            return;
        }
        if (!Boolean.TRUE.equals(r.getTieneRegistro())) devolver(VERIFICAR, usuarioId);
    }

    /** El intento no cuenta: devuelve su lugar. */
    public void devolver(String ambito, Long usuarioId) {
        Deque<Long> d = rechazos.get(clave(ambito, usuarioId));
        if (d == null) return;
        synchronized (d) {
            d.pollLast();
        }
    }

    private void purgar(long ahora) {
        rechazos.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                vencer(e.getValue(), ahora);
                return e.getValue().isEmpty();
            }
        });
    }

    private static void vencer(Deque<Long> d, long ahora) {
        while (!d.isEmpty() && ahora - d.peekFirst() >= VENTANA_MS) d.pollFirst();
    }

    private static String clave(String ambito, Long usuarioId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String sesion = auth != null && auth.getName() != null ? auth.getName().trim().toUpperCase() : "";
        return ambito + "|" + sesion + "|" + usuarioId;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }
}
