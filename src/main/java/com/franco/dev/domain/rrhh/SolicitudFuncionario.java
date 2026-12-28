package com.franco.dev.domain.rrhh;

import com.franco.dev.config.Identifiable;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioEstado;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioTipo;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.GenericGenerator;

import javax.persistence.*;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Lo que el funcionario pide desde la app y no es vale ni vacacion (#794). Aprobarlo no cambia nada mas. */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "solicitud_funcionario", schema = "rrhh")
public class SolicitudFuncionario implements Identifiable<Long> {

    private static final long serialVersionUID = 1L;

    @Id
    @GenericGenerator(
            name = "assigned-identity",
            strategy = "com.franco.dev.config.AssignedIdentityGenerator"
    )
    @GeneratedValue(
            generator = "assigned-identity",
            strategy = GenerationType.IDENTITY
    )
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "funcionario_id", nullable = false)
    private Funcionario funcionario;

    @Enumerated(EnumType.STRING)
    private SolicitudFuncionarioTipo tipo;

    private String detalle;

    @Column(name = "fecha_desde")
    private LocalDate fechaDesde;

    @Column(name = "fecha_hasta")
    private LocalDate fechaHasta;

    @Enumerated(EnumType.STRING)
    private SolicitudFuncionarioEstado estado;

    private String respuesta;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resuelto_por_id", nullable = true)
    private Usuario resueltoPor;

    @Column(name = "resuelto_en")
    private LocalDateTime resueltoEn;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;

    /** Para mostrar quien respondio: solo el nickname. */
    public String getResueltoPorNombre() {
        return resueltoPor != null ? resueltoPor.getNickname() : null;
    }
}
