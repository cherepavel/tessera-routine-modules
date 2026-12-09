package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.exception.RoutineExecutionException;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.model.StorageLocation;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.repository.MetricStorage;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.model.MetricSample;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/** Writes decoded measurements to the configured output in publication order. */
final class MeasurementIngest {
    private static final Logger LOGGER = LoggerFactory.getLogger(MeasurementIngest.class);

    private final MqttIngestSettings settings;
    private final MeasurementDecoder decoder;
    private final MetricStorage storage;

    MeasurementIngest(MqttIngestSettings settings, MeasurementDecoder decoder, MetricStorage storage) {
        this.settings = settings;
        this.decoder = decoder;
        this.storage = storage;
    }

    void accept(byte[] payload, Instant receivedAt) {
        List<MeasurementDecoder.Measurement> measurements;
        try {
            measurements = decoder.decode(payload);
        } catch (IOException e) {
            LOGGER.warn("Invalid MQTT measurement publication on topic {} for decoder {}",
                    settings.topic(), settings.decoder());
            return;
        }
        for (MeasurementDecoder.Measurement measurement : measurements) {
            String dataId = settings.dataIdsByParameter().get(measurement.parameterId());
            if (dataId != null) {
                save(dataId, measurement, receivedAt);
            }
        }
    }

    private void save(String dataId, MeasurementDecoder.Measurement measurement, Instant receivedAt) {
        MetricSample sample = new MetricSample(dataId, measurement.value().toString(),
                measurement.measuredAt().orElse(receivedAt), List.of());
        try {
            storage.save(StorageLocation.global(settings.storageId(), dataId), sample);
        } catch (RoutineExecutionException e) {
            LOGGER.warn("Failed to store MQTT measurement in storageId={} dataId={}",
                    settings.storageId(), dataId, e);
        }
    }
}
