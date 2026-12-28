package com.franco.dev.domain.configuracion;

import com.franco.dev.domain.empresarial.Cargo;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import javax.persistence.*;
import java.io.Serializable;
import java.util.Date;

/**
 * Un aviso que recibe quien tenga este cargo en su legajo y, si {@code role}
 * no es nulo, ademas ese rol.
 *
 * <p>
 * Un tipo con al menos una fila sale solo a esa gente (los roles viejos dejan
 * de contar) y se envia aunque este suspendido. Ver
 * {@code NotificacionCargoService}.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "notificacion_cargo", schema = "configuraciones")
public class NotificacionCargo implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "cargo_id", nullable = false)
    private Cargo cargo;

    @Column(name = "tipo_notificacion", nullable = false)
    private String tipoNotificacion;

    /** Nulo = cualquier rol: le llega a todos los que tengan el cargo. */
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "role_id")
    private Role role;

    @CreationTimestamp
    @Column(name = "creado_en")
    private Date creadoEn;

    /** Quien la configuro. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;
}
