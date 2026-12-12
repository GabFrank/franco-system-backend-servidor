package com.franco.dev.service.operaciones;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.operaciones.NotaRecepcion;
import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.SolicitudPagoNotaRecepcion;
import com.franco.dev.repository.operaciones.NotaRecepcionRepository;
import com.franco.dev.repository.operaciones.SolicitudPagoNotaRecepcionRepository;
import com.franco.dev.repository.operaciones.SolicitudPagoRepository;
import com.franco.dev.service.CrudService;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

@Service
@AllArgsConstructor
public class SolicitudPagoNotaRecepcionService extends CrudService<SolicitudPagoNotaRecepcion, SolicitudPagoNotaRecepcionRepository, Long> {
    
    private final SolicitudPagoNotaRecepcionRepository repository;
    
    @Autowired
    private SolicitudPagoRepository solicitudPagoRepository;
    
    @Autowired
    private NotaRecepcionRepository notaRecepcionRepository;

    @Override
    public SolicitudPagoNotaRecepcionRepository getRepository() {
        return repository;
    }

    @Override
    public SolicitudPagoNotaRecepcion save(SolicitudPagoNotaRecepcion entity) {
        if (entity.getId() == null) {
            entity.setCreadoEn(LocalDateTime.now());
        }
        return super.save(entity);
    }

    /**
     * Redondea un monto a los decimales de la moneda de la solicitud (0 en guaranies). Una deuda con mas
     * decimales que su moneda no se puede saldar: ningun pago valido la iguala y el motor rechaza el exceso.
     * Sin {@code decimales} cargado: 0 para GUARANI y 2 para el resto. Sin moneda, devuelve el monto tal cual.
     */
    public static Double redondearAMoneda(Double valor, Moneda moneda) {
        if (valor == null || moneda == null) return valor;
        return montoEnMoneda(valor, moneda).doubleValue();
    }

    /**
     * Igual que {@link #redondearAMoneda(Double, Moneda)}, pero en BigDecimal con la escala de la moneda
     * (monto_total de la solicitud). BigDecimal.valueOf usa el decimal más corto del double, sin ruido binario.
     */
    public static BigDecimal montoEnMoneda(Double valor, Moneda moneda) {
        if (valor == null) return null;
        if (moneda == null) return BigDecimal.valueOf(valor);
        int decimales = moneda.getDecimales() != null
                ? moneda.getDecimales()
                : ("GUARANI".equalsIgnoreCase(moneda.getDenominacion()) ? 0 : 2);
        return BigDecimal.valueOf(valor).setScale(decimales, RoundingMode.HALF_UP);
    }

    /**
     * Add a nota recepcion to a solicitud pago
     * @param solicitudId The ID of the solicitud pago
     * @param notaId The ID of the nota recepcion
     * @param monto The amount to include
     * @return The created relationship
     */
    @Transactional
    public SolicitudPagoNotaRecepcion agregarNotaASolicitud(Long solicitudId, Long notaId, Double monto) {
        // Validate that the relationship doesn't already exist
        if (repository.existsByNotaRecepcionId(notaId)) {
            throw new IllegalArgumentException("La nota de recepción ya está incluida en otra solicitud de pago");
        }
        
        // Load entities
        SolicitudPago solicitud = solicitudPagoRepository.findById(solicitudId)
            .orElseThrow(() -> new IllegalArgumentException("Solicitud de pago no encontrada: " + solicitudId));
        
        NotaRecepcion nota = notaRecepcionRepository.findById(notaId)
            .orElseThrow(() -> new IllegalArgumentException("Nota de recepción no encontrada: " + notaId));
        
        // Validate that the nota belongs to the same proveedor.
        // Solicitudes de GASTO/RRHH no tienen proveedor: solo validar cuando ambos lados lo tienen
        // (proveedor es nullable desde V195.5, evitar NPE).
        if (solicitud.getProveedor() != null && nota.getPedido() != null
                && nota.getPedido().getProveedor() != null
                && !nota.getPedido().getProveedor().getId().equals(solicitud.getProveedor().getId())) {
            throw new IllegalArgumentException("La nota de recepción debe pertenecer al mismo proveedor");
        }
        
        // Create relationship
        SolicitudPagoNotaRecepcion relacion = new SolicitudPagoNotaRecepcion();
        relacion.setSolicitudPago(solicitud);
        relacion.setNotaRecepcion(nota);
        relacion.setMontoIncluido(redondearAMoneda(monto, solicitud.getMoneda()));
        relacion.setCreadoEn(LocalDateTime.now());
        
        return save(relacion);
    }
    
