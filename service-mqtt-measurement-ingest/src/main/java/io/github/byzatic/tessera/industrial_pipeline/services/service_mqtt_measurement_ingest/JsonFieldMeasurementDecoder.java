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

/** Flattens numeric JSON object fields to RFC 6901 paths. */
final class JsonFieldMeasurementDecoder implements MeasurementDecoder {
    static final String ID = "json-fields@1";

    @Override
    public List<Measurement> decode(byte[] payload) throws IOException {
        List<Measurement> measurements = new ArrayList<>();
        try (JsonReader reader = new JsonReader(new InputStreamReader(
                new ByteArrayInputStream(payload), StandardCharsets.UTF_8.newDecoder()))) {
            reader.setStrictness(Strictness.STRICT);
            readObject(reader, "", measurements);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Unexpected content after the measurement object");
            }
            return List.copyOf(measurements);
        } catch (IllegalStateException e) {
            throw new IOException("Expected a JSON object with measurements", e);
        }
    }

    private static void readObject(JsonReader reader, String parent, List<Measurement> measurements)
            throws IOException {
        Set<String> names = new HashSet<>();
        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (!names.add(name)) throw new IOException("Duplicate field in measurement object");
            String path = parent + "/" + name.replace("~", "~0").replace("/", "~1");
            switch (reader.peek()) {
                case BEGIN_OBJECT -> readObject(reader, path, measurements);
                case NUMBER -> {
                    try {
                        measurements.add(new Measurement(path, new BigDecimal(reader.nextString()), Optional.empty()));
                    } catch (NumberFormatException ignored) {
                        // Leave the previous value for numeric tokens outside the decimal representation range.
                    }
                }
                default -> reader.skipValue();
            }
        }
        reader.endObject();
    }
}
