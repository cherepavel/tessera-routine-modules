package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.github.zafarkhaja.semver.Version;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricMapper;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricStorage;
import io.github.byzatic.tessera.service.api_engine.MCg3ServiceApiInterface;
import io.github.byzatic.tessera.service.service.AbstractService;
import io.github.byzatic.tessera.service.service.health.HealthFlagProxy;
import io.github.byzatic.tessera.service.service.health.HealthFlagState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/** DFE runs this service once. The lifecycle lock protects the worker reference and stop signal. */
public final class StatusHistoryService extends AbstractService {
    private static final Logger LOGGER = LoggerFactory.getLogger(StatusHistoryService.class);

    private final long pollIntervalMillis;
    private final StatusHistoryPoller poller;
    private Thread worker;
    private boolean stopping;

    StatusHistoryService(MCg3ServiceApiInterface api, HealthFlagProxy health) {
        super(StatusHistoryService.class, api, health, Version.of(1, 0, 0), Version.of(1, 0, 0),
                "Sends equipment status observations to a history connector",
                "Tessera", "Apache License 2.0", 1L);
        StatusHistorySettings settings = StatusHistorySettings.load(api.getServiceConfigurationParameters());
        this.pollIntervalMillis = settings.pollIntervalMillis();
        this.poller = new StatusHistoryPoller(
                settings,
                new TesseraMetricStorage(api.getStorageApi(), new TesseraMetricMapper()),
                new StatusHistoryConnector(settings.observationsUri(), settings.requestTimeout())
        );
        setHealthFlagState(HealthFlagState.STOPPED);
    }

    @Override
    public void run() {
        if (!beginRun()) {
            return;
        }
        try (AutoCloseable ignored = getServiceApi().getExecutionContext().getMdcContext().use()) {
            setHealthFlagState(HealthFlagState.RUNNING);
            while (!Thread.currentThread().isInterrupted()) {
                poller.poll();
                TimeUnit.MILLISECONDS.sleep(pollIntervalMillis);
            }
            setHealthFlagState(HealthFlagState.STOPPED);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            setHealthFlagState(HealthFlagState.STOPPED);
        } catch (Exception e) {
            setHealthFlagState(HealthFlagState.FATAL);
            LOGGER.error("Status history service failed", e);
            throw new IllegalStateException("Status history service failed", e);
        } finally {
            finishRun();
        }
    }

    @Override
    public synchronized void terminate() {
        stopping = true;
        if (worker != null) {
            worker.interrupt();
        }
    }

    private synchronized boolean beginRun() {
        if (stopping || worker != null) {
            return false;
        }
        worker = Thread.currentThread();
        return true;
    }

    private synchronized void finishRun() {
        worker = null;
        stopping = true;
    }
}
