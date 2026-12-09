package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import com.github.zafarkhaja.semver.Version;
import io.github.byzatic.tessera.service.api_engine.MCg3ServiceApiInterface;
import io.github.byzatic.tessera.service.service.AbstractService;
import io.github.byzatic.tessera.service.service.health.HealthFlagProxy;
import io.github.byzatic.tessera.service.service.health.HealthFlagState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/** Receives measurements for the lifetime of a DFE project. */
public final class MqttMeasurementIngestService extends AbstractService {
    private static final Logger LOGGER = LoggerFactory.getLogger(MqttMeasurementIngestService.class);

    private final MqttSubscription subscription;
    private final MeasurementIngest ingest;
    private final AtomicBoolean started = new AtomicBoolean();

    MqttMeasurementIngestService(MCg3ServiceApiInterface api, HealthFlagProxy health,
                                 MqttSubscription subscription, MeasurementIngest ingest) {
        super(MqttMeasurementIngestService.class, api, health, Version.of(1, 0, 0), Version.of(1, 0, 0),
                "Writes external MQTT measurements to Global Storage", "Tessera", "Apache License 2.0", 1L);
        this.subscription = subscription;
        this.ingest = ingest;
        setHealthFlagState(HealthFlagState.STOPPED);
    }

    @Override
    public void run() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        try (AutoCloseable ignored = getServiceApi().getExecutionContext().getMdcContext().use()) {
            setHealthFlagState(HealthFlagState.RUNNING);
            subscription.run(ingest::accept);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            setHealthFlagState(HealthFlagState.FATAL);
            LOGGER.error("MQTT measurement ingest service failed", e);
            throw new IllegalStateException("MQTT measurement ingest service failed", e);
        }
        setHealthFlagState(HealthFlagState.STOPPED);
    }

    @Override
    public void terminate() {
        subscription.stop();
    }
}
