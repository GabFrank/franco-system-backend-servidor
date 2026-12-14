package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Recepción idempotente de lo que manda una empresa par (#746): el uuid del envío se registra en la misma
 * transacción que su efecto; un reenvío con el mismo uuid responde DUPLICADO y no hace nada. En F1 el único tipo
 * es PING (prueba punta a punta de la bandeja); F2–F4 agregan los de negocio.
 */
@Service
public class ConvenioRecepcionService {

    public static final String OK = "OK";
    public static final String DUPLICADO = "DUPLICADO";

    private final JdbcTemplate jdbc;
    private final DeudaEmpresaService deudas;
    private final DeudaMovimientoService movimientos;
    private final CompensacionService compensaciones;
    private final ObjectMapper objectMapper;
    private final ConvenioFuncionarioReceptor funcionarios;
    private final VentaRedService ventas;
    private final CierrePeriodoService cierres;

    public ConvenioRecepcionService(JdbcTemplate jdbc, DeudaEmpresaService deudas, DeudaMovimientoService movimientos,
                                    CompensacionService compensaciones, ObjectMapper objectMapper,
                                    ConvenioFuncionarioReceptor funcionarios, VentaRedService ventas,
                                    CierrePeriodoService cierres) {
        this.ventas = ventas;
        this.funcionarios = funcionarios;
        this.cierres = cierres;
        this.jdbc = jdbc;
        this.deudas = deudas;
        this.movimientos = movimientos;
        this.compensaciones = compensaciones;
        this.objectMapper = objectMapper;
    }

    public String recibir(Long empresaParId, UUID uuid, String tipo) {
        return recibir(empresaParId, uuid, tipo, null);
    }

    /**
     * Registra el envío y aplica su efecto en la misma transacción. Si el efecto falla, no queda registrado y la
     * empresa par reintenta; con {@link ConvenioErrorPermanente} la par deja de reintentar.
     */
    @Transactional
    public String recibir(Long empresaParId, UUID uuid, String tipo, String payload) {
        if (!"PING".equals(tipo) && !DeudaEmpresaService.TIPOS_MENSAJE.contains(tipo)
                && !DeudaMovimientoService.TIPOS_MENSAJE.contains(tipo) && !CompensacionService.TIPOS_MENSAJE.contains(tipo)
                && !ConvenioFuncionarioReceptor.TIPOS_MENSAJE.contains(tipo) && !VentaRedService.TIPOS_MENSAJE.contains(tipo)
                && !CierrePeriodoService.TIPOS_MENSAJE.contains(tipo))
            throw new ConvenioErrorPermanente("Tipo de envío no soportado: " + tipo);
        int n = jdbc.update("insert into convenio.recibido (uuid, empresa_par_id, tipo) values (?,?,?) on conflict (uuid) do nothing",
                uuid, empresaParId, tipo);
        if (n == 0) return DUPLICADO;
        if (!"PING".equals(tipo)) {
            JsonNode p;
            try {
                p = objectMapper.readTree(payload == null ? "{}" : payload);
            } catch (java.io.IOException e) {
                throw new ConvenioErrorPermanente("Payload inválido");
            }
            if (DeudaMovimientoService.TIPOS_MENSAJE.contains(tipo)) movimientos.recibir(empresaParId, uuid, tipo, p);
            else if (CompensacionService.TIPOS_MENSAJE.contains(tipo)) compensaciones.recibir(empresaParId, uuid, tipo, p);
            else if (ConvenioFuncionarioReceptor.TIPOS_MENSAJE.contains(tipo)) funcionarios.recibir(empresaParId, tipo, p);
            else if (VentaRedService.TIPOS_MENSAJE.contains(tipo)) ventas.recibir(empresaParId, uuid, tipo, p);
            else if (CierrePeriodoService.TIPOS_MENSAJE.contains(tipo)) cierres.recibir(empresaParId, uuid, tipo, p);
            else deudas.recibir(empresaParId, uuid, tipo, p);
        }
        return OK;
    }
}
