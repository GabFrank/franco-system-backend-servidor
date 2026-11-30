package com.franco.dev.graphql.personas;

import com.franco.dev.config.multitenant.MultiTenantService;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.config.multitenant.CustomPage;
import com.franco.dev.config.multitenant.CustomPageImpl;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.graphql.personas.input.PersonaInput;
import com.franco.dev.service.general.CiudadService;
import com.franco.dev.service.personas.PersonaService;
import graphql.GraphQLException;
import com.franco.dev.service.personas.UsuarioService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.modelmapper.ModelMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;

@Component
public class PersonaGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    /** Pantallas que dan de alta personas y proveedores: personas, usuarios, funcionarios, RRHH, compras y gastos. */
    public static final String[] ROLES_PERSONAS = java.util.stream.Stream.concat(
            java.util.stream.Stream.of("VER PERSONAS", "EDITAR PERSONAS", "VER USUARIOS", "EDITAR USUARIOS",
                    "VER FUNCIONARIOS", "CREAR FUNCIONARIOS", "EDITAR FUNCIONARIOS", "RRHH VER", "RRHH GESTIONAR"),
            com.franco.dev.service.operaciones.compras.ComprasSecurityService.ROLES_COMPRAS.stream())
            .toArray(String[]::new);

    /** Lecturas de personas y usuarios: los mismos roles que dan de alta personas (constante aparte de la de escritura). */
    public static final String[] ROLES_LECTURA_PERSONAS = ROLES_PERSONAS.clone();

    /** Buscar persona: las pantallas de alta de personas y, además, nominar o emitir una factura legal. */
    static final String[] ROLES_BUSCAR_PERSONA = java.util.stream.Stream.concat(java.util.Arrays.stream(ROLES_PERSONAS),
            java.util.stream.Stream.of(com.franco.dev.service.financiero.FacturacionSecurityService.VER,
                    com.franco.dev.service.financiero.FacturacionSecurityService.EMITIR)).toArray(String[]::new);
    static final String VER_PERSONAS = "VER PERSONAS";
    static final String EDITAR_PERSONAS = "EDITAR PERSONAS";

    @Autowired
    private com.franco.dev.service.financiero.TesoreriaSecurityService seg;

    @Autowired
    private PersonaService service;

    @Autowired
    private UsuarioService usuarioService;

    @Autowired
    private CiudadService ciudadService;

    @Autowired
    private com.franco.dev.service.general.PaisService paisService;

    @Autowired
    private com.franco.dev.service.personas.PersonaPaisBackfillService paisBackfillService;


    @Autowired
    private MultiTenantService multiTenantService;

    /** Control de rol en las lecturas de personas: ver `UsuarioGraphQL#lecturasRestringidas`. */
    @Value("${personas.lecturas.restringidas:false}")
    private boolean lecturasRestringidas;

    public Optional<Persona> persona(Long id) {
        if (lecturasRestringidas && !esPersonaPropia(seg, id)) seg.requireAnyRole(ROLES_LECTURA_PERSONAS);
        return service.findById(id);
    }

    /** `personaId` es la persona del usuario de la sesión. */
    static boolean esPersonaPropia(com.franco.dev.service.financiero.TesoreriaSecurityService seg, Long personaId) {
        com.franco.dev.domain.personas.Usuario yo = seg.currentUsuario();
        return yo != null && yo.getPersona() != null && personaId != null && personaId.equals(yo.getPersona().getId());
    }

    public List<Persona> personaSearch(String texto) {
        seg.requireAnyRole(ROLES_BUSCAR_PERSONA);
        return service.findByAll(texto);
    }

    public CustomPage<Persona> personaSearchPage(String texto, Integer page, Integer size) {
        if (lecturasRestringidas) seg.requireAnyRole(ROLES_LECTURA_PERSONAS);
        int p = (page == null || page < 0) ? 0 : page;
        int s = (size == null || size <= 0) ? 15 : size;
        Pageable pageable = PageRequest.of(p, s);
        org.springframework.data.domain.Page<Persona> pageResult = service.findByAllWithPage(texto, p, s);
        return new CustomPageImpl<>(pageResult.getContent(), pageable, pageResult.getTotalElements(), null);
    }

    public List<Persona> personas(int page, int size) {
        seg.requireAnyRole(VER_PERSONAS, EDITAR_PERSONAS);
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    public Persona savePersona(PersonaInput input) {
        seg.requireAnyRole(PersonaGraphQL.ROLES_PERSONAS);
        if (PersonaService.esDocumentoParcial(input.getDocumento()))
            throw new GraphQLException("El documento tiene que estar completo.");
        if (!PersonaService.imagenesValidas(input.getImagenes()))
            throw new GraphQLException("La imagen tiene que ser un nombre de archivo, no una ruta.");
        Persona e;

        if (input.getId() != null) {
            e = service.findById(input.getId()).orElse(new Persona());
        } else {
            e = new Persona();
        }

        if (input.getNombre() != null)
            e.setNombre(input.getNombre());
        if (input.getApodo() != null)
            e.setApodo(input.getApodo());
        if (input.getDocumento() != null)
            e.setDocumento(input.getDocumento());
        if (input.getEmail() != null)
            e.setEmail(input.getEmail());
        if (input.getDireccion() != null)
            e.setDireccion(input.getDireccion());
        if (input.getTelefono() != null)
            e.setTelefono(input.getTelefono());
        if (input.getSexo() != null)
            e.setSexo(input.getSexo());
        if (input.getSocialMedia() != null)
            e.setSocialMedia(input.getSocialMedia());
        if (input.getImagenes() != null)
            e.setImagenes(input.getImagenes());

        if (input.getUsuarioId() != null)
            e.setUsuario(usuarioService.findById(input.getUsuarioId()).orElse(null));
        if (input.getCiudadId() != null)
            e.setCiudad(ciudadService.findById(input.getCiudadId()).orElse(null));
        // Correccion del pais del receptor (#666): desde la administracion de personas (ROLES_PERSONAS) reemplaza;
        // la caja solo lo pone si no hay.
        if (input.getPaisId() != null)
            e.setPais(paisService.findById(input.getPaisId())
                    .orElseThrow(() -> new GraphQLException("No existe el pais " + input.getPaisId())));
        if (input.getNacimiento() != null)
            e.setNacimiento(stringToDate(input.getNacimiento()));

        e = service.save(e);
        return e;
    }

    public com.franco.dev.service.personas.PersonaPaisBackfillService.Resultado backfillPaisPersonas(List<Long> sucursalIds) {
        seg.requireSuperusuario();
        return paisBackfillService.ejecutar(sucursalIds);
    }

    public Persona updatePersona(Long id, PersonaInput personaInput) {
        ModelMapper m = new ModelMapper();
        Persona persona = service.getOne(id);
        persona = m.map(personaInput, Persona.class);
        return service.save(persona);
    }

    public Boolean deletePersona(Long id) {
        // solo la llama el rollback del wizard de alta de funcionario
        seg.requireAnyRole(FuncionarioGraphQL.ROLES_ALTA);
        Boolean ok = service.deleteById(id);
        return ok;
    }

    public Long countPersona() {
        seg.requireAnyRole(VER_PERSONAS, EDITAR_PERSONAS);
        return service.count();
    }

    public Persona personaPorDocumento(String texto){
        return service.findByDocumento(texto);
    }
}
