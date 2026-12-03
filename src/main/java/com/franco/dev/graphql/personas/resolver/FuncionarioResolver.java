package com.franco.dev.graphql.personas.resolver;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.RrhhAlcanceService;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import graphql.kickstart.tools.GraphQLResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

@Component
public class FuncionarioResolver implements GraphQLResolver<Funcionario> {

    @Autowired
    private FuncionarioService personaService;

    @Autowired
    private UsuarioService usuarioService;

    @Autowired
    private com.franco.dev.service.administrativo.HorarioService horarioService;

    @Autowired
    private RrhhSecurityService rrhhSecurityService;

    @Autowired
    private RrhhAlcanceService rrhhAlcanceService;


    public String nombrePersona(Funcionario e) {
        if(e.getPersona()!=null) return e.getPersona().getNombre();
        return "Sin nombre";
    }

    public String nombreCargo(Funcionario e) {
        if(e.getCargo()!=null) return e.getCargo().getNombre();
        return "Sin nombre";
    }

    public String nombreSupervisor(Funcionario e) {

        if(e.getSupervisadoPor()!=null) return e.getSupervisadoPor().getPersona().getNombre();
        return "Sin supervisor";
    }

    public String nombreSucursal(Funcionario e) {

        if(e.getSucursal()!=null) return e.getSucursal().getNombre();
        return "Sin sucursal";
    }

    public String nickname(Funcionario f){
        Usuario usuario = f.getPersona() != null ? usuarioService.findByPersonaId(f.getPersona().getId()) : null;
        return usuario != null ? usuario.getNickname().toUpperCase() : "";
    }

    /** Horario por dia de la semana, ej. "L-Mi Día 08:00-17:00 · J Madrugada 17:00-01:00" (#523). */
    public String horarioResumen(Funcionario f) {
        return horarioService.resumen(f);
    }


    /**
     * El sueldo solo para quien puede verlo (issue #177): el titular, cualquier rol RRHH o ADMIN, y RRHH SUCURSAL
     * para los funcionarios de sus sucursales (el mismo alcance con el que liquida). Los demas reciben null.
     * Guardar con null no lo borra: saveFuncionario conserva el sueldo de la base (protegerCamposDeRrhh).
     */
    public BigDecimal sueldo(Funcionario f) {
        if (f == null || f.getSueldo() == null) return null;
        return vistaSueldo().permite(f) ? f.getSueldo() : null;
    }

    /** Lo que habilita ver sueldos; una lista resuelve el campo por fila, asi que se calcula una vez por request. */
    private VistaSueldo vistaSueldo() {
        RequestAttributes req = RequestContextHolder.getRequestAttributes();
        String clave = VistaSueldo.class.getName();
        if (req != null) {
            try {
                Object v = req.getAttribute(clave, RequestAttributes.SCOPE_REQUEST);
                if (v instanceof VistaSueldo) return (VistaSueldo) v;
            } catch (IllegalStateException e) {
                req = null; // request ya terminado: sin cache
            }
        }
        VistaSueldo v = calcularVistaSueldo();
        if (req != null) req.setAttribute(clave, v, RequestAttributes.SCOPE_REQUEST);
        return v;
    }

    private VistaSueldo calcularVistaSueldo() {
        if (rrhhSecurityService.hasAnyRole(RrhhSecurityService.TODOS)) return VistaSueldo.TODO; // incluye ADMIN
        Usuario yo = rrhhSecurityService.currentUsuario();
        if (yo == null || Boolean.FALSE.equals(yo.getActivo())) return VistaSueldo.NADA;
        Long personaId = yo.getPersona() != null ? yo.getPersona().getId() : null;
        Set<Long> sucursales = rrhhSecurityService.hasAnyRole(RrhhSecurityService.SUCURSAL)
                ? new HashSet<>(rrhhAlcanceService.sucursales())
                : Collections.emptySet();
        return new VistaSueldo(false, personaId, sucursales);
    }

    private static final class VistaSueldo {
        static final VistaSueldo TODO = new VistaSueldo(true, null, Collections.emptySet());
        static final VistaSueldo NADA = new VistaSueldo(false, null, Collections.emptySet());

        private final boolean todo;
        private final Long personaPropia;
        private final Set<Long> sucursales;

        VistaSueldo(boolean todo, Long personaPropia, Set<Long> sucursales) {
            this.todo = todo;
            this.personaPropia = personaPropia;
            this.sucursales = sucursales;
        }

        boolean permite(Funcionario f) {
            if (todo) return true;
            if (personaPropia != null && f.getPersona() != null && personaPropia.equals(f.getPersona().getId())) {
                return true;
            }
            return f.getSucursal() != null && sucursales.contains(f.getSucursal().getId());
        }
    }
}
