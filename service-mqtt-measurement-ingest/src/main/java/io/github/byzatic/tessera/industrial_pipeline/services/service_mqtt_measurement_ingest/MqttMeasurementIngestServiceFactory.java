package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import com.google.auto.service.AutoService;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricMapper;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricStorage;
import io.github.byzatic.tessera.service.api_engine.MCg3ServiceApiInterface;
import io.github.byzatic.tessera.service.service.ServiceFactoryInterface;
import io.github.byzatic.tessera.service.service.health.HealthFlagProxy;

import java.util.List;
import java.util.Map;

/** Wires the transport, versioned decoder, and Global Storage adapter. */
@AutoService(ServiceFactoryInterface.class)
public final class MqttMeasurementIngestServiceFactory implements ServiceFactoryInterface {
    private static final Map<String, MeasurementDecoder> DECODERS =
            Map.of(TomilinoMqttFormatV1Decoder.ID, new TomilinoMqttFormatV1Decoder(),
                    JsonFieldMeasurementDecoder.ID, new JsonFieldMeasurementDecoder());

    @Override
    public MqttMeasurementIngestService create(MCg3ServiceApiInterface api, HealthFlagProxy health) {
        MqttIngestSettings settings = MqttIngestSettings.load(api.getServiceConfigurationParameters());
        MeasurementDecoder decoder = DECODERS.get(settings.decoder());
        if (decoder == null) {
            throw new IllegalArgumentException("Unsupported MQTT measurement decoder: " + settings.decoder());
        }
        var storage = new TesseraMetricStorage(api.getStorageApi(), new TesseraMetricMapper());
        return new MqttMeasurementIngestService(api, health, new MqttSubscription(settings),
                new MeasurementIngest(settings, decoder, storage));
    }

    static List<String> decoderIds() {
        return DECODERS.keySet().stream().sorted().toList();
    }
}
