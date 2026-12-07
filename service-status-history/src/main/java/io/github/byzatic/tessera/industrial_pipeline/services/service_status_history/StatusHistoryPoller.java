package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.exception.RoutineExecutionException;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.model.StorageLocation;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.repository.MetricStorage;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.model.MetricLabel;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.model.MetricSample;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.service.MetricLabels;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Polls and delivers observations on the DFE service thread. */
final class StatusHistoryPoller {
    private static final Logger LOGGER = LoggerFactory.getLogger(StatusHistoryPoller.class);
    private static final Gson REASON_JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private final StatusHistorySettings settings;
    private final MetricStorage storage;
    private final StatusHistoryConnector connector;
    private final Map<String, Observations> observationsByDataId = new LinkedHashMap<>();

    StatusHistoryPoller(StatusHistorySettings settings, MetricStorage storage, StatusHistoryConnector connector) {
        this.settings = settings;
        this.storage = storage;
        this.connector = connector;
        settings.equipmentByDataId().keySet().forEach(dataId -> observationsByDataId.put(dataId, new Observations()));
    }

    void poll() throws InterruptedException {
        for (var entry : observationsByDataId.entrySet()) {
            checkInterrupted();
            collect(entry.getKey(), entry.getValue());
        }
        for (Observations observations : observationsByDataId.values()) {
            sendPending(observations);
        }
    }

    private void collect(String dataId, Observations observations) {
        String storageId = settings.storageId();
        try {
            MetricSample metric = storage.load(StorageLocation.global(storageId, dataId));
            Instant calculatedAt = metric.createdAt();
            if (observations.finished.contains(calculatedAt) || observations.pending.containsKey(calculatedAt)) {
                return;
            }
            int status = Integer.parseInt(metric.value());
            if (status < 0 || status > 2) {
                throw new IllegalArgumentException("Status must be 0, 1 or 2");
            }
            JsonArray reason = readReasons(metric, status, dataId);
            String observedAt = DateTimeFormatter.ISO_OFFSET_DATE_TIME
                    .format(calculatedAt.atOffset(settings.observedAtOffset()));
            observations.pending.put(calculatedAt, new StatusObservation(
                    settings.projectId(), storageId, settings.equipmentByDataId().get(dataId),
                    dataId, observedAt, status, reason
            ));
        } catch (RoutineExecutionException | IllegalArgumentException | DateTimeException e) {
            LOGGER.warn("Missing or invalid status metric for storageId={} dataId={}", storageId, dataId, e);
        }
    }

    private JsonArray readReasons(MetricSample metric, int status, String dataId) {
        if (status == 0) {
            return new JsonArray();
        }

        String label = MetricLabels.find(metric.labels(), "reason")
                .map(MetricLabel::value)
                .filter(value -> !value.isBlank())
                .orElse("[]");
        try {
            JsonArray reasons = REASON_JSON.fromJson(label, JsonArray.class);
            if (reasons == null || !reasons.asList().stream().allMatch(JsonElement::isJsonObject)) {
                throw new JsonSyntaxException("Expected a JSON array of objects");
            }
            if (reasons.isEmpty()) {
                LOGGER.warn("No status reasons for storageId={} dataId={} status={}",
                        settings.storageId(), dataId, status);
            }
            return reasons;
        } catch (JsonSyntaxException e) {
            LOGGER.warn("Invalid reason label for storageId={} dataId={} status={}: {}",
                    settings.storageId(), dataId, status, e.getMessage());
            return new JsonArray();
        }
    }

    private void sendPending(Observations observations) throws InterruptedException {
        var iterator = observations.pending.entrySet().iterator();
        while (iterator.hasNext()) {
            checkInterrupted();
            var entry = iterator.next();
            if (!send(entry.getValue())) {
                return;
            }
            observations.finished.add(entry.getKey());
            iterator.remove();
        }
    }

    private boolean send(StatusObservation observation) throws InterruptedException {
        int code;
        try {
            code = connector.post(observation);
        } catch (IOException e) {
            LOGGER.warn("Status observation request failed for storageId={} dataId={} observedAt={}. Will retry.",
                    observation.storageId(), observation.dataId(), observation.observedAt(), e);
            return false;
        }
        if (code >= 200 && code < 300) {
            return true;
        }
        boolean retry = code == 408 || code == 425 || code == 429 || (code >= 500 && code < 600);
        LOGGER.warn("Status observation rejected for storageId={} dataId={} observedAt={} with HTTP {}. {}",
                observation.storageId(), observation.dataId(), observation.observedAt(), code,
                retry ? "Will retry." : "Skipping this observation.");
        return !retry;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
    }

    private static final class Observations {
        private final Map<Instant, StatusObservation> pending = new LinkedHashMap<>();
        // Both acknowledged and permanently rejected keys are terminal for this service instance.
        private final Set<Instant> finished = new HashSet<>();
    }
}
