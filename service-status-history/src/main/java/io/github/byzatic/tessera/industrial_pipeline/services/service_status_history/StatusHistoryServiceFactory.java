package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.auto.service.AutoService;
import io.github.byzatic.tessera.service.api_engine.MCg3ServiceApiInterface;
import io.github.byzatic.tessera.service.service.ServiceFactoryInterface;
import io.github.byzatic.tessera.service.service.health.HealthFlagProxy;

/** Creates the status history service from the DFE service configuration. */
@AutoService(ServiceFactoryInterface.class)
public final class StatusHistoryServiceFactory implements ServiceFactoryInterface {
    @Override
    public StatusHistoryService create(MCg3ServiceApiInterface api, HealthFlagProxy healthFlagProxy) {
        return new StatusHistoryService(api, healthFlagProxy);
    }
}
