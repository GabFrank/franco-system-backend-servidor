package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.dto.CobroConvenioCliente;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.repository.financiero.VentaCreditoRepository;
import com.franco.dev.repository.personas.ClienteGrupoConvenioRepository;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Cobro por grupo de convenio (#735): lo mismo que "Cobrar todo" de la lista de clientes (las ventas a credito
 * abiertas pasan a FINALIZADO con fecha de cobro), para los clientes elegidos de un grupo y en una transaccion.
 * No mueve caja, banco ni tesoreria, igual que hoy.
 */
@Service
@AllArgsConstructor
public class CobroConvenioGrupoService {

    private final VentaCreditoRepository ventas;
    private final VentaCreditoService ventaCreditoService;
    private final ClienteGrupoConvenioRepository miembros;

    /** Clientes del grupo con ventas a credito abiertas, con su deuda: una sola consulta agregada. */
    public List<CobroConvenioCliente> preview(Long grupoId, boolean soloPrincipal) {
        List<CobroConvenioCliente> r = new ArrayList<>();
        for (Object[] fila : ventas.resumenAbiertasDeGrupo(grupoId, soloPrincipal)) {
            CobroConvenioCliente c = new CobroConvenioCliente();
            c.setClienteId(((Number) fila[0]).longValue());
            c.setNombre((String) fila[1]);
            c.setDocumento((String) fila[2]);
            c.setPrincipal((Boolean) fila[3]);
            c.setCantidadVentas(((Number) fila[4]).intValue());
            c.setDeuda(fila[5] != null ? ((Number) fila[5]).doubleValue() : 0d);
            r.add(c);
        }
        return r;
    }

    /**
     * Finaliza las ventas que siguen abiertas de {@code clienteIds}. Si alguno no es del grupo (con el criterio de
     * {@code soloPrincipal}) no se cobra a nadie. Devuelve lo cobrado por cliente, con las ventas, para el recibo.
     */
    @Transactional
    public List<CobroConvenioCliente> cobrar(Long grupoId, List<Long> clienteIds, boolean soloPrincipal) {
        if (clienteIds == null || clienteIds.isEmpty()) return Collections.emptyList();
        Set<Long> delGrupo = new HashSet<>(miembros.findClienteIdsDeGrupo(grupoId, soloPrincipal));
        Set<Long> pedidos = new LinkedHashSet<>(clienteIds);
        for (Long id : pedidos) {
            if (!delGrupo.contains(id)) throw new GraphQLException("El cliente " + id + " no es del grupo.");
        }
        LocalDateTime ahora = LocalDateTime.now();
        Map<Long, CobroConvenioCliente> porCliente = new LinkedHashMap<>();
        for (VentaCredito vc : ventas.findAbiertasDeClientes(pedidos)) {
            if (vc.getEstado() != EstadoVentaCredito.ABIERTO) continue;
            vc.setEstado(EstadoVentaCredito.FINALIZADO);
            vc.setFechaCobro(ahora);
            ventaCreditoService.save(vc);
            Long clienteId = vc.getCliente().getId();
            CobroConvenioCliente c = porCliente.computeIfAbsent(clienteId, k -> {
                CobroConvenioCliente n = new CobroConvenioCliente();
                n.setClienteId(k);
                if (vc.getCliente().getPersona() != null) {
                    n.setNombre(vc.getCliente().getPersona().getNombre());
                    n.setDocumento(vc.getCliente().getPersona().getDocumento());
                }
                n.setCantidadVentas(0);
                n.setDeuda(0d);
                return n;
            });
            c.setCantidadVentas(c.getCantidadVentas() + 1);
            c.setDeuda(c.getDeuda() + (vc.getValorTotal() != null ? vc.getValorTotal() : 0d));
            c.getVentas().add(new CobroConvenioCliente.VentaCreditoRef(vc.getId(), vc.getSucursalId()));
        }
        return new ArrayList<>(porCliente.values());
    }
}
