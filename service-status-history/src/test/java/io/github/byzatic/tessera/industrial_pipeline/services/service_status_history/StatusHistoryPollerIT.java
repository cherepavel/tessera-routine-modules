package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.dto.DataItem;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.dto.MetricLabel;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricMapper;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricStorage;
import io.github.byzatic.tessera.service.configuration.ServiceConfigurationParameter;
import io.github.byzatic.tessera.storageapi.dto.StorageItem;
import io.github.byzatic.tessera.storageapi.exceptions.MCg3ApiOperationIncompleteException;
import io.github.byzatic.tessera.storageapi.storageapi.StorageApiInterface;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StatusHistoryPollerIT {
    private static final Instant FIRST = Instant.parse("2026-11-24T07:42:15Z");
    private static final String STORAGE = "equipment-statuses";
    private static final String REASON = """
            [
              {
                "path": ["Насосный агрегат №1", "Насос", "Давление"],
                "dataId": "discharge_pressure_bar",
                "metricName": "discharge_pressure",
                "severity": "ALARM",
                "value": "7.9936997954134652",
                "condition": {"operator": ">", "threshold": "7.5"}
              },
              {
                "path": ["Насосный агрегат №1", "Электропривод", "Напряжение"],
                "dataId": "supply_voltage_volts",
                "metricName": "voltage",
                "severity": "WARNING",
                "value": "215",
                "condition": {"operator": "<", "threshold": "218"}
              }
            ]
            """;
    private static final String LEGACY_REASON =
            "Насосный агрегат №1.Насос.Давление => discharge_pressure [DataId=discharge_pressure_bar]="
                    + "7.9936997954134652 matches ALARM condition > 7.5"
                    + " *|* Насосный агрегат №1.Электропривод.Напряжение => voltage [DataId=supply_voltage_volts]="
                    + "215 matches WARNING condition < 218";

    private final TestStorage storage = new TestStorage();
    private final Queue<Integer> responseCodes = new ConcurrentLinkedQueue<>();
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private final CountDownLatch releaseTimedOutRequest = new CountDownLatch(1);
    private final ExecutorService httpExecutor = Executors.newCachedThreadPool();
    private HttpServer server;

    @Before
    public void startConnector() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/history/status-observations", this::respond);
        server.setExecutor(httpExecutor);
        server.start();
    }

    @After
    public void stopConnector() {
        releaseTimedOutRequest.countDown();
        if (server != null) {
            server.stop(0);
        }
        httpExecutor.shutdownNow();
    }

    @Test
    public void sendsSelectedValidMetricsWithOriginalTimeAndReason() throws InterruptedException {
        var poller = poller("""
                {"missing":"pump-02","invalid":"pump-03","station":"pump-01"}
                """);
        storage.put("untracked", FIRST, "0", null);
        storage.put("invalid", FIRST, "3", null);
        storage.put("station", FIRST, "2", REASON);

        poller.poll();
        poller.poll();
        storage.put("station", FIRST.plusNanos(1), "2", null);
        poller.poll();
        storage.put("station", FIRST.plusSeconds(1), "0", "[]");
        poller.poll();
        storage.put("station", FIRST, "2", REASON);
        poller.poll();

        assertEquals(List.of("missing", "invalid", "station"), storage.reads.subList(0, 3));
        assertEquals(15, storage.reads.size());
        assertTrue(storage.reads.stream().noneMatch("untracked"::equals));
        var sent = List.copyOf(requests);
        assertEquals(3, sent.size());
        Request first = sent.get(0);
        assertEquals("POST", first.method());
        assertEquals("/history/status-observations", first.path());
        assertEquals("application/json", first.contentType());
        JsonObject body = first.json();
        assertEquals("pump-demo", body.get("projectId").getAsString());
        assertEquals(STORAGE, body.get("storageId").getAsString());
        assertEquals("pump-01", body.get("equipmentId").getAsString());
        assertEquals("station", body.get("dataId").getAsString());
        assertEquals("2026-11-24T10:42:15+03:00", body.get("observedAt").getAsString());
        assertTrue(body.getAsJsonPrimitive("status").isNumber());
        assertEquals(2, body.get("status").getAsInt());
        assertEquals(JsonParser.parseString(REASON), body.getAsJsonArray("reason"));
        JsonObject second = sent.get(1).json();
        assertEquals(FIRST.plusNanos(1), OffsetDateTime.parse(second.get("observedAt").getAsString()).toInstant());
        assertEquals(2, second.get("status").getAsInt());
        assertTrue(second.getAsJsonArray("reason").isEmpty());
        JsonObject recovered = sent.get(2).json();
        assertEquals(0, recovered.get("status").getAsInt());
        assertTrue(recovered.getAsJsonArray("reason").isEmpty());
    }

    @Test
    public void convertsAggregatedTextReasonsToJson() throws InterruptedException {
        var poller = poller("""
                {"station":"pump-01"}
                """);
        storage.put("station", FIRST, "2", LEGACY_REASON);
        poller.poll();
        String alternate = LEGACY_REASON.replace(" *|* ", " | ")
                .replace("№1.", "№1 -> ")
                .replace("Насос.Давление", "Насос -> Давление")
                .replace("Электропривод.Напряжение", "Электропривод -> Напряжение");
        storage.put("station", FIRST.plusSeconds(1), "2", alternate);
        poller.poll();

        var sent = List.copyOf(requests);
        assertEquals(2, sent.size());
        for (Request request : sent) {
            assertEquals(JsonParser.parseString(REASON), request.json().getAsJsonArray("reason"));
        }
    }

    @Test
    public void preservesFreeFormTextAndSkipsMissingReasonMarkers() throws InterruptedException {
        var poller = poller("""
                {"station":"pump-01"}
                """);
        storage.put("station", FIRST, "1",
                "root.a => Внимание *|* root.b => Null *|* root.c => [Can't find reason]");
        poller.poll();

        assertEquals(1, requests.size());
        assertEquals(JsonParser.parseString("""
                [{"path":["root","a"],"message":"Внимание"}]
                """), requests.element().json().getAsJsonArray("reason"));
    }

    @Test
    public void sendsStatusesWithInvalidReasonLabels() throws InterruptedException {
        var poller = poller("""
                {"station":"pump-01"}
                """);
        List<String> invalidLabels = List.of("Null", "null", "{}", "[42]", "[{dataId:1}]", "[] trailing");
        for (int i = 0; i < invalidLabels.size(); i++) {
            storage.put("station", FIRST.plusSeconds(i), "2", invalidLabels.get(i));
            poller.poll();
        }

        var sent = List.copyOf(requests);
        assertEquals(invalidLabels.size(), sent.size());
        for (Request request : sent) {
            JsonObject body = request.json();
            assertEquals(2, body.get("status").getAsInt());
            assertTrue(body.getAsJsonArray("reason").isEmpty());
        }
    }

    @Test
    public void retriesSameBodyAndDrainsNewObservationsInOrder() throws InterruptedException {
        var poller = poller("""
                {"station":"pump-01","other":"pump-02"}
                """);
        storage.put("station", FIRST, "2", LEGACY_REASON);
        storage.put("other", FIRST, "1", null);
        responseCodes.add(0); // Withhold response headers until the first request times out.
        poller.poll();
        releaseTimedOutRequest.countDown();

        String newReason = REASON.replace("7.9936997954134652", "8.01");
        storage.put("station", FIRST.plusSeconds(1), "2", newReason);
        responseCodes.add(503);
        poller.poll();
        String latestReason = REASON.replace("7.9936997954134652", "8.02");
        storage.put("station", FIRST.plusSeconds(2), "2", latestReason);
        poller.poll();
        poller.poll();

        var sent = List.copyOf(requests);
        assertEquals(6, sent.size());
        assertEquals("other", sent.get(1).json().get("dataId").getAsString());
        assertEquals(sent.get(0).body(), sent.get(2).body());
        assertEquals(sent.get(0).body(), sent.get(3).body());
        assertEquals(JsonParser.parseString(newReason), sent.get(4).json().getAsJsonArray("reason"));
        assertEquals(JsonParser.parseString(latestReason), sent.get(5).json().getAsJsonArray("reason"));
    }

    @Test
    public void permanentRejectionDoesNotBlockNewObservations() throws InterruptedException {
        var poller = poller("""
                {"station":"pump-01"}
                """);
        storage.put("station", FIRST, "2", REASON);
        responseCodes.add(422);
        poller.poll();
        poller.poll();
        storage.put("station", FIRST.plusSeconds(1), "0", null);
        poller.poll();

        var sent = List.copyOf(requests);
        assertEquals(2, sent.size());
        assertEquals(0, sent.get(1).json().get("status").getAsInt());
    }

    private StatusHistoryPoller poller(String equipment) {
        StatusHistorySettings settings = StatusHistorySettings.load(List.of(
                parameter("projectId", "pump-demo"),
                parameter("storageId", STORAGE),
                parameter("equipmentByDataId", equipment),
                parameter("pollIntervalMillis", "10"),
                parameter("connectorBaseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/history"),
                parameter("requestTimeoutMillis", "1500"),
                parameter("observedAtOffset", "+03:00")
        ));
        return new StatusHistoryPoller(settings, new TesseraMetricStorage(storage, new TesseraMetricMapper()),
                new StatusHistoryConnector(settings.observationsUri(), settings.requestTimeout()));
    }

    private static ServiceConfigurationParameter parameter(String key, String value) {
        return ServiceConfigurationParameter.newBuilder().parameterKey(key).parameterValue(value).build();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            Integer response = responseCodes.poll();
            if (response != null && response == 0) {
                try {
                    releaseTimedOutRequest.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            exchange.sendResponseHeaders(response == null ? 204 : response, -1);
        }
    }

    private record Request(String method, String path, String contentType, String body) {
        JsonObject json() {
            return JsonParser.parseString(body).getAsJsonObject();
        }
    }

    private static final class TestStorage implements StorageApiInterface {
        private final Map<String, DataItem> metrics = new HashMap<>();
        private final List<String> reads = new ArrayList<>();

        void put(String dataId, Instant time, String value, String reason) {
            var builder = DataItem.newBuilder()
                    .setMetricName("metric-name-distinct-from-dataId")
                    .setMetricCreationTime(time)
                    .setMetricValue(value);
            if (reason != null) {
                builder.setMetricLabels(List.of(MetricLabel.newBuilder().setKey("reason").setValue(reason).build()));
            }
            metrics.put(dataId, builder.build());
        }

        @Override
        public StorageItem getStorageObject(StorageItem input) throws MCg3ApiOperationIncompleteException {
            assertEquals(StorageItem.ScopeType.GLOBAL, input.getScope());
            assertEquals(STORAGE, input.getStorageId());
            reads.add(input.getDataId());
            DataItem metric = metrics.get(input.getDataId());
            if (metric == null) {
                throw new MCg3ApiOperationIncompleteException("Metric not found");
            }
            return StorageItem.newBuilder(input).setDataValue(metric).build();
        }

        @Override
        public void putStorageObject(StorageItem storageItem) {
            throw new AssertionError("Storage must be read-only");
        }

        @Override
        public Boolean isDataByIdExists(StorageItem storageItem) {
            throw new AssertionError("Service must read each metric directly");
        }

        @Override
        public List<StorageItem> listStorageObjects(StorageItem storageItem) {
            throw new AssertionError("Service must read the configured metrics only");
        }
    }
}
