package io.github.byzatic.tessera.industrial_pipeline.workflowroutine.status_evaluation;

import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.dto.DataItem;
import io.github.byzatic.tessera.storageapi.dto.StorageItem;
import io.github.byzatic.tessera.workflowroutine.workflowroutines.health.HealthFlagProxy;
import io.github.byzatic.tessera.workflowroutine.workflowroutines.health.HealthFlagState;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class StatusEvaluationWorkflowRoutineTest {
    private static final String SCRIPT = """
            GET FROM SELF STORAGE MEASUREMENTS BY DATA ID temperature AS RAW;
            PROCESS FUNCTION EvaluateStatus("DataId=RAW", "WarningThreshold=70", "AlarmThreshold=90") RETURN STATUS;
            PUT DATA STATUS TO STORAGE STATUS MODIFIER global BY DATA ID status;
            """;

    @Test
    public void executesDslFileAndPublishesToGlobalStorage() throws Exception {
        Map<RoutineTestApi.Key, StorageItem> storage = measurements("90");
        Path file = Files.createTempFile("status-evaluation-", ".mcg3dsl");
        try {
            Files.writeString(file, SCRIPT);
            HealthFlagProxy health = HealthFlagProxy.newBuilder().build();
            var routine = new StatusEvaluationWorkflowRoutineFactory().create(
                    new RoutineTestApi(storage, "sensor", "MCg3-WorkflowRoutine-DSL-File", file.toString()), health);
            routine.run();
            assertEquals("1.3.2", routine.getWorkflowRoutineVersion().toString());
            assertEquals(HealthFlagState.COMPLETE, health.getHealthFlagState());
            var result = storage.get(new RoutineTestApi.Key("GLOBAL", "STATUS", "status"));
            assertEquals("2", ((DataItem) result.getDataValue()).getMetricValue());
            assertEquals(StorageItem.ScopeType.GLOBAL, result.getScope());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void failsMissingMalformedAndInvalidInputsWithoutPublishingStatus() {
        for (String value : List.of("NaN", "Infinity", "bad-value")) {
            assertFailure(measurements(value), SCRIPT);
        }
        assertFailure(new HashMap<>(), SCRIPT);
        assertFailure(measurements("90"), SCRIPT.replace("AlarmThreshold=90", "AlarmThreshold=bad"));
        assertFailure(measurements("90"), SCRIPT.replace("EvaluateStatus", "Unknown"));
    }

    @Test
    public void clearsLocalResultsAfterFailureBeforeNextRun() {
        Map<RoutineTestApi.Key, StorageItem> storage = measurements("90");
        HealthFlagProxy health = HealthFlagProxy.newBuilder().build();
        var routine = new StatusEvaluationWorkflowRoutineFactory().create(new RoutineTestApi(storage, "sensor", SCRIPT), health);
        routine.run();
        storage.clear();
        assertThrows(RuntimeException.class, routine::run);
        assertEquals(HealthFlagState.FATAL, health.getHealthFlagState());
        assertTrue(storage.isEmpty());
    }

    @Test
    public void evaluatesRangeOnlyWithFreshRunningState() {
        Map<RoutineTestApi.Key, StorageItem> storage = new HashMap<>();
        var health = HealthFlagProxy.newBuilder().build();
        var routine = new StatusEvaluationWorkflowRoutineFactory().create(new RoutineTestApi(storage, "well", """
                PROCESS FUNCTION ReadMeasurement("SourceStorage=MQTT", "SourceDataId=frequency") RETURN FREQUENCY;
                PROCESS FUNCTION ReadMeasurement("SourceStorage=MQTT", "SourceDataId=flow") RETURN FLOW;
                PROCESS FUNCTION EvaluateOperatingState("DataId=FREQUENCY", "MaxAgeSeconds=30") RETURN RUNNING;
                PROCESS FUNCTION EvaluateWorkingRange("DataId=FLOW", "DataId=RUNNING", "Min=0", "MinOperator=>", "Max=100", "MaxAgeSeconds=30") RETURN RANGE;
                PUT DATA RANGE TO STORAGE STATUS MODIFIER global BY DATA ID range;
                """), health);
        assertRange(routine, storage, "-2", "no_data");
        putMeasurement(storage, "frequency", "0", Instant.now());
        assertRange(routine, storage, "-1", "skipped");
        putMeasurement(storage, "frequency", "45", Instant.now());
        assertRange(routine, storage, "-2", "no_data");
        putMeasurement(storage, "flow", "0", Instant.now());
        assertRange(routine, storage, "1", "below_min");
        putMeasurement(storage, "flow", "100", Instant.now());
        assertRange(routine, storage, "0", "normal");
        putMeasurement(storage, "flow", "101", Instant.now());
        assertRange(routine, storage, "1", "above_max");
        putMeasurement(storage, "flow", "101", Instant.EPOCH);
        assertRange(routine, storage, "-2", "no_data");
        putMeasurement(storage, "frequency", "45", Instant.EPOCH);
        putMeasurement(storage, "flow", "100", Instant.now());
        assertRange(routine, storage, "-2", "no_data");
        assertEquals(HealthFlagState.COMPLETE, health.getHealthFlagState());
    }

    @Test
    public void returnsSeverityForNearLimitOutOfRangeAndMissingTelemetry() {
        Map<RoutineTestApi.Key, StorageItem> storage = new HashMap<>();
        var health = HealthFlagProxy.newBuilder().build();
        var routine = new StatusEvaluationWorkflowRoutineFactory().create(new RoutineTestApi(storage, "well", """
                PROCESS FUNCTION ReadMeasurement("SourceStorage=MQTT", "SourceDataId=frequency") RETURN FREQUENCY;
                PROCESS FUNCTION ReadMeasurement("SourceStorage=MQTT", "SourceDataId=flow") RETURN FLOW;
                PROCESS FUNCTION EvaluateOperatingState("DataId=FREQUENCY", "MaxAgeSeconds=30") RETURN RUNNING;
                PROCESS FUNCTION EvaluateWorkingRangeSeverity("DataId=FLOW", "DataId=RUNNING", "Min=40", "Max=100", "MaxAgeSeconds=30", "WarningMarginPercent=10") RETURN RANGE;
                PUT DATA RANGE TO STORAGE STATUS MODIFIER global BY DATA ID range;
                """), health);
        assertRange(routine, storage, "2", "no_data");
        assertRangeReason(storage, "No fresh operating state [DataId=RUNNING] for FLOW");
        putMeasurement(storage, "frequency", "0", Instant.now());
        putMeasurement(storage, "flow", "120", Instant.now());
        assertRange(routine, storage, "0", "skipped");
        putMeasurement(storage, "frequency", "45", Instant.now());
        assertRange(routine, storage, "2", "above_max");
        putMeasurement(storage, "flow", "39", Instant.now());
        assertRange(routine, storage, "2", "below_min");
        putMeasurement(storage, "flow", "46", Instant.now());
        assertRange(routine, storage, "1", "near_min");
        assertRangeReason(storage, "flow [DataId=FLOW]=46 matches WARNING condition <= 46");
        putMeasurement(storage, "flow", "46.01", Instant.now());
        assertRange(routine, storage, "0", "normal");
        putMeasurement(storage, "flow", "94", Instant.now());
        assertRange(routine, storage, "1", "near_max");
        assertRangeReason(storage, "flow [DataId=FLOW]=94 matches WARNING condition >= 94");
        putMeasurement(storage, "flow", "70", Instant.EPOCH);
        assertRange(routine, storage, "2", "no_data");
        assertRangeReason(storage, "No fresh numeric measurement [DataId=FLOW]");
        assertEquals(HealthFlagState.COMPLETE, health.getHealthFlagState());
    }

    @Test
    public void checksOnlyTheUpperLimitWhenMinimumIsOmitted() {
        Map<RoutineTestApi.Key, StorageItem> storage = new HashMap<>();
        var health = HealthFlagProxy.newBuilder().build();
        var routine = new StatusEvaluationWorkflowRoutineFactory().create(new RoutineTestApi(storage, "well", """
                PROCESS FUNCTION ReadMeasurement("SourceStorage=MQTT", "SourceDataId=frequency") RETURN FREQUENCY;
                PROCESS FUNCTION ReadMeasurement("SourceStorage=MQTT", "SourceDataId=pressure") RETURN PRESSURE;
                PROCESS FUNCTION EvaluateOperatingState("DataId=FREQUENCY", "MaxAgeSeconds=30") RETURN RUNNING;
                PROCESS FUNCTION EvaluateWorkingRangeSeverity("DataId=PRESSURE", "DataId=RUNNING", "Max=6", "MaxAgeSeconds=30") RETURN RANGE;
                PUT DATA RANGE TO STORAGE STATUS MODIFIER global BY DATA ID range;
                """), health);
        putMeasurement(storage, "frequency", "50", Instant.now());
        assertRange(routine, storage, "2", "no_data");
        putMeasurement(storage, "pressure", "0", Instant.now());
        assertRange(routine, storage, "0", "normal");
        putMeasurement(storage, "pressure", "6", Instant.now());
        assertRange(routine, storage, "0", "normal");
        putMeasurement(storage, "pressure", "6.1", Instant.now());
        assertRange(routine, storage, "2", "above_max");
        assertRangeReason(storage, "pressure [DataId=PRESSURE]=6.1 matches ALARM condition > 6");
        putMeasurement(storage, "frequency", "0", Instant.now());
        assertRange(routine, storage, "0", "skipped");
        assertEquals(HealthFlagState.COMPLETE, health.getHealthFlagState());
    }

    private static void assertRange(StatusEvaluationWorkflowRoutine routine,
                                    Map<RoutineTestApi.Key, StorageItem> storage, String code, String state) {
        routine.run();
        var value = (DataItem) storage.get(new RoutineTestApi.Key("GLOBAL", "STATUS", "range")).getDataValue();
        assertEquals(code, value.getMetricValue());
        assertTrue(value.getMetricLabels().stream().anyMatch(label ->
                label.getKey().equals("check_state") && label.getValue().equals(state)));
    }

    private static void assertRangeReason(Map<RoutineTestApi.Key, StorageItem> storage, String reason) {
        var value = (DataItem) storage.get(new RoutineTestApi.Key("GLOBAL", "STATUS", "range")).getDataValue();
        assertTrue(value.getMetricLabels().stream().anyMatch(label ->
                label.getKey().equals("reason") && label.getValue().equals("root.well => " + reason)));
    }

    private static void putMeasurement(Map<RoutineTestApi.Key, StorageItem> storage,
                                       String id, String value, Instant createdAt) {
        var data = DataItem.newBuilder().setMetricName(id).setMetricValue(value)
                .setMetricCreationTime(createdAt).setMetricLabels(List.of()).build();
        storage.put(new RoutineTestApi.Key("GLOBAL", "MQTT", id), StorageItem.newBuilder()
                .setScope(StorageItem.ScopeType.GLOBAL).setStorageId("MQTT").setDataId(id).setDataValue(data).build());
    }

    private static void assertFailure(Map<RoutineTestApi.Key, StorageItem> storage, String script) {
        HealthFlagProxy health = HealthFlagProxy.newBuilder().build();
        var routine = new StatusEvaluationWorkflowRoutineFactory().create(new RoutineTestApi(storage, "sensor", script), health);
        assertThrows(RuntimeException.class, routine::run);
        assertEquals(HealthFlagState.FATAL, health.getHealthFlagState());
        assertTrue(storage.keySet().stream().noneMatch(key -> key.storage().equals("STATUS")));
    }

    private static Map<RoutineTestApi.Key, StorageItem> measurements(String value) {
        Map<RoutineTestApi.Key, StorageItem> storage = new HashMap<>();
        StorageItem item = StorageItem.newBuilder().setScope(StorageItem.ScopeType.LOCAL)
                .setStorageId("MEASUREMENTS").setDataId("temperature")
                .setDataValue(DataItem.newBuilder().setMetricName("temperature").setMetricValue(value)
                        .setMetricCreationTime(Instant.EPOCH).setMetricLabels(List.of()).build()).build();
        storage.put(new RoutineTestApi.Key("sensor", "MEASUREMENTS", "temperature"), item);
        return storage;
    }
}
