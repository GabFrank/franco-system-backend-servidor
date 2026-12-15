package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.ConfiguracionMonedaModulo;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.enums.ModuloMoneda;
import com.franco.dev.repository.financiero.CambioRepository;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Resuelve la moneda de salida que pide un reporte (#745). Vacío = la moneda de la empresa: el
 * reporte de siempre, sin conversión. Lanza con un mensaje claro si la moneda no existe.
 */
@Service
@AllArgsConstructor
public class MonedaDeSalidaService {

    private final MonedaService monedaService;
    private final MonedaModuloLector monedaModuloLector;
    private final CotizacionService cotizacionService;
    private final CambioRepository cambioRepository;

    /** El historial de cotizaciones del comercio de la moneda de salida, para convertir venta por venta. */
    public CotizacionesDeVentas cotizaciones(MonedaDeSalida salida) {
        return new CotizacionesDeVentas(salida, cambioRepository.findHistorialDelComercio(salida.getMonedaId()));
    }

    public Optional<MonedaDeSalida> resolver(Long monedaSalidaId) {
        if (monedaSalidaId == null) return Optional.empty();
        Moneda moneda = monedaService.findById(monedaSalidaId)
                .orElseThrow(() -> new GraphQLException("La moneda de salida del reporte no existe."));
        Moneda empresa = monedaModuloLector.empresa();
        if (MonedaService.misma(moneda, empresa) || MonedaService.esGuarani(moneda)) return Optional.empty();
        // Las cotizaciones (cambio.valor_en_gs, venta.cotizacion) son guaranies por unidad: convertir
        // solo tiene sentido si las columnas de siempre, las de la empresa, estan en guaranies.
        if (empresa != null && !MonedaService.esGuarani(empresa)) {
            throw new GraphQLException("El reporte en otra moneda solo está disponible si la empresa trabaja en guaraníes.");
        }

        // Costeo en esta moneda: la fila de COSTOS que rige hoy. Misma cotizacion de partida que
        // CosteoMoneda: la guardada al configurar y, sin ella, la de compras de vigente_desde.
        Optional<ConfiguracionMonedaModulo> costeo = monedaModuloLector.filaGlobal(ModuloMoneda.COSTOS, null)
                .filter(f -> MonedaService.misma(f.getMoneda(), moneda));
        if (!costeo.isPresent()) return Optional.of(new MonedaDeSalida(moneda, null, null));
        ConfiguracionMonedaModulo fila = costeo.get();
        BigDecimal partida = fila.getCotizacionPartida();
        if (partida == null || partida.signum() <= 0) {
            partida = cotizacionService.paraCompra(moneda, fila.getVigenteDesde()).orElse(null);
        }
        return Optional.of(new MonedaDeSalida(moneda, fila.getVigenteDesde(), partida));
    }
}
