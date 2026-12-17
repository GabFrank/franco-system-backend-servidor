package com.franco.dev.domain.financiero;

import com.franco.dev.domain.personas.Usuario;
import lombok.Data;

import javax.persistence.*;
import java.io.Serializable;
import java.time.LocalDateTime;

/** Un dato que se cambió al editar un cheque (issue #786): una fila por campo, con el valor de antes y el nuevo. */
@Data
@Entity
@Table(name = "cheque_edicion", schema = "financiero")
public class ChequeEdicion implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String NUMERO = "NUMERO";
    public static final String MONTO = "MONTO";
    public static final String BENEFICIARIO = "BENEFICIARIO";
    public static final String PROVEEDOR = "PROVEEDOR";
    public static final String CONCEPTO = "CONCEPTO";
    public static final String FECHA_EMISION = "FECHA_EMISION";
    public static final String FECHA_PAGO = "FECHA_PAGO";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cheque_id", nullable = false)
    private Cheque cheque;

    @Column(name = "campo", length = 30, nullable = false)
    private String campo;

    @Column(name = "valor_anterior")
    private String valorAnterior;

    @Column(name = "valor_nuevo")
    private String valorNuevo;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;

    @Column(name = "creado_en", insertable = false, updatable = false)
    private LocalDateTime creadoEn;
}
