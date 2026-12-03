package com.franco.dev.graphql.personas;

import com.franco.dev.config.multitenant.MultiTenantService;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.personas.UsuarioRole;
import com.franco.dev.domain.personas.enums.ResultadoIncorporacionEmbedding;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.graphql.personas.input.FrameFacialInput;
import com.franco.dev.graphql.personas.input.UsuarioInput;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.personas.LimiteIntentosVerificacionFacial;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioRoleService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.modelmapper.ModelMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
public class UsuarioGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    // Los mismos roles con los que el desktop habilita cada pantalla.
    static final String EDITAR_USUARIOS = "EDITAR USUARIOS";
    static final String VER_FUNCIONARIOS = "VER FUNCIONARIOS";
    static final String RRHH_GESTIONAR = "RRHH GESTIONAR";
    static final String VER_USUARIOS = "VER USUARIOS";
    static final String RRHH_VER = "RRHH VER";
    /** El buscador de usuario: la pantalla de usuarios, gestionar accesos de una caja mayor y el solicitante de un gasto. */
    static final String[] ROLES_BUSCADOR_USUARIO = java.util.stream.Stream.concat(
            java.util.stream.Stream.of(VER_USUARIOS, EDITAR_USUARIOS, TesoreriaSecurityService.ANALISIS_DE_CAJA,
                    TesoreriaSecurityService.CAJA),
            java.util.Arrays.stream(TesoreriaSecurityService.TODOS)).toArray(String[]::new);
    /** El wizard de funcionario borra el usuario que acaba de crear si falla un paso posterior. */
    static final int MINUTOS_ROLLBACK_WIZARD = 15;

    @Autowired
    private TesoreriaSecurityService seg;

    @Autowired
    private UsuarioService service;

    @Autowired
    private PersonaService personaService;

    @Autowired
    private RoleService roleService;

    @Autowired
    private UsuarioRoleService usuarioRoleService;


    @Autowired
    private MultiTenantService multiTenantService;

    @Autowired
    private com.franco.dev.service.personas.VerificacionFacialService verificacionFacialService;

    @Autowired
    private LimiteIntentosVerificacionFacial limiteVerificacion;

    /**
     * Control de rol en las lecturas de usuarios (`personas.lecturas.restringidas`, apagado por defecto). Prendido,
     * un usuario sin {@link PersonaGraphQL#ROLES_LECTURA_PERSONAS} lee solo lo suyo; los buscadores y selectores
     * usan las consultas acotadas de {@link PersonasResumenGraphQL}. Se lee al arrancar.
     */
    @Value("${personas.lecturas.restringidas:false}")
    private boolean lecturasRestringidas;

    public Optional<Usuario> usuario(Long id) {
        if (lecturasRestringidas && !esTitular(seg, id)) seg.requireAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
        return service.findById(id);
    }

    public Usuario usuarioPorPersonaId(Long id) {
        if (lecturasRestringidas && !PersonaGraphQL.esPersonaPropia(seg, id)) {
            seg.requireAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
        }
        return service.findByPersonaId(id);
    }

    public List<Usuario> usuarioSearch(String texto) {
        if (lecturasRestringidas) seg.requireAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
        return service.findbyIdOrPersona(texto);
    }

    /** `id` es el usuario de la sesión. */
    static boolean esTitular(TesoreriaSecurityService seg, Long id) {
        Usuario yo = seg.currentUsuario();
        return yo != null && id != null && id.equals(yo.getId());
    }

    public List<Usuario> usuarios(int page, int size) {
        seg.requireAnyRole(VER_USUARIOS, EDITAR_USUARIOS);
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    public com.franco.dev.config.multitenant.CustomPage<Usuario> usuarioSearchPaginated(String texto, Integer page, Integer size) {
        seg.requireAnyRole(ROLES_BUSCADOR_USUARIO);
        org.springframework.data.domain.Page<Usuario> pageResult = service.findbyIdOrPersonaPaginated(texto, page, size);
        return new com.franco.dev.config.multitenant.CustomPageImpl<>(pageResult.getContent(), pageResult.getPageable(), pageResult.getTotalElements(), null);
    }

    public com.franco.dev.config.multitenant.CustomPage<Usuario> usuarioSearchPaginatedPorRoles(String texto, Integer page, Integer size, List<Long> roleIds) {
        seg.requireAnyRole(VER_USUARIOS, EDITAR_USUARIOS);
        org.springframework.data.domain.Page<Usuario> pageResult = service.findbyIdOrPersonaPaginated(texto, page, size, roleIds);
        return new com.franco.dev.config.multitenant.CustomPageImpl<>(pageResult.getContent(), pageResult.getPageable(), pageResult.getTotalElements(), null);
    }

    public com.franco.dev.config.multitenant.CustomPage<Usuario> usuarioSearchPaginatedConFiltros(String texto, Integer page, Integer size, List<Long> roleIds, Boolean activo) {
        seg.requireAnyRole(VER_USUARIOS, EDITAR_USUARIOS);
        org.springframework.data.domain.Page<Usuario> pageResult = service.findbyIdOrPersonaPaginated(texto, page, size, roleIds, activo);
        return new com.franco.dev.config.multitenant.CustomPageImpl<>(pageResult.getContent(), pageResult.getPageable(), pageResult.getTotalElements(), null);
    }

    public Usuario saveUsuario(UsuarioInput input) {
        Usuario guardado = input.getId() != null ? service.findById(input.getId()).orElse(null) : null;
        boolean soloPropio = exigirPermisoParaGuardar(input, guardado);
        ModelMapper m = new ModelMapper();
        Usuario e = m.map(input, Usuario.class);
        if (input.getUsuarioId() != null)
            e.setUsuario(service.findById(input.getUsuarioId()).orElse(null));
        if (input.getPersonaId() != null)
            e.setPersona(personaService.findById(input.getPersonaId()).orElse(null));
        if (input.getActivo() == null) {
            // caller no envió 'activo': preservar el valor actual (o true si es nuevo)
            e.setActivo(input.getId() != null
                    ? service.findById(input.getId()).map(Usuario::getActivo).orElse(true)
                    : true);
        }
        if (soloPropio) {
            // Sin EDITAR USUARIOS, cada uno solo cambia su clave: el resto queda como estaba.
            e.setNickname(guardado.getNickname());
            e.setActivo(guardado.getActivo());
            e.setPersona(guardado.getPersona());
            e.setUsuario(guardado.getUsuario());
            e.setCreadoEn(guardado.getCreadoEn());
        }
        e = service.save(e, Boolean.TRUE.equals(input.getRespetarClave()));
        return e;
    }

    /** Devuelve true si el que guarda edita su propio usuario sin EDITAR USUARIOS. */
    private boolean exigirPermisoParaGuardar(UsuarioInput input, Usuario guardado) {
        // El nickname ADMIN es superusuario por si solo: crearlo o tomarlo es solo de un administrador.
        boolean pasaASerAdmin = input.getNickname() != null && "ADMIN".equalsIgnoreCase(input.getNickname().trim())
                && (guardado == null || !"ADMIN".equalsIgnoreCase(guardado.getNickname()));
        if (pasaASerAdmin) seg.requireSuperusuario();
        if (input.getId() == null) {
            seg.requireAnyRole(EDITAR_USUARIOS, VER_FUNCIONARIOS);
            return false;
        }
        if (guardado == null) {
            seg.requireAnyRole(EDITAR_USUARIOS);
            return false;
        }
        Usuario yo = seg.requireUsuarioDeSesion();
        // Un bot con token de servicio no edita su propio usuario: podria fijarse una clave conocida y
        // sacar por /login un JWT que no vence y que revocar el token no corta (#579).
        if (yo.getId().equals(guardado.getId()) && com.franco.dev.security.TokenServicioFormato.sesionEsDeServicio()) {
            throw new GraphQLException("Un usuario de servicio no puede modificar su propio usuario ni su clave.");
        }
        if (esSuperusuario(guardado)) seg.requireSuperusuario();
        if (seg.hasAnyRole(EDITAR_USUARIOS)) return false;
        if (yo.getId().equals(guardado.getId())) return true;
        seg.requireAnyRole(EDITAR_USUARIOS);
        return false;
    }

    private boolean esSuperusuario(Usuario u) {
        return "ADMIN".equalsIgnoreCase(u.getNickname()) || service.tieneRol(u.getId(), "ADMIN");
    }

    public Boolean deleteUsuario(Long id) {
        Usuario u = service.findById(id).orElse(null);
        if (u != null && esSuperusuario(u)) seg.requireSuperusuario();
        if (u != null && esRecienCreadoSinRoles(u)) seg.requireAnyRole(EDITAR_USUARIOS, VER_FUNCIONARIOS);
        else seg.requireAnyRole(EDITAR_USUARIOS);
        Boolean ok = service.deleteById(id);
        return ok;
    }

    public Long countUsuario() {
        seg.requireAnyRole(VER_USUARIOS, EDITAR_USUARIOS);
        return service.count();
    }

    public Boolean verificarUsuario(String nickname) {
        seg.requireAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
        Boolean res = service.existsByNickname(nickname);
        return res;
    }

    private boolean esRecienCreadoSinRoles(Usuario u) {
        return u.getCreadoEn() != null
                && u.getCreadoEn().isAfter(LocalDateTime.now().minusMinutes(MINUTOS_ROLLBACK_WIZARD))
                && service.getRoles(u.getId()).isEmpty();
    }

    public Boolean saveUsuarioImage(Long id, String type, String image, List<Double> embedding, String embeddingGaleriaJson)
            throws IOException {
        if (!"perfil".equals(type) && !"auth".equals(type)) {
            throw new GraphQLException("Tipo de imagen no válido.");
        }
        // Marcar horario registra la cara de otro solo si todavía no tiene; reemplazarla es de RRHH.
        if (service.tieneGaleriaFacial(id)) {
            Usuario yo = seg.currentUsuario();
            if (yo == null || !yo.getId().equals(id)) seg.requireAnyRole(RRHH_GESTIONAR);
        }
        return service.saveUserImage(id, type, image, embedding, embeddingGaleriaJson);
    }

    /** Las fotos de un usuario: él mismo, RRHH o ADMIN; para los demás, ninguna (el avatar queda con iniciales). */
    public List<String> getUsuarioImages(Long id, String type) {
        if (!"perfil".equals(type) && !"auth".equals(type)) {
            throw new GraphQLException("Tipo de imagen no válido.");
        }
        if (!puedeVerFotos(id)) return java.util.Collections.emptyList();
        return service.getUserImages(id, type);
    }

    private boolean puedeVerFotos(Long usuarioId) {
        Usuario yo = seg.currentUsuario();
        if (yo != null && yo.getId().equals(usuarioId)) return true;
        return seg.hasAnyRole(RRHH_VER, RRHH_GESTIONAR);
    }

    public Integer isUserFaceAuth(Long id) {
        seg.requireAnyRole(VER_USUARIOS, EDITAR_USUARIOS);
        return service.isUserFaceAuth(id);
    }

    public Boolean deleteUserImage() {
        return false;
    }

    /**
     * Obtiene todos los usuarios activos del sistema
     * 
     * @return Lista de usuarios activos ordenados por nombre
     */
    public List<Usuario> usuariosActivos() {
        if (lecturasRestringidas) seg.requireAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
        return service.findAllActivos();
    }

    public UsuarioSimilitudResult usuarioPorEmbedding(List<Double> embedding, List<Integer> excludeIds) {
        if (lecturasRestringidas) seg.requireAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
        return buscarPorEmbedding(embedding, excludeIds);
    }

    /**
     * La búsqueda sin control de rol: la usa también `usuarioPorEmbeddingResumen`, abierta a cualquier sesión.
     * Cuentan todas las búsquedas; las similitudes van con dos decimales, como en `verificarRostro`.
     */
    UsuarioSimilitudResult buscarPorEmbedding(List<Double> embedding, List<Integer> excludeIds) {
        limiteVerificacion.exigirDisponible(LimiteIntentosVerificacionFacial.BUSCAR, null);
        UsuarioSimilitudResult r = service.findUsuarioByEmbedding(embedding, excludeIds);
        if (r == null) return null;
        return new UsuarioSimilitudResult(r.getUsuario(), dosDecimales(r.getSimilitud()),
                dosDecimales(r.getSimilitudSegundo()), dosDecimales(r.getMargen()));
    }

    private static Double dosDecimales(Double v) {
        return v == null ? null : Math.round(v * 100.0) / 100.0;
    }

    /** Cuentan las capturas que no se incorporan. */
    public IncorporarEmbeddingMarcacionResult incorporarEmbeddingMarcacion(Long usuarioId, List<Double> embedding, Double score) {
        limiteVerificacion.exigirDisponible(LimiteIntentosVerificacionFacial.INCORPORAR, usuarioId);
        IncorporarEmbeddingMarcacionResult r = service.incorporarEmbeddingMarcacion(usuarioId, embedding, score);
        if (r != null && r.getResultado() == ResultadoIncorporacionEmbedding.OK) {
            limiteVerificacion.devolver(LimiteIntentosVerificacionFacial.INCORPORAR, usuarioId);
        }
        return r;
    }

    /** Verifica frames de la cámara contra la galería del usuario en el servidor (marcar horario). */
    public VerificacionRostroResult verificarRostro(Long usuarioId, List<FrameFacialInput> frames) {
        limiteVerificacion.exigirDisponible(usuarioId);
        VerificacionRostroResult r = verificacionFacialService.verificar(usuarioId, frames);
        limiteVerificacion.registrar(usuarioId, r);
        return r;
    }

    /** Sí/no, sin datos. */
    public Boolean tieneRegistroFacial(Long usuarioId) {
        return verificacionFacialService.tieneRegistroFacial(usuarioId);
    }
}
