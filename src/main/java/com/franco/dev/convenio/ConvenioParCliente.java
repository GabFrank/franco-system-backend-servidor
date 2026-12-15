package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Llama al /graphql de una empresa par con la clave técnica que ella emitió para nosotros (#746).
 * RestTemplate propio con timeouts cortos (2 s conexión, 5 s lectura), como #632. Solo https (la URL se valida
 * al guardar la empresa y otra vez acá).
 */
@Component
public class ConvenioParCliente {

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final ConvenioConfig config;

    @org.springframework.beans.factory.annotation.Autowired
    public ConvenioParCliente(ObjectMapper objectMapper, ConvenioConfig config) {
        this(restTemplateCorto(), objectMapper, config);
    }

    ConvenioParCliente(RestTemplate restTemplate, ObjectMapper objectMapper, ConvenioConfig config) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.config = config;
    }

    private static RestTemplate restTemplateCorto() {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(2_000);
        f.setReadTimeout(5_000);
        return new RestTemplate(f);
    }

    /** Ejecuta una operación GraphQL en la empresa par y devuelve {@code data}. Lanza si falla o trae errores. */
    public JsonNode ejecutar(Long empresaParId, String urlApi, String query, Map<String, Object> variables) {
        String token = config.tokenSaliente(empresaParId);
        if (token == null) throw new IllegalStateException("Falta la clave para la empresa par " + empresaParId
                + " (CONVENIO_PAR_" + empresaParId + "_TOKEN)");
        String url = EmpresaParService.validarUrl(urlApi) + "/graphql";
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("X-Convenio-Token", token);
        Map<String, Object> cuerpo = new LinkedHashMap<>();
        cuerpo.put("query", query);
        cuerpo.put("variables", variables);
        String respuesta = restTemplate.postForObject(url, new HttpEntity<>(cuerpo, h), String.class);
        try {
            JsonNode n = objectMapper.readTree(respuesta);
            if (n.hasNonNull("errors") && n.get("errors").size() > 0) {
                throw new IllegalStateException("La empresa par respondió con error: " + n.get("errors").get(0).path("message").asText());
            }
            return n.path("data");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Respuesta inválida de la empresa par", e);
        }
    }
}
