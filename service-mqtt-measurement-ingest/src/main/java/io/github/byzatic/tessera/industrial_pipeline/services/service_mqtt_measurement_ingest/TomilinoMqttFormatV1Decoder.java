package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Decodes the Tomilino topic model. Top-level JSON keys identify groups, and
 * their numeric fields are measurements. Group and field names come from the payload.
 */
final class TomilinoMqttFormatV1Decoder implements MeasurementDecoder {
    static final String ID = "tomilino-mqtt-format@1";

    @Override
    public List<Measurement> decode(byte[] payload) throws IOException {
        List<Measurement> measurements = new ArrayList<>();
        Set<String> groups = new HashSet<>();
        try (JsonReader reader = new JsonReader(new InputStreamReader(
                new ByteArrayInputStream(payload), StandardCharsets.UTF_8.newDecoder()))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String group = uniqueName(reader, groups);
                if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                    readGroup(reader, group, measurements);
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Unexpected content after the measurement object");
            }
            return List.copyOf(measurements);
        } catch (IllegalStateException e) {
            throw new IOException("Expected a JSON object with measurement groups", e);
        }
    }

    private static void readGroup(JsonReader reader, String group, List<Measurement> measurements)
            throws IOException {
        String groupId = group.replace("%", "%25").replace(".", "%2E");
        Set<String> fields = new HashSet<>();
        reader.beginObject();
        while (reader.hasNext()) {
            String field = uniqueName(reader, fields);
            if (reader.peek() == JsonToken.NUMBER) {
                String value = reader.nextString();
                try {
                    measurements.add(new Measurement(groupId + "." + field, new BigDecimal(value), Optional.empty()));
                } catch (NumberFormatException ignored) {
                    // A numeric token outside the decimal representation range leaves that field unchanged.
                }
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
    }

    private static String uniqueName(JsonReader reader, Set<String> names) throws IOException {
        String name = reader.nextName();
        if (!names.add(name)) {
            throw new IOException("Duplicate field in measurement object");
        }
        return name;
    }
}
