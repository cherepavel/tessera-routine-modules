package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import com.google.auto.service.AutoService;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceEditorDescriptor;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceEditorDescriptorProvider;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceParameterDescriptor;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceParameterType;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceStorageRole;

import java.util.List;

/** Exposes the MQTT ingest service settings to Configurator. */
@AutoService(ServiceEditorDescriptorProvider.class)
public final class MqttMeasurementIngestServiceEditorDescriptorProvider implements ServiceEditorDescriptorProvider {
    @Override
    public ServiceEditorDescriptor getDescriptor() {
        return ServiceEditorDescriptor.newBuilder()
                .serviceId(MqttMeasurementIngestService.class.getSimpleName())
                .displayName("Сбор измерений из MQTT")
                .description("Writes the latest valid MQTT measurements to Global Storage.")
                .parameters(List.of(
                        parameter("brokerUri", "MQTT broker URI", "Broker address (tcp:// or ssl://).", "").build(),
                        parameter("topic", "MQTT topic", "Exact topic name.", "DATA_PREPARED_TOPIC").build(),
                        parameter("username", "MQTT username", "Optional user name for broker authentication.", "").build(),
                        parameter("password", "Пароль MQTT", "Password for broker authentication.", "").build(),
                        parameter("passwordEnv", "MQTT password variable",
                                "Legacy environment variable used when no password is supplied.", "").build(),
                        parameter("decoder", "Measurement decoder", "Decoder ID with the wire format version.",
                                JsonFieldMeasurementDecoder.ID)
                                .type(ServiceParameterType.SELECT)
                                .selectOptions(MqttMeasurementIngestServiceFactory.decoderIds())
                                .build(),
                        parameter("storageId", "Output storage", "Global Storage receiving measurements.", "")
                                .storageRole(ServiceStorageRole.OUTPUT)
                                .build(),
                        parameter("parameters", "Selected measurements",
                                "Source IDs used by the legacy Tomilino decoder.",
                                "").build(),
                        parameter("mappings", "Measurement mappings",
                                "JSON object mapping JSON Pointers to dataIds for json-fields@1.",
                                "").build()
                ))
                .build();
    }

    private static ServiceParameterDescriptor.Builder parameter(String id, String name, String description,
                                                                  String defaultValue) {
        return ServiceParameterDescriptor.newBuilder()
                .parameterId(id)
                .displayName(name)
                .description(description)
                .type(ServiceParameterType.STRING)
                .defaultValue(defaultValue);
    }
}
