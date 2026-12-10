package com.franco.dev.domain.personas;

import com.franco.dev.config.Identifiable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.GenericGenerator;

import javax.persistence.*;
import java.time.LocalDateTime;

/** Pertenencia de un cliente a un grupo de convenio (#735); un solo principal por cliente. MAIN_TO_ALL. */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "cliente_grupo_convenio", schema = "personas")
public class ClienteGrupoConvenio implements Identifiable<Long> {

    @Id
    @GenericGenerator(name = "assigned-identity", strategy = "com.franco.dev.config.AssignedIdentityGenerator")
    @GeneratedValue(generator = "assigned-identity", strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cliente_id", nullable = false)
    private Long clienteId;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "grupo_convenio_id", nullable = false)
    private GrupoConvenio grupoConvenio;

    @Column(nullable = false)
    private Boolean principal = false;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;
}