    /**
     * Remove a nota recepcion from a solicitud pago
     * @param solicitudId The ID of the solicitud pago
     * @param notaId The ID of the nota recepcion
     * @return true if removed successfully
     */
    @Transactional
    public Boolean removerNotaDeSolicitud(Long solicitudId, Long notaId) {
        repository.deleteBySolicitudPagoIdAndNotaRecepcionId(solicitudId, notaId);
        
        // Recalculate total amount for the solicitud
        recalcularMontoTotalSolicitud(solicitudId);
        
        return true;
    }
    
    /**
     * Get all nota recepcion relationships for a solicitud pago
     * @param solicitudId The ID of the solicitud pago
     * @return List of relationships
     */
    public List<SolicitudPagoNotaRecepcion> getNotasDeSolicitud(Long solicitudId) {
        return repository.findBySolicitudPagoId(solicitudId);
    }

    /**
     * Obtiene las notas de una solicitud con NotaRecepcion cargada (para evitar LazyInitializationException).
     * Usado en impresión de ticket donde se accede a numero y fecha de cada nota.
     */
    public List<SolicitudPagoNotaRecepcion> getNotasDeSolicitudWithNotaRecepcion(Long solicitudId) {
        return repository.findBySolicitudPagoIdWithNotaRecepcion(solicitudId);
    }
    
    /**
     * Get all solicitud pago relationships for a nota recepcion
     * @param notaId The ID of the nota recepcion
     * @return List of relationships
     */
    public List<SolicitudPagoNotaRecepcion> getSolicitudesDeNota(Long notaId) {
        return repository.findByNotaRecepcionId(notaId);
    }
    
    /**
     * Check if a nota recepcion is already included in any solicitud pago
     * @param notaId The ID of the nota recepcion
     * @return true if already included
     */
    public Boolean isNotaIncludedInSolicitud(Long notaId) {
        return repository.existsByNotaRecepcionId(notaId);
    }
    
    /**
     * Get total amount for a solicitud pago
     * @param solicitudId The ID of the solicitud pago
     * @return The total amount
     */
    public Double getTotalMontoForSolicitud(Long solicitudId) {
        return repository.getTotalMontoForSolicitudPago(solicitudId);
    }
    
    /**
     * Delete all relationships for a solicitud pago
     * @param solicitudId The ID of the solicitud pago
     */
    @Transactional
    public void eliminarTodasRelaciones(Long solicitudId) {
        repository.deleteBySolicitudPagoId(solicitudId);
    }
    
    /**
     * Recalculate total amount for a solicitud pago
     * @param solicitudId The ID of the solicitud pago
     */
    @Transactional
    public void recalcularMontoTotalSolicitud(Long solicitudId) {
        Double nuevoTotal = getTotalMontoForSolicitud(solicitudId);
        
        SolicitudPago solicitud = solicitudPagoRepository.findById(solicitudId)
            .orElseThrow(() -> new IllegalArgumentException("Solicitud de pago no encontrada: " + solicitudId));
        
        // La suma en double de montos con centavos deja ruido (300.29999999999995).
        solicitud.setMontoTotal(montoEnMoneda(nuevoTotal, solicitud.getMoneda()));
        solicitudPagoRepository.save(solicitud);
    }
}