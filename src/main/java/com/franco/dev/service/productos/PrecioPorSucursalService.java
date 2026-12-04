package com.franco.dev.service.productos;

import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.repository.productos.PrecioPorSucursalRepository;
import com.franco.dev.service.CrudService;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
@AllArgsConstructor
public class PrecioPorSucursalService extends CrudService<PrecioPorSucursal, PrecioPorSucursalRepository, Long> {

    @Autowired
    private final PrecioPorSucursalRepository repository;
    @Autowired
    private final com.franco.dev.service.configuraciones.ModificacionService modificacionService;
    /** Reservas para clientes: un precio reservado no puede ser el principal (SPEC-PRECIO-RESERVADO-CLIENTE). */
    @Autowired
    private final com.franco.dev.repository.productos.PrecioClienteRepository precioClienteRepository;

    @Override
    public PrecioPorSucursalRepository getRepository() {
        return repository;
    }

    public List<PrecioPorSucursal> findByPresentacionId(Long id) {
        return repository.findByPresentacionId(id);
    }

    public List<PrecioPorSucursal> findBySucursalId(Long id) {
        return repository.findBySucursalId(id);
    }

    /**
     * Un solo principal por presentacion (#719): guardar uno con principal=true baja a los otros
     * principales de su presentacion en la misma transaccion. Antes lo hacian los clientes con una
     * cadena de mutaciones y una falla a mitad dejaba la presentacion sin principal (o con dos).
     * Un cliente viejo que todavia los baja antes no molesta: cuando llega el guardado ya no queda ninguno.
     * Los duplicados que ya existen en la base no se tocan solos: se corrigen a mano, desmarcando el
     * que sobra (decision del 2026-12-04, para no cambiar el precio que cobra el POS sin que nadie lo
     * revise).
     */
    @Override
    @javax.transaction.Transactional
    public PrecioPorSucursal save(PrecioPorSucursal entity) {
        // El POS toma el principal solo: si fuera reservado se le cobraria a todos y trabaria cada cobro.
        // Se valida antes de bajar a nadie: un rechazo no toca los otros precios.
        if (Boolean.TRUE.equals(entity.getPrincipal()) && entity.getId() != null
                && precioClienteRepository.existsByPrecioPorSucursalIdAndActivoTrue(entity.getId())) {
            throw new graphql.GraphQLException("Este precio está reservado para clientes: no puede ser el principal.");
        }
        if (entity.getId() == null)
            entity.setCreadoEn(LocalDateTime.now());

        PrecioPorSucursal entidadAnterior = null;
        boolean esNuevo = (entity.getId() == null);
        if (!esNuevo) {
            java.util.Optional<PrecioPorSucursal> precioOpt = repository.findById(entity.getId());
            if (precioOpt != null && precioOpt.isPresent()) {
                PrecioPorSucursal original = precioOpt.get();
                entidadAnterior = new PrecioPorSucursal();
                entidadAnterior.setId(original.getId());
                entidadAnterior.setPrecio(original.getPrecio());
                entidadAnterior.setPrincipal(original.getPrincipal());
                entidadAnterior.setActivo(original.getActivo());
                entidadAnterior.setCreadoEn(original.getCreadoEn());
                entidadAnterior.setPresentacion(original.getPresentacion());
                entidadAnterior.setTipoPrecio(original.getTipoPrecio());
                entidadAnterior.setSucursal(original.getSucursal());
                entidadAnterior.setUsuario(original.getUsuario());
            }
        }

        // Solo cuando PASA a ser principal (alta, o antes no lo era). Volver a guardar uno que ya era
        // principal (editar su monto, inactivar el producto) no baja a nadie: los duplicados viejos se
        // corrigen a mano, desmarcando el que sobra.
        boolean yaEraPrincipal = entidadAnterior != null && Boolean.TRUE.equals(entidadAnterior.getPrincipal());
        if (Boolean.TRUE.equals(entity.getPrincipal()) && !yaEraPrincipal) {
            Long presentacionId = entity.getPresentacion() != null ? entity.getPresentacion().getId()
                    : entidadAnterior != null && entidadAnterior.getPresentacion() != null
                            ? entidadAnterior.getPresentacion().getId() : null;
            bajarOtrosPrincipales(presentacionId, entity.getId());
        }

        PrecioPorSucursal p = super.save(entity);
        repository.flush();

        try {
            if (esNuevo) {
                modificacionService.registrarInsercion(p, "PRECIO_POR_SUCURSAL", "productos", "precio_por_sucursal");
            } else if (entidadAnterior != null) {
                modificacionService.registrarActualizacion(entidadAnterior, p, "PRECIO_POR_SUCURSAL", "productos",
                        "precio_por_sucursal");
            }
        } catch (Exception ex) {
        }

        return p;
    }

    /**
     * Pasa a principal=false los otros principales de la presentacion, uno por uno y con save, para
     * que cada baja quede en el registro de modificaciones. Se guarda una copia: con
     * open-session-in-view, modificar la instancia gestionada haria que save la leyera ya cambiada
     * como «anterior».
     * <p>
     * Antes se bloquea la fila de la presentacion (SELECT ... FOR UPDATE) hasta el fin de la transaccion:
     * si dos usuarios marcan a la vez, el segundo espera y despues ve al primero ya marcado, y lo baja.
     * Sin el bloqueo los dos leerian «ninguno que bajar» y quedarian dos principales. No hay indice unico
     * porque los duplicados viejos siguen en la base hasta que se corrijan a mano.
     */
    private void bajarOtrosPrincipales(Long presentacionId, Long precioId) {
        if (presentacionId == null) return;
        repository.bloquearPresentacion(presentacionId);
        for (PrecioPorSucursal otro : repository.findByPresentacionIdAndPrincipalTrue(presentacionId)) {
            if (otro.getId().equals(precioId)) continue;
            save(new PrecioPorSucursal(otro.getId(), false, otro.getPresentacion(), otro.getTipoPrecio(),
                    otro.getSucursal(), otro.getPrecio(), otro.getCreadoEn(), otro.getUsuario(), otro.getActivo(),
                    otro.getMoneda()));
        }
    }

    @Override
    @javax.transaction.Transactional
    public Boolean deleteById(Long id) {
        try {
            PrecioPorSucursal entidad = repository.findById(id).orElse(null);
            if (entidad != null) {
                Boolean resultado = super.deleteById(id);
                try {
                    modificacionService.registrarEliminacion(entidad, "PRECIO_POR_SUCURSAL", "productos",
                            "precio_por_sucursal");
                } catch (Exception ex) {
                }
                return resultado;
            }
            return super.deleteById(id);
        } catch (Exception e) {
            return false;
        }
    }

    public PrecioPorSucursal findPrincipalByPrecionacionId(Long id) {
        return repository.findPrincipalByPresentacionId(id);
    }

    public PrecioPorSucursal findBySucursalIdAndPresentacionId(Long sucId, Long preId) {
        return repository.findBySucursalIdAndPresentacionId(sucId, preId);
    }

    public PrecioPorSucursal findBySucursalIdAndPresentacionIdAndTipoPrecioId(Long sucursalId, Long presentacionId,
            Long tipoPrecioId) {
        return repository.findBySucursalIdAndPresentacionIdAndTipoPrecioId(sucursalId, presentacionId, tipoPrecioId);
    }
}
