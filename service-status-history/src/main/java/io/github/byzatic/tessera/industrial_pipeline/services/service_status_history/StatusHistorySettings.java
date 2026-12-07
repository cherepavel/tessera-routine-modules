package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import io.github.byzatic.tessera.service.configuration.ServiceConfigurationParameter;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

record StatusHistorySettings(
        String projectId,
        String storageId,
        Map<String, String> equipmentByDataId,
        long pollIntervalMillis,
        URI observationsUri,
        Duration requestTimeout,
        ZoneOffset observedAtOffset
) {
    static StatusHistorySettings load(List<ServiceConfigurationParameter> configuration) {
        Map<String, String> parameters = new HashMap<>();
        for (ServiceConfigurationParameter parameter : configuration) {
            parameters.put(parameter.getParameterKey(), parameter.getParameterValue());
        }
        return new StatusHistorySettings(
                required(parameters, "projectId"),
                required(parameters, "storageId"),
                equipmentMapping(required(parameters, "equipmentByDataId")),
                positiveMillis(parameters, "pollIntervalMillis"),
                observationsUri(required(parameters, "connectorBaseUrl")),
                Duration.ofMillis(positiveMillis(parameters, "requestTimeoutMillis")),
                ZoneOffset.of(required(parameters, "observedAtOffset"))
        );
    }

    private static String required(Map<String, String> parameters, String name) {
        String value = parameters.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Required service parameter: " + name);
        }
        return value;
    }

    private static long positiveMillis(Map<String, String> parameters, String name) {
        String value = required(parameters, name);
        try {
            long millis = Long.parseLong(value);
            if (millis > 0) {
                return millis;
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a positive integer", e);
        }
        throw new IllegalArgumentException(name + " must be a positive integer");
    }

    private static URI observationsUri(String value) {
        URI base = URI.create(value);
        if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                || base.getHost() == null || base.getPort() > 65535 || base.getUserInfo() != null
                || base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("connectorBaseUrl must be an HTTP(S) base URL");
        }
        String baseUrl = base.toASCIIString();
        return URI.create(baseUrl + (baseUrl.endsWith("/") ? "" : "/") + "status-observations");
    }

    private static Map<String, String> equipmentMapping(String value) {
        Map<String, String> mapping = new LinkedHashMap<>();
        try (JsonReader reader = new JsonReader(new StringReader(value))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String dataId = reader.nextName();
                if (dataId.isBlank() || reader.peek() != JsonToken.STRING) {
                    throw new IllegalArgumentException("equipmentByDataId requires nonblank string IDs");
                }
                String equipmentId = reader.nextString();
                if (equipmentId.isBlank()) {
                    throw new IllegalArgumentException("equipmentByDataId requires nonblank string IDs");
                }
                if (mapping.putIfAbsent(dataId, equipmentId) != null) {
                    throw new IllegalArgumentException("Duplicate dataId in equipmentByDataId: " + dataId);
                }
            }
            reader.endObject();
            if (mapping.isEmpty() || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("equipmentByDataId must be a nonempty JSON object");
            }
        } catch (IOException | IllegalStateException e) {
            throw new IllegalArgumentException("equipmentByDataId must be a JSON object", e);
        }
        return Collections.unmodifiableMap(mapping);
    }
}
