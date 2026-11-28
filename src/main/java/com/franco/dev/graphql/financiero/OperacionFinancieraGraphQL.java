package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.*;
import com.franco.dev.domain.financiero.enums.TipoOperacionFinanciera;
import com.franco.dev.repository.financiero.CuentaBancariaRepository;
import com.franco.dev.repository.financiero.MovimientoBancarioRepository;
import com.franco.dev.service.financiero.CajaVirtualService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.financiero.MovimientoBancarioService;
import com.franco.dev.service.financiero.OperacionFinancieraService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.Data;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
public class OperacionFinancieraGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final OperacionFinancieraService service;
    private final MovimientoBancarioRepository movimientoBancarioRepository;
    private final CajaVirtualService cajaVirtualService;
    private final CuentaBancariaRepository cuentaBancariaRepository;
    private final MonedaService monedaService;
    private final com.franco.dev.repository.financiero.OperacionFinancieraCategoriaRepository categoriaRepository;
    private final TesoreriaSecurityService seg;
    private final MovimientoBancarioService movimientoBancarioService;
    private final com.franco.dev.service.financiero.AltaIdempotenteService altaIdempotente;

    public OperacionFinancieraGraphQL(OperacionFinancieraService service,
                                      MovimientoBancarioRepository movimientoBancarioRepository,
                                      CajaVirtualService cajaVirtualService,
                                      CuentaBancariaRepository cuentaBancariaRepository,
                                      MonedaService monedaService,
                                      com.franco.dev.repository.financiero.OperacionFinancieraCategoriaRepository categoriaRepository,
                                      TesoreriaSecurityService seg,
                                      MovimientoBancarioService movimientoBancarioService,
                                      com.franco.dev.service.financiero.AltaIdempotenteService altaIdempotente) {
        this.service = service;
        this.movimientoBancarioRepository = movimientoBancarioRepository;
        this.cajaVirtualService = cajaVirtualService;
        this.cuentaBancariaRepository = cuentaBancariaRepository;
        this.monedaService = monedaService;
        this.categoriaRepository = categoriaRepository;
        this.seg = seg;
        this.movimientoBancarioService = movimientoBancarioService;
        this.altaIdempotente = altaIdempotente;
    }

    public java.util.List<com.franco.dev.domain.financiero.OperacionFinancieraCategoria> operacionFinancieraCategorias() {
        seg.requireVerCaja();
        return categoriaRepository.findByActivoTrue();
    }

    public Page<OperacionFinanciera> operacionesFinancieras(int page, int size) {
        seg.requireVer();
        return service.findAll(seg.cajasVisiblesIds(), PageRequest.of(page, size));
    }

    public OperacionFinanciera operacionFinanciera(Long id) {
        seg.requireVer();
        OperacionFinanciera op = service.porId(id);
        if (op != null) exigirLecturaDeAlgunaCaja(op);
        return op;
    }

    /**
     * Como el resto de la caja mayor: el rol habilita, el acceso a la caja delimita. Alcanza con leer una de sus
     * cajas (una transferencia la ve quien lee la que envía o la que recibe). Una operación solo bancaria sigue
     * con el rol, como los movimientos de banco: las cuentas no tienen acceso por usuario.
     */
    private void exigirLecturaDeAlgunaCaja(OperacionFinanciera op) {
        java.util.List<Long> cajas = new java.util.ArrayList<>();
        // Solo el id: no inicializa el proxy LAZY.
        if (op.getCajaMayorOrigen() != null) cajas.add(op.getCajaMayorOrigen().getId());
        if (op.getCajaMayorDestino() != null) cajas.add(op.getCajaMayorDestino().getId());
        if (cajas.isEmpty() || seg.esProcesoDeSistema()) return;
        if (cajas.stream().noneMatch(seg::puedeLeerCaja)) {
            throw new graphql.GraphQLException("No tenes acceso a esta caja. Pediselo a su responsable.");
        }
    }

    /** Movimientos de una cuenta, con los mismos filtros opcionales que la caja mayor (sin moneda: la cuenta tiene una). */
    public Page<MovimientoBancario> movimientosBancarios(Long cuentaBancariaId, String desde, String fin, String tipo,
                                                         Boolean soloActivos, int page, int size) {
        seg.requireVer();
        return movimientoBancarioService.filter(cuentaBancariaId, desde, fin, tipo,
                soloActivos != null && soloActivos, PageRequest.of(page, size));
    }

    /** Con {@code claveIdempotencia}, el mismo pedido repetido devuelve la operación ya registrada (issue #376). */
    public OperacionFinanciera registrarOperacionFinanciera(OperacionFinancieraInputWrapper in, String claveIdempotencia) {
        seg.requireOperarCaja();
        String huella = huellaDe(in);
        OperacionFinanciera op = new OperacionFinanciera();
        op.setTipoOperacion(in.getTipoOperacion());
        op.setDescripcion(in.getDescripcion());
        op.setCotizacion(in.getCotizacion() != null ? BigDecimal.valueOf(in.getCotizacion()) : null);
        op.setNumeroComprobante(in.getNumeroComprobante());
        op.setMontoOrigen(in.getMontoOrigen() != null ? BigDecimal.valueOf(in.getMontoOrigen()) : null);
        op.setMontoDestino(in.getMontoDestino() != null ? BigDecimal.valueOf(in.getMontoDestino()) : null);
        op.setDiferencia(in.getDiferencia() != null ? BigDecimal.valueOf(in.getDiferencia()) : null);
        op.setDiferenciaDestinoTipo(in.getDiferenciaDestinoTipo());
        op.setDiferenciaObservacion(in.getDiferenciaObservacion());
        if (in.getCajaMayorOrigenId() != null) op.setCajaMayorOrigen(cajaVirtualService.findById(in.getCajaMayorOrigenId()).orElse(null));
        if (in.getCajaMayorDestinoId() != null) op.setCajaMayorDestino(cajaVirtualService.findById(in.getCajaMayorDestinoId()).orElse(null));
        if (in.getCuentaBancariaOrigenId() != null) op.setCuentaBancariaOrigen(cuentaBancariaRepository.findById(in.getCuentaBancariaOrigenId()).orElse(null));
        if (in.getCuentaBancariaDestinoId() != null) op.setCuentaBancariaDestino(cuentaBancariaRepository.findById(in.getCuentaBancariaDestinoId()).orElse(null));
        if (in.getMonedaOrigenId() != null) op.setMonedaOrigen(monedaService.findById(in.getMonedaOrigenId()).orElse(null));
        if (in.getMonedaDestinoId() != null) op.setMonedaDestino(monedaService.findById(in.getMonedaDestinoId()).orElse(null));
        if (in.getCotizacionMonedaId() != null) {
            op.setCotizacionMoneda(monedaService.findById(in.getCotizacionMonedaId())
                    .orElseThrow(() -> new graphql.GraphQLException("La moneda de la cotización no existe.")));
        }
        if (in.getCategoriaId() != null) op.setCategoria(categoriaRepository.findById(in.getCategoriaId()).orElse(null));
        com.franco.dev.domain.personas.Usuario usuario = seg.currentUsuario();
        return altaIdempotente.operacionFinanciera(claveIdempotencia, huella, usuario, () -> service.registrar(op, usuario));
    }

    /** Los 16 campos del input, tal como llegaron: las monedas que el servicio deriva de las cuentas no entran. */
    static String huellaDe(OperacionFinancieraInputWrapper in) {
        com.franco.dev.service.financiero.HuellaPedido h = new com.franco.dev.service.financiero.HuellaPedido()
                .texto(in.getTipoOperacion() != null ? in.getTipoOperacion().name() : null)
                .texto(in.getDescripcion()).id(in.getCategoriaId())
                .id(in.getCajaMayorOrigenId()).id(in.getCuentaBancariaOrigenId()).id(in.getMonedaOrigenId())
                .numero(com.franco.dev.service.financiero.AltaIdempotenteService.monto(in.getMontoOrigen()))
                .id(in.getCajaMayorDestinoId()).id(in.getCuentaBancariaDestinoId()).id(in.getMonedaDestinoId())
                .numero(com.franco.dev.service.financiero.AltaIdempotenteService.monto(in.getMontoDestino()))
                .numero(com.franco.dev.service.financiero.AltaIdempotenteService.monto(in.getCotizacion()))
                .texto(in.getNumeroComprobante())
                .numero(com.franco.dev.service.financiero.AltaIdempotenteService.monto(in.getDiferencia()))
                .texto(in.getDiferenciaDestinoTipo() != null ? in.getDiferenciaDestinoTipo().name() : null)
                .texto(in.getDiferenciaObservacion());
        // Solo si vino: así la huella de un pedido de un desktop anterior queda igual que antes.
        if (in.getCotizacionMonedaId() != null) h.id(in.getCotizacionMonedaId());
        return h.calcular();
    }

    public OperacionFinanciera anularOperacionFinanciera(Long id, String motivo) {
        seg.requireOperarCaja();
        return service.anular(id, motivo, seg.currentUsuario());
    }

    @Data
    public static class OperacionFinancieraInputWrapper {
        private TipoOperacionFinanciera tipoOperacion;
        private String descripcion;
        private Long categoriaId;
        private Long cajaMayorOrigenId;
        private Long cuentaBancariaOrigenId;
        private Long monedaOrigenId;
        private Double montoOrigen;
        private Long cajaMayorDestinoId;
        private Long cuentaBancariaDestinoId;
        private Long monedaDestinoId;
        private Double montoDestino;
        private Double cotizacion;
        private Long cotizacionMonedaId;
        private String numeroComprobante;
        private Double diferencia;
        private com.franco.dev.domain.financiero.enums.DiferenciaDestinoTipo diferenciaDestinoTipo;
        private String diferenciaObservacion;
    }
}
