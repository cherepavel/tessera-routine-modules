package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import io.github.byzatic.tessera.enginecommon.logging.MdcContextInterface;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.service.RoutineCommandService;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.service.RoutineWorkspace;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.dto.DataItem;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.dsl.AntlrDslScriptExecutor;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.dsl.GraphPathTemplateProcessor;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricMapper;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.infrastructure.tessera.TesseraMetricStorage;
import io.github.byzatic.tessera.lib.configio.infrastructure.factory.ServiceEditorMetadataLoaderFactory;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceStorageRole;
import io.github.byzatic.tessera.service.api_engine.MCg3ServiceApiInterface;
import io.github.byzatic.tessera.service.configuration.ServiceConfigurationParameter;
import io.github.byzatic.tessera.service.execution_context.ExecutionContextInterface;
import io.github.byzatic.tessera.service.service.ServiceFactoryInterface;
import io.github.byzatic.tessera.service.service.health.HealthFlagProxy;
import io.github.byzatic.tessera.service.service.health.HealthFlagState;
import io.github.byzatic.tessera.storageapi.dto.StorageItem;
import io.github.byzatic.tessera.storageapi.exceptions.MCg3ApiOperationIncompleteException;
import io.github.byzatic.tessera.storageapi.storageapi.StorageApiInterface;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class MqttMeasurementIngestServiceIT {
    private static final String TOPIC = "DATA_PREPARED_TOPIC";
    private static final String STORAGE = "MEASUREMENTS";
    private static final String LEVEL = "smh4_level1";
    private static final String MARKER = "smh4_marker";

    @Rule
    public final TemporaryFolder files = new TemporaryFolder();

    @Test
    public void shadedJarRegistersFactoryAndConfiguratorOutputWithVersionedDecoder() throws Exception {
        Path artifact = Path.of(System.getProperty("routine.artifact"));
        Path directory = files.getRoot().toPath();
        Path installed = Files.copy(artifact, directory.resolve(artifact.getFileName()));
        try (var jar = new JarFile(installed.toFile());
             var entry = jar.getInputStream(jar.getJarEntry("META-INF/services/" + ServiceFactoryInterface.class.getName()));
             var loader = ServiceEditorMetadataLoaderFactory.create(directory, (ClassLoader) null)) {
            assertEquals(MqttMeasurementIngestServiceFactory.class.getName(),
                    new String(entry.readAllBytes(), StandardCharsets.UTF_8).strip());
            assertNotNull(jar.getJarEntry("org/eclipse/paho/client/mqttv3/MqttAsyncClient.class"));
            assertNotNull(jar.getJarEntry("META-INF/services/org.eclipse.paho.client.mqttv3.spi.NetworkModuleFactory"));
            var metadata = loader.findMetadata("MqttMeasurementIngestService").orElseThrow();
            assertEquals("1.0.0", metadata.getVersion());
            var descriptor = metadata.getDescriptor();
            var parameters = descriptor.getParameters();
            assertEquals(List.of("brokerUri", "topic", "username", "password", "passwordEnv", "decoder", "storageId",
                            "parameters", "mappings"),
                    parameters.stream().map(parameter -> parameter.getParameterId()).toList());
            assertEquals(List.of("json-fields@1", "tomilino-mqtt-format@1"), parameters.get(5).getSelectOptions());
            assertEquals("json-fields@1", parameters.get(5).getDefaultValue());
            assertEquals(ServiceStorageRole.OUTPUT, parameters.get(6).getStorageRole());
            assertEquals("", parameters.get(7).getDefaultValue());
        }
    }

    @Test
    public void rejectsUnknownDecoderVersionBeforeConnecting() {
        var factory = new MqttMeasurementIngestServiceFactory();
        var error = assertThrows(IllegalArgumentException.class, () -> factory.create(
                serviceApi("tcp://127.0.0.1:1883", "tomilino-mqtt-format@2", new TestStorage()),
                HealthFlagProxy.newBuilder().build()));
        assertTrue(error.getMessage().contains("tomilino-mqtt-format@2"));
    }

    @Test
    public void receivesInBackgroundAndResubscribesAfterBrokerRestart() throws Exception {
        String brokerExecutable = System.getProperty("mqtt.test.broker");
        assumeTrue("Set mqtt.test.broker to a Mosquitto executable", brokerExecutable != null);

        int port;
        try (var reserved = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = reserved.getLocalPort();
        }
        Path configuration = files.newFile("mosquitto.conf").toPath();
        Files.writeString(configuration, "listener " + port + " 127.0.0.1\nallow_anonymous true\n");
        String uri = "tcp://127.0.0.1:" + port;
        TestStorage storage = new TestStorage();
        var health = HealthFlagProxy.newBuilder().build();
        var service = new MqttMeasurementIngestServiceFactory().create(
                serviceApi(uri, JsonFieldMeasurementDecoder.ID, storage), health);
        var executor = Executors.newSingleThreadExecutor();
        var worker = executor.submit(service::run);
        Process broker = null;
        try {
            broker = startBroker(brokerExecutable, configuration, port);
            publish(uri, "{\"smh4\":{\"level1\":4.78125}}");
            storage.awaitValue(LEVEL, "4.78125");
            publish(uri, "{\"smh4\":{\"level1\":4.9}}");
            DataItem latest = storage.awaitValue(LEVEL, "4.9");

            var metricStorage = new TesseraMetricStorage(storage, new TesseraMetricMapper());
            var workspace = new RoutineWorkspace(metricStorage, () -> "root");
            var commands = new RoutineCommandService(workspace, (function, arguments, result, context) -> {
                throw new AssertionError("This test exercises GET only");
            });
            new AntlrDslScriptExecutor(commands, new GraphPathTemplateProcessor(() -> "root"))
                    .execute("GET FROM SELF STORAGE MEASUREMENTS MODIFIER global BY DATA ID smh4_level1 AS RAW;");
            assertEquals("4.9", workspace.metric("RAW").value());

            publish(uri, "{\"smh4\":{\"level1\":99},", "{\"smh4\":{\"marker\":1}}");
            storage.awaitValue(MARKER, "1");
            assertEquals("4.9", storage.metrics.get(LEVEL).getMetricValue());
            assertEquals(latest.getMetricCreationTime(), storage.metrics.get(LEVEL).getMetricCreationTime());

            stopBroker(broker);
            broker = startBroker(brokerExecutable, configuration, port);
            publish(uri, "{\"smh4\":{\"level1\":5.2}}");
            storage.awaitValue(LEVEL, "5.2");

            service.terminate();
            worker.get(8, TimeUnit.SECONDS);
            assertEquals(HealthFlagState.STOPPED, health.getHealthFlagState());
        } finally {
            service.terminate();
            try {
                if (broker != null) {
                    stopBroker(broker);
                }
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private static MCg3ServiceApiInterface serviceApi(String brokerUri, String decoder, TestStorage storage) {
        return new MCg3ServiceApiInterface() {
            @Override
            public StorageApiInterface getStorageApi() {
                return storage;
            }

            @Override
            public ExecutionContextInterface getExecutionContext() {
                return () -> new MdcContextInterface() {
                    @Override
                    public void apply() {
                    }

                    @Override
                    public void clear() {
                    }

                    @Override
                    public AutoCloseable use() {
                        return this::clear;
                    }
                };
            }

            @Override
            public List<ServiceConfigurationParameter> getServiceConfigurationParameters() {
                return Map.of("brokerUri", brokerUri, "topic", TOPIC, "decoder", decoder, "storageId", STORAGE,
                                "mappings", "{\"/smh4/level1\":\"smh4_level1\",\"/smh4/marker\":\"smh4_marker\"}")
                        .entrySet().stream()
                        .map(entry -> ServiceConfigurationParameter.newBuilder()
                                .parameterKey(entry.getKey()).parameterValue(entry.getValue()).build())
                        .toList();
            }
        };
    }

    private static Process startBroker(String executable, Path configuration, int port) throws Exception {
        Process process = new ProcessBuilder(executable, "-c", configuration.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (process.isAlive() && System.nanoTime() < deadline) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 100);
                return process;
            } catch (IOException e) {
                Thread.sleep(25);
            }
        }
        stopBroker(process);
        throw new AssertionError("Mosquitto failed to start on port " + port);
    }

    private static void stopBroker(Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        }
    }

    private static void publish(String uri, String... messages) throws Exception {
        var client = new MqttClient(uri, MqttClient.generateClientId(), new MemoryPersistence());
        try {
            client.setTimeToWait(3_000);
            var options = new MqttConnectOptions();
            options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
            client.connect(options);
            for (String message : messages) {
                client.publish(TOPIC, message.getBytes(StandardCharsets.UTF_8), 0, true);
            }
        } finally {
            try {
                if (client.isConnected()) {
                    client.disconnect();
                }
            } finally {
                client.close();
            }
        }
    }

    private static final class TestStorage implements StorageApiInterface {
        private final Map<String, DataItem> metrics = new ConcurrentHashMap<>();

        @Override
        public StorageItem getStorageObject(StorageItem input) throws MCg3ApiOperationIncompleteException {
            assertEquals(StorageItem.ScopeType.GLOBAL, input.getScope());
            assertEquals(STORAGE, input.getStorageId());
            DataItem metric = metrics.get(input.getDataId());
            if (metric == null) {
                throw new MCg3ApiOperationIncompleteException("Metric not found");
            }
            return StorageItem.newBuilder(input).setDataValue(metric).build();
        }

        @Override
        public void putStorageObject(StorageItem item) {
            assertEquals(StorageItem.ScopeType.GLOBAL, item.getScope());
            assertEquals(STORAGE, item.getStorageId());
            metrics.put(item.getDataId(), (DataItem) item.getDataValue());
        }

        @Override
        public Boolean isDataByIdExists(StorageItem item) {
            return metrics.containsKey(item.getDataId());
        }

        @Override
        public List<StorageItem> listStorageObjects(StorageItem item) {
            throw new UnsupportedOperationException();
        }

        private DataItem awaitValue(String dataId, String expected) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                DataItem item = metrics.get(dataId);
                if (item != null && expected.equals(item.getMetricValue())) {
                    return item;
                }
                Thread.sleep(25);
            }
            throw new AssertionError("Expected " + dataId + "=" + expected + " but stored " + metrics.get(dataId));
        }
    }
}
