package com.franco.dev.service.financiero;

import com.franco.dev.domain.activos.Inmueble;
import com.franco.dev.domain.activos.Mueble;
import com.franco.dev.domain.activos.Vehiculo;
import com.franco.dev.domain.activos.enums.TipoEnte;
import com.franco.dev.domain.equipos.Equipo;
import com.franco.dev.domain.equipos.EquipoFinanciero;
import com.franco.dev.domain.financiero.EnteCuota;
import com.franco.dev.domain.financiero.EnteFinanciero;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.service.activos.util.ActivoPagoNormalizer;
import com.franco.dev.service.financiero.dto.EnteFinancialSummaryDTO;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/**
 * El resumen financiero de un Ente (montos, cuotas, proveedor, vencimiento), armado con datos ya leidos.
 *
 * Sin acceso a la base: quien llama trae el Ente, su EnteFinanciero, el bien y las cuotas pendientes.
 * Lo usan {@link PreGastoService#getFinancialSummary} (un Ente, leido con los services de siempre) y la
 * vista de entes, que trae lo de todos los entes de una pagina en pocas consultas (issue #652). La logica
 * es la que estaba en PreGastoService.getFinancialSummary, sin cambios.
 */
public final class ResumenFinancieroEnte {

    private ResumenFinancieroEnte() {
    }

    /** Lo que hace falta para armar el resumen de un Ente. Los null son "no hay". */
    public static class Datos {
        public Long enteId;
        public TipoEnte tipoEnte;
        public Long referenciaId;
        public EnteFinanciero financiero;
        public Mueble mueble;
        public Inmueble inmueble;
        public Vehiculo vehiculo;
        public Equipo equipo;
        /** El de {@code EquipoService.resolverFinanciero(equipo)}. */
        public EquipoFinanciero equipoFinanciero;
        /** Las cuotas no pagadas del EnteFinanciero, por numero de cuota. */
        public List<EnteCuota> cuotasPendientes = Collections.emptyList();
        /** {@code ProveedorService.findByPersonaId}: se llama solo si hace falta. */
        public Function<Long, Proveedor> proveedorPorPersona = id -> null;
    }

