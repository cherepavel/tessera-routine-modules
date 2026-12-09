package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/** An empty selection accepts every decoded parameter. */
record MeasurementSelection(Set<String> parameters) {
    private static final Pattern READABLE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]*\\.[A-Za-z0-9_-]+");

    MeasurementSelection {
        parameters = Set.copyOf(parameters);
    }

    static MeasurementSelection parse(String value) {
        if (value == null || value.isBlank()) {
            return new MeasurementSelection(Set.of());
        }
        Set<String> selection = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(value))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginArray();
            while (reader.hasNext()) {
                if (reader.peek() != JsonToken.STRING) {
                    throw new IllegalArgumentException("parameters requires nonblank string IDs");
                }
                String parameterId = reader.nextString();
                if (parameterId.isBlank()) {
                    throw new IllegalArgumentException("parameters requires nonblank string IDs");
                }
                if (!selection.add(parameterId)) {
                    throw new IllegalArgumentException("Duplicate source parameter in parameters: " + parameterId);
                }
            }
            reader.endArray();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("Unexpected content after parameters");
            }
            return new MeasurementSelection(selection);
        } catch (IOException | IllegalStateException e) {
            throw new IllegalArgumentException("parameters must be a JSON array of source IDs", e);
        }
    }

    String dataId(String parameterId) {
        if (parameters.isEmpty() || parameters.contains(parameterId)) {
            return defaultDataId(parameterId);
        }
        return null;
    }

    private static String defaultDataId(String parameterId) {
        if (READABLE_ID.matcher(parameterId).matches()) {
            return parameterId.replace('.', '_');
        }
        // Readable IDs always contain an underscore. Encoded IDs use only a prefix and hex digits.
        StringBuilder encoded = new StringBuilder("mqtt-");
        for (int i = 0; i < parameterId.length(); i++) {
            encoded.append(HexFormat.of().toHexDigits(parameterId.charAt(i)));
        }
        return encoded.toString();
    }
}
