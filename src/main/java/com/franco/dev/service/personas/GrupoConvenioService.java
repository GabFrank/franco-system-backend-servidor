package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.personas.input.GrupoConvenioInput;
import com.franco.dev.repository.personas.ClienteGrupoConvenioRepository;
import com.franco.dev.repository.personas.GrupoConvenioRepository;
import com.franco.dev.utilitarios.Paginacion;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Alta, edicion y baja de grupos de convenio (#735). Los permisos los controla GrupoConvenioGraphQL. */
@Service
@AllArgsConstructor
public class GrupoConvenioService {

    private static final BigDecimal CIEN = new BigDecimal("100");

    private final GrupoConvenioRepository repository;
    private final ClienteGrupoConvenioRepository miembros;

    public Optional<GrupoConvenio> findById(Long id) {
        return id == null ? Optional.empty() : repository.findById(id);
    }

    public Page<GrupoConvenio> buscar(String texto, Boolean activo, Integer page, Integer size) {
        String t = texto == null || texto.trim().isEmpty() ? "%" : "%" + texto.trim().toUpperCase().replace(' ', '%') + "%";
        return repository.findByFiltro(t, activo, Paginacion.of(page, size));
    }

    public List<GrupoConvenio> activos() {
        return repository.findByActivoTrueOrderByNombreAsc();
    }

    public long cantidadClientes(Long grupoId) {
        return miembros.countByGrupoConvenioId(grupoId);
    }

    @Transactional
    public GrupoConvenio save(GrupoConvenioInput in, Usuario usuario) {
        String nombre = in.getNombre() != null ? in.getNombre().trim() : "";
        if (nombre.isEmpty()) {
            throw new GraphQLException("El nombre del grupo de convenio es obligatorio.");
        }
        Optional<GrupoConvenio> mismoNombre = repository.findByNombreNormalizado(in.getNombre());
        if (mismoNombre.isPresent() && !mismoNombre.get().getId().equals(in.getId())) {
            throw new GraphQLException("Ya existe un grupo de convenio con ese nombre.");
        }
        BigDecimal tope = in.getDescuentoTopePorcentaje() == null ? null
                : BigDecimal.valueOf(in.getDescuentoTopePorcentaje()).setScale(2, RoundingMode.HALF_UP);
        if (tope != null && (tope.signum() <= 0 || tope.compareTo(CIEN) > 0)) {
            throw new GraphQLException("El tope de descuento del grupo tiene que ser mayor a 0 y hasta 100. Vacío = sin tope.");
        }
        BigDecimal limite = in.getLimiteCredito() == null ? null
                : BigDecimal.valueOf(in.getLimiteCredito()).setScale(2, RoundingMode.HALF_UP);
        if (limite != null && limite.signum() <= 0) {
            throw new GraphQLException("El límite de crédito del grupo tiene que ser mayor a 0. Vacío = sin límite.");
        }
        GrupoConvenio g = in.getId() != null
                ? repository.findById(in.getId()).orElseThrow(() -> new GraphQLException("No existe el grupo de convenio " + in.getId()))
                : new GrupoConvenio();
        if (g.getId() == null) {
            g.setCreadoEn(LocalDateTime.now());
            g.setUsuario(usuario);
        }
        g.setNombre(nombre);
        g.setDescripcion(in.getDescripcion() != null && !in.getDescripcion().trim().isEmpty() ? in.getDescripcion().trim() : null);
        g.setDescuentoTopePorcentaje(tope);
        g.setLimiteCredito(limite);
        g.setActivo(in.getActivo() != null ? in.getActivo() : (g.getActivo() != null ? g.getActivo() : true));
        return repository.save(g);
    }

    /** true = borrado; false = tenia clientes y quedo inactivo. */
    @Transactional
    public boolean delete(Long id) {
        GrupoConvenio g = repository.findById(id)
                .orElseThrow(() -> new GraphQLException("No existe el grupo de convenio " + id));
        if (miembros.existsByGrupoConvenioId(id)) {
            g.setActivo(false);
            repository.save(g);
            return false;
        }
        repository.delete(g);
        return true;
    }
}
