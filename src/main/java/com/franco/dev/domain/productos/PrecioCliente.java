package com.franco.dev.domain.productos;

import com.franco.dev.config.Identifiable;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Usuario;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.GenericGenerator;

import javax.persistence.*;
import java.time.LocalDateTime;

/**
 * Cliente habilitado para un {@link PrecioPorSucursal} reservado. Un precio sin filas activas es
 * para todos. Lo escribe solo el central; baja MAIN_TO_ALL y la filial valida al guardar la venta
 * (SPEC-PRECIO-RESERVADO-CLIENTE.md). Quitar = activo false, nunca DELETE.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "precio_cliente", schema = "productos")
public class PrecioCliente implements Identifiable<Long> {

    @Id
    @GenericGenerator(name = "assigned-identity", strategy = "com.franco.dev.config.AssignedIdentityGenerator")
    @GeneratedValue(generator = "assigned-identity", strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "precio_id", nullable = false)
    private PrecioPorSucursal precioPorSucursal;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "cliente_id", nullable = false)
    private Cliente cliente;

    @Column(name = "activo", nullable = false)
    private Boolean activo = true;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;

    /** Solo el nickname: el tipo Usuario completo trae password. */
    public String getUsuarioNickname() {
        return usuario != null ? usuario.getNickname() : null;
    }
}
