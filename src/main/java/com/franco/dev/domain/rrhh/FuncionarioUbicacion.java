package com.franco.dev.domain.rrhh;

import com.franco.dev.config.Identifiable;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Usuario;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.GenericGenerator;

import javax.persistence.*;
import java.time.LocalDateTime;

/**
 * Domicilio del funcionario (#794): enlace de Google Maps armado con las coordenadas del GPS o de un punto marcado en un
 * mapa (`origen`). Vive en {@code rrhh} y no en la persona porque esa tabla
 * se replica a todas las filiales.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "funcionario_ubicacion", schema = "rrhh")
public class FuncionarioUbicacion implements Identifiable<Long> {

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

    private String url;

    /** GPS o MAPA. */
    private String origen;

    @Column(name = "precision_m")
    private Double precisionM;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id", nullable = true)
    private Usuario usuario;

    @Column(name = "actualizado_en")
    private LocalDateTime actualizadoEn;
}
