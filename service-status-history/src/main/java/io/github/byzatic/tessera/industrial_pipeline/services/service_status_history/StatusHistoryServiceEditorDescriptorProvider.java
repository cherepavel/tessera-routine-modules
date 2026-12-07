package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.auto.service.AutoService;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceEditorDescriptor;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceEditorDescriptorProvider;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceParameterDescriptor;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceParameterType;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceStorageRole;

import java.util.List;

/** Exposes the status history service settings to the DFE project editor. */
@AutoService(ServiceEditorDescriptorProvider.class)
public final class StatusHistoryServiceEditorDescriptorProvider implements ServiceEditorDescriptorProvider {
    @Override
    public ServiceEditorDescriptor getDescriptor() {
        return ServiceEditorDescriptor.newBuilder()
                .serviceId(StatusHistoryService.class.getSimpleName())
                .displayName("Status History")
                .description("Sends equipment status observations from Global Storage to a history connector.")
                .parameters(List.of(
                        parameter("projectId", "Project ID", "Project identifier sent to the connector.",
                                ServiceParameterType.STRING, "", ServiceStorageRole.NONE),
                        parameter("storageId", "Input storage", "Global Storage containing the calculated statuses.",
                                ServiceParameterType.STRING, "", ServiceStorageRole.INPUT),
                        parameter("equipmentByDataId", "Equipment mapping", "JSON object mapping dataId to equipmentId.",
                                ServiceParameterType.STRING, "", ServiceStorageRole.NONE),
                        parameter("pollIntervalMillis", "Polling interval, ms", "Delay between polling cycles.",
                                ServiceParameterType.LONG, "1000", ServiceStorageRole.NONE),
                        parameter("connectorBaseUrl", "Connector base URL", "Base URL of the history connector.",
                                ServiceParameterType.STRING, "", ServiceStorageRole.NONE),
                        parameter("requestTimeoutMillis", "Request timeout, ms", "Timeout for each HTTP request.",
                                ServiceParameterType.LONG, "3000", ServiceStorageRole.NONE),
                        parameter("observedAtOffset", "Time offset", "UTC offset applied to the calculation time.",
                                ServiceParameterType.STRING, "Z", ServiceStorageRole.NONE)
                ))
                .build();
    }

    private static ServiceParameterDescriptor parameter(String id, String name, String description,
                                                        ServiceParameterType type, String defaultValue,
                                                        ServiceStorageRole storageRole) {
        return ServiceParameterDescriptor.newBuilder()
                .parameterId(id)
                .displayName(name)
                .description(description)
                .type(type)
                .defaultValue(defaultValue)
                .storageRole(storageRole)
                .build();
    }
}
