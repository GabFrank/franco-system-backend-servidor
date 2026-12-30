package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.personas.enums.TipoCliente;
import com.franco.dev.repository.personas.FuncionarioRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.personas.event.FuncionarioInactivadoEvent;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
@AllArgsConstructor
public class FuncionarioService extends CrudService<Funcionario, FuncionarioRepository, Long> {

    private final FuncionarioRepository repository;
    private final UsuarioService usuarioService;
    private final ClienteService clienteService;
    private final org.springframework.context.ApplicationEventPublisher publisher;

    @Override
    public FuncionarioRepository getRepository() {
        return repository;
    }

    public Page<Funcionario> findAllWithPage(Long id, String nombre, List<Long> sucursalList, Pageable pageable) {
        return repository.findAllWithFilterAndPage(id, nombre, sucursalList, null, null, null, null, null, null, pageable);
    }

    public Page<Funcionario> findAllWithPage(Long id, String nombre, List<Long> sucursalList,
            Boolean activo, Long cargoId, Boolean diarista, Boolean fasePrueba, Boolean cobraBanco, Boolean ipsActivo,
            Pageable pageable) {
        return repository.findAllWithFilterAndPage(id, nombre, sucursalList, activo, cargoId, diarista, fasePrueba,
                cobraBanco, ipsActivo, pageable);
    }

    /**
     * El responsable elegido para un egreso de caja: null si no se eligió, error si el id no existe
     * (un id inválido no puede guardarse en silencio como «sin responsable»).
     */
    public Funcionario responsableOpcional(Long id) {
        if (id == null) return null;
        return repository.findById(id)
                .orElseThrow(() -> new graphql.GraphQLException("Funcionario responsable no encontrado: " + id));
    }

    public Funcionario findByPersonaId(Long id) {
        return repository.findByPersonaId(id);
    }

    public Funcionario findByUsuarioId(Long id) {
        return repository.findByUsuarioId(id);
    }

    public List<Funcionario> findByPersonaNombre(String texto) {
        return repository.findByIdOrPersonaNombre(texto.toUpperCase());
    }

    public Page<Funcionario> searchPage(String texto, Boolean soloActivos, Pageable pageable) {
        texto = texto != null && !texto.isBlank() ? texto.trim().replace(" ", "%").toUpperCase() : "%";
        return repository.searchPage(texto, Boolean.TRUE.equals(soloActivos), pageable);
    }

    /**
     * Asigna el cargo a varios funcionarios a la vez (lista de Cargos). Solo cambia
     * el cargo: no pasa por save() porque no toca activo, cliente ni usuario. Todos
     * o ninguno: un id que no existe corta antes de guardar. Devuelve cuantos cambiaron.
     */
    @Transactional
    public int asignarCargo(com.franco.dev.domain.empresarial.Cargo cargo, List<Long> funcionarioIds) {
        if (funcionarioIds == null || funcionarioIds.isEmpty()) {
            return 0;
        }
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>(funcionarioIds);
        List<Funcionario> encontrados = repository.findAllById(ids);
        java.util.Set<Long> faltan = new java.util.LinkedHashSet<>(ids);
        encontrados.forEach(f -> faltan.remove(f.getId()));
        if (!faltan.isEmpty()) {
            throw new graphql.GraphQLException("No existe el funcionario " + faltan.iterator().next());
        }
        List<Funcionario> cambiados = new java.util.ArrayList<>();
        for (Funcionario f : encontrados) {
            if (f.getCargo() == null || !Objects.equals(f.getCargo().getId(), cargo.getId())) {
                f.setCargo(cargo);
                cambiados.add(f);
            }
        }
        if (!cambiados.isEmpty()) {
            repository.saveAll(cambiados);
        }
        return cambiados.size();
    }

    @Override
    @Transactional
    public Funcionario save(Funcionario entity) {
        boolean esNuevo = entity.getId() == null;

        // Se lee ANTES de persistir. En el path de update la entity NO viene detached:
        // el resolver la obtiene con findById y la muta, así que está managed y sucia
        // dentro del EntityManager de la request (OpenEntityManagerInViewFilter).
        // Por eso findActivoById lleva el hint flushMode=COMMIT: sin él Hibernate
        // auto-flushea el UPDATE antes del SELECT y activoAnterior vendría ya con el
        // valor nuevo, salteando la cascada en ambos sentidos.
        Boolean activoAnterior = esNuevo ? null : repository.findActivoById(entity.getId());

        if (esNuevo) {
            entity.setCreadoEn(LocalDateTime.now());
            entity.setActivo(true);
        }
        if (Boolean.FALSE.equals(entity.getActivo())) {
            // El resolver re-sincroniza cliente.credito desde funcionario.credito después
            // de este save; sin esto el cliente recuperaría el crédito que la cascada borró.
            entity.setCredito(0f);
        } else if (Boolean.TRUE.equals(entity.getActivo())) {
            // Reincorporado: con el egreso viejo cargado no se le genera el bono recurrente y el finiquito
            // siguiente no registra su fecha.
            entity.setFechaEgreso(null);
            entity.setMotivoEgreso(null);
        }

        Funcionario e = repository.save(entity);

        if (!esNuevo && !Objects.equals(activoAnterior, e.getActivo())) {
            aplicarCascadaEstado(e);
            // La baja se avisa desde la transicion y no desde cada boton: al funcionario lo
            // inactivan egresar(), el pago del finiquito, el pago por tesoreria y el toggle
            // del legajo, y solo el primero pasa por egresar(). Ver issue #295.
            if (Boolean.FALSE.equals(e.getActivo())) {
                publisher.publishEvent(new FuncionarioInactivadoEvent(this, e.getId()));
            } else if (Boolean.TRUE.equals(e.getActivo())) {
                publisher.publishEvent(new com.franco.dev.service.personas.event.FuncionarioReactivadoEvent(this, e.getId()));
            }
        }
        return e;
    }

    /**
     * Propaga el estado activo/inactivo del funcionario a su usuario y a su cliente.
     * Al inactivar, el cliente pierde el beneficio de funcionario: pasa a NORMAL con crédito 0.
     * Al reactivar vuelve a FUNCIONARIO, pero el crédito NO se restaura: se carga a mano.
     */
    private void aplicarCascadaEstado(Funcionario f) {
        Persona persona = f.getPersona();
        if (persona == null || persona.getId() == null) {
            log.warn("Funcionario {} sin persona: no se cascadea el estado activo", f.getId());
            return;
        }
        boolean activo = Boolean.TRUE.equals(f.getActivo());

        Usuario usuario = usuarioService.findByPersonaId(persona.getId());
        if (usuario == null) usuario = f.getUsuario();
        if (usuario != null) {
            usuario.setActivo(activo);
            usuarioService.save(usuario);
        }

        Cliente cliente = clienteService.findByPersonaId(persona.getId());
        if (cliente != null) {
            cliente.setActivo(activo);
            cliente.setTipo(activo ? TipoCliente.FUNCIONARIO : TipoCliente.NORMAL);
            cliente.setCredito(0f);
            clienteService.save(cliente);
        }
    }
}
