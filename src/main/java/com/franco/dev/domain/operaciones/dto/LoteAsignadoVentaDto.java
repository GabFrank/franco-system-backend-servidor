package com.franco.dev.domain.operaciones.dto;

import com.franco.dev.domain.operaciones.enums.OrigenAsignacionLote;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Un lote asignado en una venta, con el cajero y quién decidió el lote (#798). */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class LoteAsignadoVentaDto {
    private Long id;
    private Long sucursalId;
    private String sucursalNombre;
    private LocalDateTime fecha;
    private Long usuarioId;
    private String usuarioNombre;
    private Long ventaId;
    private Long ventaItemId;
    private Long productoId;
    private String productoDescripcion;
    private Long loteId;
    private String numeroLote;
    /** Unidades, en positivo. */
    private Double cantidad;
    private OrigenAsignacionLote origenAsignacion;
    private Boolean anulado;
}
