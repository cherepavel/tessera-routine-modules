package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.gson.JsonArray;

record StatusObservation(
        String projectId,
        String storageId,
        String equipmentId,
        String dataId,
        String observedAt,
        int status,
        JsonArray reason
) {
}
