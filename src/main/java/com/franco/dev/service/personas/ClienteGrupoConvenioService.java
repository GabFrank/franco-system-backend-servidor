package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.ClienteGrupoConvenio;
import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.repository.personas.ClienteGrupoConvenioRepository;
import com.franco.dev.repository.personas.GrupoConvenioRepository;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/** Grupos de convenio de cada cliente y su principal (#735). Los permisos los controla ClienteGrupoConvenioGraphQL. */
@Service
@AllArgsConstructor
public class ClienteGrupoConvenioService {

    private final ClienteGrupoConvenioRepository miembros;
    private final GrupoConvenioRepository grupos;

    public List<ClienteGrupoConvenio> deCliente(Long clienteId) {
        return miembros.findByClienteIdOrderByIdAsc(clienteId);
    }

    public Optional<GrupoConvenio> principalActivo(Long clienteId) {
        return clienteId == null ? Optional.empty() : miembros.findPrincipalActivo(clienteId);
    }

    /**
     * Deja al cliente exactamente en {@code grupoIds} con {@code principalId} como principal. Con un solo grupo y
     * sin principal, ese es el principal. Un grupo inactivo no se puede sumar, pero si ya lo tenia se conserva.
     */
    @Transactional
    public List<ClienteGrupoConvenio> reemplazar(Long clienteId, List<Long> grupoIds, Long principalId, Usuario usuario) {
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(grupoIds != null ? grupoIds : Collections.<Long>emptyList()));
        ids.removeIf(Objects::isNull);
        Long principal = principalId;
        if (principal != null && !ids.contains(principal)) {
            throw new GraphQLException("El grupo principal tiene que ser uno de los grupos del cliente.");
        }
        if (principal == null && !ids.isEmpty()) {
            if (ids.size() > 1) throw new GraphQLException("Elegí cuál es el grupo principal.");
            principal = ids.get(0);
        }

        List<ClienteGrupoConvenio> actuales = deCliente(clienteId);
        Map<Long, ClienteGrupoConvenio> porGrupo = new HashMap<>();
        for (ClienteGrupoConvenio m : actuales) porGrupo.put(m.getGrupoConvenio().getId(), m);

        Map<Long, GrupoConvenio> nuevos = new HashMap<>();
        for (Long id : ids) {
            if (porGrupo.containsKey(id)) continue;
            GrupoConvenio g = grupos.findById(id)
                    .orElseThrow(() -> new GraphQLException("No existe el grupo de convenio " + id));
            if (!Boolean.TRUE.equals(g.getActivo())) {
                throw new GraphQLException("El grupo " + g.getNombre() + " está inactivo.");
            }
            nuevos.put(id, g);
        }

        // 1) El principal viejo se apaga en la base antes que nada: el indice unico parcial no admite dos.
        for (ClienteGrupoConvenio m : actuales) {
            if (Boolean.TRUE.equals(m.getPrincipal()) && !m.getGrupoConvenio().getId().equals(principal)) {
                m.setPrincipal(false);
                miembros.saveAndFlush(m);
            }
        }
        // 2) Los que salen.
        for (ClienteGrupoConvenio m : actuales) {
            if (!ids.contains(m.getGrupoConvenio().getId())) miembros.delete(m);
        }
        miembros.flush();
        // 3) Los que quedan y los nuevos, en el orden pedido.
        List<ClienteGrupoConvenio> resultado = new ArrayList<>();
        for (Long id : ids) {
            boolean esPrincipal = id.equals(principal);
            ClienteGrupoConvenio m = porGrupo.get(id);
            if (m == null) {
                m = new ClienteGrupoConvenio();
                m.setClienteId(clienteId);
                m.setGrupoConvenio(nuevos.get(id));
                m.setPrincipal(esPrincipal);
                m.setUsuario(usuario);
                m.setCreadoEn(LocalDateTime.now());
                m = miembros.save(m);
            } else if (esPrincipal && !Boolean.TRUE.equals(m.getPrincipal())) {
                m.setPrincipal(true);
                m = miembros.save(m);
            }
            resultado.add(m);
        }
        return resultado;
    }
}
