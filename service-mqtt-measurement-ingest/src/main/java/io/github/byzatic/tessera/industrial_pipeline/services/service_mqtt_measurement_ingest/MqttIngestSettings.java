package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import io.github.byzatic.tessera.service.configuration.ServiceConfigurationParameter;
import org.eclipse.paho.client.mqttv3.MqttTopic;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

record MqttIngestSettings(
        String brokerUri,
        String topic,
        String username,
        String passwordEnv,
        String decoder,
        String storageId,
        Map<String, String> dataIdsByParameter
) {
    static MqttIngestSettings load(List<ServiceConfigurationParameter> configuration) {
        Map<String, String> parameters = new HashMap<>();
        for (ServiceConfigurationParameter parameter : configuration) {
            String key = parameter.getParameterKey();
            if (parameters.containsKey(key)) {
                throw new IllegalArgumentException("Duplicate service parameter: " + key);
            }
            parameters.put(key, parameter.getParameterValue());
        }
        String topic = required(parameters, "topic");
        MqttTopic.validate(topic, false);
        if (topic.indexOf(0) >= 0) {
            throw new IllegalArgumentException("MQTT topic must not contain a null character");
        }
        String username = optional(parameters, "username");
        String passwordEnv = optional(parameters, "passwordEnv");
        if (passwordEnv != null && username == null) {
            throw new IllegalArgumentException("MQTT username is required when passwordEnv is set");
        }
        return new MqttIngestSettings(
                brokerUri(required(parameters, "brokerUri")),
                topic,
                username,
                passwordEnv,
                required(parameters, "decoder"),
                required(parameters, "storageId"),
                parseMapping(required(parameters, "dataIdsByParameter"))
        );
    }

    private static String brokerUri(String value) {
        URI uri = URI.create(value);
        if (!("tcp".equals(uri.getScheme()) || "ssl".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getPort() == 0 || uri.getPort() > 65535
                || uri.getRawUserInfo() != null || !uri.getRawPath().isEmpty()
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("brokerUri must be a tcp:// or ssl:// broker address");
        }
        return uri.toASCIIString();
    }

    private static String required(Map<String, String> parameters, String name) {
        String value = optional(parameters, name);
        if (value == null) {
            throw new IllegalArgumentException("Required service parameter: " + name);
        }
        return value;
    }

    private static String optional(Map<String, String> parameters, String name) {
        String value = parameters.get(name);
        return value == null || value.isBlank() ? null : value;
    }

    private static Map<String, String> parseMapping(String value) {
        Map<String, String> mapping = new HashMap<>();
        Set<String> dataIds = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(value))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String parameter = reader.nextName();
                if (parameter.isBlank() || reader.peek() != JsonToken.STRING) {
                    throw new IllegalArgumentException("dataIdsByParameter requires nonblank string IDs");
                }
                String dataId = reader.nextString();
                if (dataId.isBlank()) {
                    throw new IllegalArgumentException("dataIdsByParameter requires nonblank string IDs");
                }
                if (mapping.putIfAbsent(parameter, dataId) != null) {
                    throw new IllegalArgumentException("Duplicate source parameter in dataIdsByParameter: " + parameter);
                }
                if (!dataIds.add(dataId)) {
                    throw new IllegalArgumentException("Duplicate dataId in dataIdsByParameter: " + dataId);
                }
            }
            reader.endObject();
            if (mapping.isEmpty() || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("dataIdsByParameter must be a nonempty JSON object");
            }
            return Map.copyOf(mapping);
        } catch (IOException | IllegalStateException e) {
            throw new IllegalArgumentException("dataIdsByParameter must be a JSON object", e);
        }
    }
}