    /**
     * Todo el resumen salvo el contexto del tipo de gasto y la fecha sugerida por dia de vencimiento: esos van
     * despues, en ese orden ({@link #completarFechaVencimiento}).
     */
    public static EnteFinancialSummaryDTO armar(Datos d) {
        EnteFinancialSummaryDTO dto = new EnteFinancialSummaryDTO();
        dto.setEnteId(d.enteId);
        if (d.financiero != null) {
            EnteFinanciero f = d.financiero;
            dto.setMontoTotal(f.getMontoTotal());
            dto.setMontoYaPagado(f.getMontoYaPagado());
            if (f.getMoneda() != null) {
                dto.setMonedaId(f.getMoneda().getId());
                dto.setMonedaSimbolo(f.getMoneda().getSimbolo());
            }
        }
        if (d.tipoEnte != null && d.referenciaId != null) {
            if (d.tipoEnte == TipoEnte.MUEBLE) {
                Mueble m = d.mueble;
                if (m != null) {
                    dto.setDescripcion(m.getDescripcion() != null ? m.getDescripcion() : m.getIdentificador());
                    if (m.getProveedor() != null) {
                        asignarProveedorDesdeEntidad(dto, m.getProveedor());
                    }
                    dto.setSituacionPago(m.getSituacionPago());

                    if (dto.getMontoTotal() == null)
                        dto.setMontoTotal(m.getMontoTotal());
                    if (dto.getMontoYaPagado() == null)
                        dto.setMontoYaPagado(m.getMontoYaPagado());
                    if (dto.getMonedaId() == null && m.getMoneda() != null) {
                        dto.setMonedaId(m.getMoneda().getId());
                        dto.setMonedaSimbolo(m.getMoneda().getSimbolo());
                    }

                    llenarDatosCuotas(dto, m.getCantidadCuotas(), m.getCantidadCuotasPagadas(), m.getDiaVencimiento());
                }
                dto.setTipoGastoSugeridoId("VARIABLE");
            } else if (d.tipoEnte == TipoEnte.INMUEBLE) {
                Inmueble i = d.inmueble;
                if (i != null) {
                    dto.setDescripcion(i.getNombreAsignado() != null ? i.getNombreAsignado() : i.getDireccion());
                    if (i.getProveedor() != null) {
                        asignarProveedorDesdeEntidad(dto, i.getProveedor());
                    } else if (i.getAlquilerProveedor() != null) {
                        asignarProveedorDesdePersona(dto, i.getAlquilerProveedor(), d.proveedorPorPersona);
                    }
                    dto.setSituacionPago(i.getSituacionPago());

                    if (dto.getMontoTotal() == null)
                        dto.setMontoTotal(i.getMontoTotal());
                    if (dto.getMontoYaPagado() == null)
                        dto.setMontoYaPagado(i.getMontoYaPagado());
                    if (dto.getMonedaId() == null && i.getMoneda() != null) {
                        dto.setMonedaId(i.getMoneda().getId());
                        dto.setMonedaSimbolo(i.getMoneda().getSimbolo());
                    }

                    llenarDatosCuotas(dto, i.getCantidadCuotas(), i.getCantidadCuotasPagadas(), i.getDiaVencimiento());
                }
                dto.setTipoGastoSugeridoId("CONTINUO");
            } else if (d.tipoEnte == TipoEnte.VEHICULO) {
                Vehiculo v = d.vehiculo;
                if (v != null) {
                    dto.setDescripcion(v.getChapa() != null ? "Chapa: " + v.getChapa()
                            : (v.getModelo() != null ? v.getModelo().getDescripcion() : "Vehículo #" + v.getId()));
                    if (v.getProveedor() != null) {
                        asignarProveedorDesdeEntidad(dto, v.getProveedor());
                    }
                    dto.setSituacionPago(v.getSituacionPago());

                    // Fallback para montos
                    if (dto.getMontoTotal() == null)
                        dto.setMontoTotal(v.getMontoTotal());
                    if (dto.getMontoYaPagado() == null)
                        dto.setMontoYaPagado(v.getMontoYaPagado());
                    if (dto.getMonedaId() == null && v.getMoneda() != null) {
                        dto.setMonedaId(v.getMoneda().getId());
                        dto.setMonedaSimbolo(v.getMoneda().getSimbolo());
                    }

                    llenarDatosCuotas(dto, v.getCantidadCuotas(), v.getCantidadCuotasPagadas(), v.getDiaVencimiento());
                }
                dto.setTipoGastoSugeridoId("VARIABLE");
            } else if (d.tipoEnte == TipoEnte.EQUIPO) {
                Equipo eq = d.equipo;
                if (eq != null) {
                    EquipoFinanciero fin = d.equipoFinanciero;
                    dto.setDescripcion(eq.getDescripcion() != null ? eq.getDescripcion() : eq.getIdentificador());
                    if (fin != null) {
                        if (fin.getProveedor() != null) {
                            asignarProveedorDesdeEntidad(dto, fin.getProveedor());
                        }
                        dto.setSituacionPago(fin.getSituacionPago());

                        if (dto.getMontoTotal() == null) {
                            dto.setMontoTotal(fin.getMontoTotal());
                        }
                        if (dto.getMontoYaPagado() == null) {
                            dto.setMontoYaPagado(fin.getMontoYaPagado());
                        }
                        if (dto.getMonedaId() == null && fin.getMoneda() != null) {
                            dto.setMonedaId(fin.getMoneda().getId());
                            dto.setMonedaSimbolo(fin.getMoneda().getSimbolo());
                        }

                        llenarDatosCuotas(dto, fin.getCantidadCuotas(), fin.getCantidadCuotasPagadas(), fin.getDiaVencimiento());
                    }
                }
                dto.setTipoGastoSugeridoId("VARIABLE");
            }
        }
        BigDecimal total = dto.getMontoTotal() != null ? dto.getMontoTotal() : BigDecimal.ZERO;
        BigDecimal pagado = dto.getMontoYaPagado() != null ? dto.getMontoYaPagado() : BigDecimal.ZERO;
        // Sin monto total el pendiente queda nulo: un cero afirmaria que no se debe nada.
        dto.setMontoPendiente(
                ActivoPagoNormalizer.montoPendienteInformable(dto.getMontoTotal(), dto.getMontoYaPagado()));
        ActivoPagoNormalizer.normalizarResumenSiPagadoCompleto(dto);

        if (total.compareTo(BigDecimal.ZERO) > 0) {
            dto.setPorcentajePagado(pagado.multiply(new BigDecimal(100))
                    .divide(total, 2, java.math.RoundingMode.HALF_UP).doubleValue());

            if (dto.getCuotasTotales() != null && dto.getCuotasTotales() > 0) {
                dto.setMontoSugerido(
                        total.divide(new BigDecimal(dto.getCuotasTotales()), 2, java.math.RoundingMode.HALF_UP));
            }
        }

        if (dto.getDescripcion() != null) {
            dto.setDescripcionSugerida("Pago - " + dto.getDescripcion());
        }

        if (d.financiero != null) {
            enriquecerConCuotaPendiente(dto, d.cuotasPendientes);
        }

        if (dto.getProveedorId() == null && d.financiero != null) {
            asignarProveedorDesdePersona(dto, d.financiero.getProveedor(), d.proveedorPorPersona);
        }
        return dto;
    }

