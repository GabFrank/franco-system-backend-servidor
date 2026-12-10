package com.franco.dev.graphql.financiero;

import org.springframework.beans.factory.annotation.Autowired;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.domain.financiero.GastoRendicion;
import com.franco.dev.domain.financiero.PreGasto;
import com.franco.dev.domain.financiero.enums.EstadoPreGasto;
import com.franco.dev.graphql.financiero.input.GastoRendicionInput;
import com.franco.dev.service.financiero.GastoRendicionService;
import com.franco.dev.service.financiero.PreGastoService;
import com.franco.dev.service.financiero.TipoGastoService;
import com.franco.dev.service.activos.EnteService;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class GastoRendicionGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private TesoreriaSecurityService seg;

    private final GastoRendicionService service;
    private final PreGastoService preGastoService;
    private final TipoGastoService tipoGastoService;
    private final EnteService enteService;
    private final PersonaService personaService;
    private final UsuarioService usuarioService;

    public List<GastoRendicion> gastoRendicionesByPreGasto(Long preGastoId, Long sucursalId) {
        return service.findByPreGasto(preGastoId, sucursalId);
    }

    public GastoRendicion saveGastoRendicion(GastoRendicionInput input) {
        PreGasto pg = exigirPuedeRendir(input);
        GastoRendicion entity = new GastoRendicion();
        entity.setPreGasto(pg);
        if (input.getTipoGastoId() != null) {
            entity.setTipoGasto(tipoGastoService.findById(input.getTipoGastoId()).orElse(null));
        } else if (pg.getTipoGasto() != null) {
            entity.setTipoGasto(pg.getTipoGasto());
        }

        entity.setMontoTotal(input.getMontoTotal());
        entity.setFotoFacturaUrl(service.serializeIncomingImagePayload(
                input.getFotosFacturaUrls(), input.getFotoFacturaUrl()));
        entity.setFotoProductoUrl(service.serializeIncomingImagePayload(
                input.getFotosProductoUrls(), input.getFotoProductoUrl()));
        
        if (input.getEnteId() != null) {
            entity.setEnte(enteService.findById(input.getEnteId()).orElse(null));
        }
        
        entity.setKmActual(input.getKmActual());
        entity.setLitros(input.getLitros());
        entity.setPrecioPorLitro(input.getPrecioPorLitro());
        entity.setUbicacionProvisoria(input.getUbicacionProvisoria());
        entity.setEstablecimientoAlimentacion(input.getEstablecimientoAlimentacion());

        // Quien rinde es el usuario de la sesion; el usuarioId del input solo si no hay sesion.
        com.franco.dev.domain.personas.Usuario yo = seg.currentUsuario();
        if (yo != null && yo.getId() != null) {
            entity.setUsuario(usuarioService.findById(yo.getId()).orElse(null));
        } else if (input.getUsuarioId() != null) {
            entity.setUsuario(usuarioService.findById(input.getUsuarioId()).orElse(null));
        }

        if (input.getFuncionariosComensalesIds() != null) {
            entity.setFuncionariosComensales(input.getFuncionariosComensalesIds().stream()
                    .map(id -> personaService.findById(id).orElse(null))
                    .collect(Collectors.toList()));
        }

        return service.save(entity);
    }

    /**
     * Issue #177. Rinde un gasto ya entregado (TRAMITE o PAGADO, lo mismo que habilita «Rendir» en la PWA y en
     * frc-mobile) quien estuvo en el: el responsable, el delegado, quien confirmo el retiro o quien creo la
     * solicitud; o caja (ANALISIS DE CAJA, y ADMIN). Una rendicion guardada no se reescribe: ningun cliente
     * edita, y reescribirla cambiaba lo gastado y el saldo a devolver del gasto.
     */
    private PreGasto exigirPuedeRendir(GastoRendicionInput input) {
        if (input == null || input.getId() != null) {
            throw new GraphQLException("Una rendición ya guardada no se modifica.");
        }
        if (input.getPreGastoId() == null || input.getSucursalId() == null) {
            throw new GraphQLException("La rendición tiene que indicar la solicitud de gasto.");
        }
        PreGasto pg = preGastoService.findByIdAndSucursalId(input.getPreGastoId(), input.getSucursalId());
        if (pg == null) {
            throw new GraphQLException("No existe la solicitud de gasto " + input.getPreGastoId() + ".");
        }
        if (pg.getEstado() != EstadoPreGasto.TRAMITE && pg.getEstado() != EstadoPreGasto.PAGADO) {
            throw new GraphQLException("Solo se rinde un gasto ya entregado.");
        }
        if (seg.hasAnyRole(TesoreriaSecurityService.ANALISIS_DE_CAJA)) return pg;
        com.franco.dev.domain.personas.Usuario yo = seg.currentUsuario();
        Long miPersona = yo != null && yo.getPersona() != null ? yo.getPersona().getId() : null;
        boolean involucrado = miPersona != null && (esPersona(pg.getFuncionario(), miPersona)
                || esPersona(pg.getDelegadoA(), miPersona) || esPersona(pg.getRetiroConfirmadoFuncionario(), miPersona));
        boolean creador = yo != null && yo.getId() != null && pg.getUsuario() != null
                && yo.getId().equals(pg.getUsuario().getId());
        if (!involucrado && !creador) {
            throw new GraphQLException("No autorizado: rinde el responsable del gasto o el rol "
                    + TesoreriaSecurityService.ANALISIS_DE_CAJA + ".");
        }
        return pg;
    }

    private static boolean esPersona(com.franco.dev.domain.personas.Persona p, Long personaId) {
        return p != null && personaId.equals(p.getId());
    }

    public Boolean deleteGastoRendicion(Long id) {
        seg.requireSuperusuario();
        return service.deleteById(id);
    }
}
