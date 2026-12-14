package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Decodes one publication into valid measurements. An invalid document produces no measurements. */
interface MeasurementDecoder {
    List<Measurement> decode(byte[] payload) throws IOException;

    record Measurement(String parameterId, BigDecimal value, Optional<Instant> measuredAt) {
    }
}