    /** La fecha sugerida por dia de vencimiento, si nada la puso antes. Va despues del contexto del tipo de gasto. */
    public static void completarFechaVencimiento(EnteFinancialSummaryDTO dto) {
        if (dto.getFechaVencimientoSugerida() == null && dto.getDiaVencimiento() != null) {
            dto.setFechaVencimientoSugerida(calcularProximaFechaVencimiento(dto.getDiaVencimiento()));
        }
    }

    private static void enriquecerConCuotaPendiente(EnteFinancialSummaryDTO dto, List<EnteCuota> cuotasPendientes) {
        if (cuotasPendientes == null || cuotasPendientes.isEmpty()) {
            return;
        }
        EnteCuota siguiente = cuotasPendientes.get(0);
        if (siguiente.getMonto() != null) {
            dto.setMontoSugerido(siguiente.getMonto());
        }
        if (siguiente.getNumeroCuota() != null) {
            dto.setNumeroCuotaActual(siguiente.getNumeroCuota());
        }
        if (siguiente.getFechaVencimiento() != null) {
            dto.setFechaVencimientoSugerida(siguiente.getFechaVencimiento());
        }
        BigDecimal sumaPendiente = cuotasPendientes.stream()
                .map(c -> c.getMonto() != null ? c.getMonto() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sumaPendiente.compareTo(BigDecimal.ZERO) > 0) {
            dto.setMontoPendiente(sumaPendiente);
            dto.setCuotasFaltantes(cuotasPendientes.size());
        }
    }

    private static LocalDate calcularProximaFechaVencimiento(int diaVencimiento) {
        LocalDate hoy = LocalDate.now();
        int dia = Math.min(Math.max(diaVencimiento, 1), 31);
        LocalDate candidato = hoy.withDayOfMonth(Math.min(dia, hoy.lengthOfMonth()));
        if (!candidato.isAfter(hoy)) {
            LocalDate siguienteMes = hoy.plusMonths(1);
            candidato = siguienteMes.withDayOfMonth(Math.min(dia, siguienteMes.lengthOfMonth()));
        }
        return candidato;
    }

    private static void asignarProveedorDesdeEntidad(EnteFinancialSummaryDTO dto, Proveedor proveedor) {
        if (proveedor == null) {
            return;
        }
        dto.setProveedorId(proveedor.getId());
        if (proveedor.getPersona() != null && proveedor.getPersona().getNombre() != null) {
            dto.setProveedorNombre(proveedor.getPersona().getNombre());
        }
    }

    private static void asignarProveedorDesdePersona(EnteFinancialSummaryDTO dto, Persona persona,
            Function<Long, Proveedor> proveedorPorPersona) {
        if (persona == null) {
            return;
        }
        if (persona.getNombre() != null) {
            dto.setProveedorNombre(persona.getNombre());
        }
        Proveedor proveedor = proveedorPorPersona.apply(persona.getId());
        if (proveedor != null) {
            dto.setProveedorId(proveedor.getId());
        }
    }

    private static void llenarDatosCuotas(EnteFinancialSummaryDTO dto, Integer total, Integer pagadas, Integer diaVenc) {
        if (total != null)
            dto.setCuotasTotales(total);
        if (pagadas != null)
            dto.setCuotasPagadas(pagadas);
        if (total != null && pagadas != null)
            dto.setCuotasFaltantes(Math.max(total - pagadas, 0));
        if (diaVenc != null) {
            dto.setDiaVencimiento(diaVenc);
            calcularEstadoVencimiento(dto, diaVenc);
        }
    }

    private static void calcularEstadoVencimiento(EnteFinancialSummaryDTO dto, Integer diaVencimiento) {
        int diaActual = java.time.LocalDate.now().getDayOfMonth();
        int dias = diaVencimiento - diaActual;
        dto.setDiasParaVencer(dias);
        if (dias < 0) {
            dto.setEstadoCuota("VENCIDO");
        } else if (dias <= 10) {
            dto.setEstadoCuota("POR VENCER");
        } else {
            dto.setEstadoCuota("AL DIA");
        }
    }
}
