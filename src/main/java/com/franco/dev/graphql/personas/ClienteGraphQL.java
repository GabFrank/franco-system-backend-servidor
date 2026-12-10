package com.franco.dev.graphql.personas;

import com.franco.dev.config.multitenant.MultiTenantService;
import com.franco.dev.domain.general.Contacto;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.personas.enums.TipoCliente;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.graphql.personas.input.ClienteInput;
import com.franco.dev.graphql.personas.input.ClienteUpdateInput;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.general.ContactoService;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.modelmapper.ModelMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Component
public class ClienteGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private com.franco.dev.service.financiero.TesoreriaSecurityService seg;

    @Autowired
    private ClienteService service;

    @Autowired
    private UsuarioService usuarioService;

    @Autowired
    private PersonaService personaService;

    @Autowired
    private com.franco.dev.service.general.PaisService paisService;

    @Autowired
    private ContactoService contactoService;


    @Autowired
    private FuncionarioService funcionarioService;

    @Autowired
    private com.franco.dev.service.personas.ReglasConvenioService reglasConvenio;

    @Autowired
    private MultiTenantService multiTenantService;

    @Autowired
    private SucursalService sucursalService;

    public Optional<Cliente> cliente(Long id) {
        return service.findById(id);
    }

    public List<Cliente> clientePorTelefono(String texto) {
        List<Contacto> contactoList = contactoService.findByTelefonoOrNombre(texto);
        List<Cliente> clienteList = new ArrayList<>();
        for (Contacto c : contactoList) {
            clienteList.add(service.findByPersonaId(c.getPersona().getId()));
        }
        return clienteList;
    }

    public List<Cliente> clientes(int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    public List<Cliente> clientePorPersona(String texto) {
        if (texto == null) {
            texto = "";
        } else {
            texto = texto.toUpperCase();
        }

        return service.findByAll(texto);
    }

    public Page<Cliente> onSearchWithFilters(String texto, TipoCliente tipoCliente, Integer page, Integer size,
                                             Long grupoConvenioId, Boolean soloPrincipal) {
        if (texto == null && tipoCliente == null && grupoConvenioId == null) {
            return null;
        } else {
            return service.findByAll2(texto, tipoCliente, page, size, grupoConvenioId, Boolean.TRUE.equals(soloPrincipal));
        }
    }

    /** Los roles con los que el desktop abre Clientes (VER USUARIOS) y Personas (VER PERSONAS). */
    static final String[] ROLES_CLIENTES = {"VER USUARIOS", "VER PERSONAS"};

    /** Fija (o quita, con null) el tope de descuento propio del cliente. Exige TESORERIA GESTIONAR. */
    public Cliente saveClienteDescuentoTope(Long clienteId, BigDecimal porcentaje) {
        seg.requireGestionar();
        BigDecimal pct = null;
        if (porcentaje != null) {
            pct = porcentaje.setScale(2, RoundingMode.HALF_UP);
            if (pct.signum() <= 0 || pct.compareTo(new BigDecimal("100")) > 0) {
                throw new GraphQLException("El tope de descuento del cliente tiene que ser mayor a 0 y hasta 100. "
                        + "Vacío = usa el tope general.");
            }
        }
        Cliente cliente = service.findById(clienteId)
                .orElseThrow(() -> new GraphQLException("No existe el cliente " + clienteId));
        // #735: con un grupo principal con tope, rige el del grupo; quitar el propio (null) se permite.
        if (pct != null) {
            reglasConvenio.grupoConTope(cliente).ifPresent(g -> {
                throw new GraphQLException("El cliente usa el tope del grupo " + g.getNombre() + " ("
                        + g.getDescuentoTopePorcentaje().stripTrailingZeros().toPlainString()
                        + "%): no puede tener uno propio.");
            });
        }
        cliente.setDescuentoTopePorcentaje(pct);
        return service.save(cliente);
    }

    public Cliente saveCliente(ClienteInput input) {
        seg.requireAnyRole(ROLES_CLIENTES);
        Cliente previo = protegerCredito(input);
        Boolean modifPersona = false;
        ModelMapper m = new ModelMapper();
        Cliente e = m.map(input, Cliente.class);
        // el input no trae el saldo de la cuenta corriente: sin esto cada edicion lo dejaba en null
        if (previo != null) e.setSaldoActual(previo.getSaldoActual());
        // el input no trae el tope de descuento propio: se cambia con su mutation, no con cada edicion
        if (previo != null) e.setDescuentoTopePorcentaje(previo.getDescuentoTopePorcentaje());
        // ClienteInput no trae creadoEn: sin esto cada edicion lo dejaba en null
        if (previo != null) e.setCreadoEn(previo.getCreadoEn());
        if (input.getActivo() == null) {
            // caller no envió 'activo': preservar el valor actual (o true si es nuevo)
            e.setActivo(input.getId() != null
                    ? service.findById(input.getId()).map(Cliente::getActivo).orElse(true)
                    : true);
        }
        if (input.getUsuarioId() != null)
            e.setUsuario(usuarioService.findById(input.getUsuarioId()).orElse(null));
        if (input.getSucursalId() != null)
            e.setSucursal(sucursalService.findById(input.getSucursalId()).orElse(null));
        else if (previo != null)
            // el desktop no manda sucursalId: sin esto cada edicion la dejaba en null
            e.setSucursal(previo.getSucursal());
        if (input.getPersonaId() != null)
            e.setPersona(personaService.findById(input.getPersonaId()).orElse(null));
        if (e.getPersona() == null) {
            Persona newPersona = new Persona();
            newPersona.setNombre(input.getNombre());
            newPersona.setDireccion(input.getDireccion());
            newPersona.setDocumento(input.getDocumento());
            if (e.getUsuario() != null)
                newPersona.setUsuario(e.getUsuario());
            newPersona.setCreadoEn(LocalDateTime.now());
            newPersona = personaService.save(newPersona);
            e.setPersona(newPersona);
        }

        if (input.getDireccion() != null && !input.getDireccion().equals(e.getPersona().getDireccion())) {
            e.getPersona().setDireccion(input.getDireccion());
            modifPersona = true;
        }
        if (input.getNombre() != null && !input.getNombre().equals(e.getPersona().getNombre())) {
            e.getPersona().setNombre(input.getNombre());
            modifPersona = true;
        }
        // Pais del receptor (#666): el ModelMapper no lo mapea (paisId no es un campo de Cliente).
        if (input.getPaisId() != null && (e.getPersona().getPais() == null
                || !input.getPaisId().equals(e.getPersona().getPais().getId()))) {
            e.getPersona().setPais(paisService.findById(input.getPaisId())
                    .orElseThrow(() -> new graphql.GraphQLException("No existe el pais " + input.getPaisId())));
            modifPersona = true;
        }
        if (modifPersona) {
            personaService.save(e.getPersona());
        }
        e = service.save(e);
        Funcionario funcionario = funcionarioService.findByPersonaId(e.getPersona().getId());
        // NULL y 0 no son lo mismo (#735): NULL hereda el limite del grupo de convenio y 0 lo bloquea.
        if (funcionario != null && !java.util.Objects.equals(e.getCredito(), funcionario.getCredito())) {
            funcionario.setCredito(e.getCredito());
            funcionario = funcionarioService.save(funcionario);
        }
        return e;
    }

    /**
     * El credito de un cliente es plata: cambiarlo exige ADMIN, o RRHH GESTIONAR / CONFIG si la persona es
     * funcionario (el save se lo copia al legajo). Va antes de cualquier save. Null es "sin credito" (la X del
     * desktop lo borra asi), y pasar el cliente a otra persona exige ADMIN (la copia caeria sobre el legajo de
     * esa persona). En un alta se compara contra 0, o contra el credito del funcionario.
     */
    private Cliente protegerCredito(ClienteInput in) {
        Cliente previo = null;
        if (in.getId() != null) {
            previo = service.findById(in.getId())
                    .orElseThrow(() -> new graphql.GraphQLException("No existe el cliente " + in.getId()));
            Long personaGuardada = previo.getPersona() != null ? previo.getPersona().getId() : null;
            if (in.getPersonaId() != null && !in.getPersonaId().equals(personaGuardada)) seg.requireSuperusuario();
        }
        Long personaId = in.getPersonaId() != null ? in.getPersonaId()
                : previo != null && previo.getPersona() != null ? previo.getPersona().getId() : null;
        Funcionario funcionario = personaId != null ? funcionarioService.findByPersonaId(personaId) : null;
        float pedido = credito(in.getCredito());
        // En una edicion cuenta el limite efectivo (#735): con grupo de convenio, vacio hereda y 0 bloquea; sin
        // grupo, vacio y 0 dan lo mismo (un desktop viejo manda 0 por vacio).
        boolean cambia = previo != null && reglasConvenio.limiteEfectivo(previo) != reglasConvenio.limiteEfectivo(previo, in.getCredito())
                || funcionario != null && pedido != credito(funcionario.getCredito())
                || previo == null && funcionario == null && pedido != 0f;
        if (cambia) {
            if (funcionario != null) seg.requireAnyRole("RRHH GESTIONAR", "RRHH CONFIG");
            else seg.requireSuperusuario();
        }
        return previo;
    }

    private static float credito(Float c) { return c == null ? 0f : c; }

    public Boolean deleteCliente(Long id) {
        seg.requireSuperusuario(); // sin pantalla que la llame
        Boolean ok = service.deleteById(id);
        return ok;
    }

    public Long countCliente() {
        return service.count();
    }

    public Cliente clientePorPersonaId(Long id) {
        return service.findByPersonaId(id);
    }

    public ConsultaRucResponse consultaRuc(String ruc) {
        // Delegar al servicio SIFEN si está disponible
        // Este método se mantiene para compatibilidad con queries GraphQL existentes
        return null; // Por ahora retornar null, usar clientePorPersonaDocumentoDetallado para nueva funcionalidad
    }

    /**
     * Método legacy: Busca cliente por documento de persona.
     * Retorna Cliente si fue guardado exitosamente, null si no se pudo guardar.
     * Mantiene compatibilidad con frontend legacy.
     */
    public Cliente clientePorPersonaDocumento(String texto) {
        if (texto == null || texto.trim().isEmpty()) {
            return null;
        }

        // Un pasaporte (#666) no se reduce a sus digitos ("FX987654" traeria a la persona o al RUC 987654):
        // se busca tal cual, sin consultar SET ni crear.
        if (tieneLetras(texto)) return service.findByPersonaDocumento(texto.trim().toUpperCase());

        // Limpiar documento (remover guiones y caracteres especiales)
        String documentoLimpio = texto.trim().replaceAll("[^0-9]", "");

        try {
            // Usar el método del servicio que consulta SIFEN si es necesario
            Cliente cliente = service.buscarOCrearClientePorDocumento(documentoLimpio);
            return cliente;
        } catch (Exception e) {
            // Si hay error (ej: no es contribuyente), retornar null para mantener compatibilidad legacy
            return null;
        }
    }

    /**
     * Método nuevo: Busca cliente por documento de persona con información detallada.
     * Retorna ClienteResponse con información completa, incluyendo datos básicos cuando no se puede guardar.
     */
    public ClienteResponse clientePorPersonaDocumentoDetallado(String texto) {
        ClienteResponse response = new ClienteResponse();
        response.setWarnings(new ArrayList<>());
        response.setErrores(new ArrayList<>());
        response.setExito(false);

        if (texto == null || texto.trim().isEmpty()) {
            response.getErrores().add("El documento no puede estar vacío");
            return response;
        }

        if (tieneLetras(texto)) {
            Cliente cliente = service.findByPersonaDocumento(texto.trim().toUpperCase());
            if (cliente != null) {
                response.setCliente(cliente);
                response.setExito(true);
            } else {
                response.getErrores().add("No hay un cliente con el documento " + texto.trim());
            }
            return response;
        }

        // Limpiar documento (remover guiones y caracteres especiales)
        String documentoLimpio = texto.trim().replaceAll("[^0-9]", "");

        try {
            // Intentar buscar o crear cliente usando SIFEN
            Cliente cliente = service.buscarOCrearClientePorDocumento(documentoLimpio);
            
            if (cliente != null && cliente.getId() != null) {
                response.setCliente(cliente);
                response.setExito(true);
                return response;
            }

            // Si no se pudo crear cliente, intentar obtener datos básicos de SIFEN
            // (esto puede pasar si SIFEN está disponible pero hay algún problema al guardar)
            ClienteDatosBasicos datosBasicos = new ClienteDatosBasicos();
            datosBasicos.setRuc(documentoLimpio);
            response.setDatosBasicos(datosBasicos);
            response.getWarnings().add("No se pudo guardar el cliente, pero se puede generar la factura con los datos básicos.");
            response.setExito(false);

        } catch (RuntimeException e) {
            // Error conocido (ej: no es contribuyente)
            String mensajeError = e.getMessage();
            if (mensajeError != null && mensajeError.contains("no es contribuyente")) {
                response.getErrores().add(mensajeError);
            } else {
                response.getErrores().add("Error al buscar cliente: " + mensajeError);
            }
            response.setExito(false);
        } catch (Exception e) {
            response.getErrores().add("Error al buscar cliente: " + e.getMessage());
            response.setExito(false);
        }

        return response;
    }

    /** Pasaporte o documento extranjero (#666): no es un RUC ni una cedula. */
    static boolean tieneLetras(String documento) {
        return documento != null && documento.matches(".*[A-Za-z].*");
    }

}
