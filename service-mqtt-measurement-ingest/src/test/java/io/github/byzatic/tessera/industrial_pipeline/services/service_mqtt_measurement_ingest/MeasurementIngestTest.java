package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.model.StorageLocation;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.application.repository.MetricStorage;
import io.github.byzatic.tessera.industrial_pipeline.sharedresources.project_common.domain.model.MetricSample;
import org.junit.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class MeasurementIngestTest {
    private static final Instant FIRST = Instant.parse("2026-10-07T17:36:27Z");
    private static final Instant SECOND = FIRST.plusSeconds(1);
    private static final StorageLocation LEVEL = StorageLocation.global("MEASUREMENTS", "smh4_level1");
    private static final StorageLocation PRESSURE = StorageLocation.global("MEASUREMENTS", "smh4_pressure");

    private final Map<StorageLocation, MetricSample> measurements = new HashMap<>();
    private final MqttIngestSettings settings = settings(MeasurementSelection.parse(
            "[\"smh4.level1\",\"smh4.pressure\"]"));

    @Test
    public void mapsNumericJsonPointersToStableDataIdsAndPreservesPreviousValues() {
        var selection = MeasurementSelection.parseMappings("""
                {"/site/pressure~1bar": "pressure", "/site/depth/current": "depth"}
                """);
        var ingest = new MeasurementIngest(settings(selection), new JsonFieldMeasurementDecoder(), storage());
        ingest.accept(bytes("""
                {"site":{"pressure/bar":1.25,"depth":{"current":3},"other":100}}
                """), FIRST);
        ingest.accept(bytes("""
                {"site":{"pressure/bar":"2.2","depth":{"current":4}}}
                """), SECOND);
        ingest.accept(bytes("""
                {"site":{"pressure/bar":7,"pressure/bar":8}}
                """), SECOND);

        assertEquals(Map.of(
                StorageLocation.global("MEASUREMENTS", "pressure"), new MetricSample("pressure", "1.25", FIRST, List.of()),
                StorageLocation.global("MEASUREMENTS", "depth"), new MetricSample("depth", "4", SECOND, List.of())
        ), measurements);
    }

    @Test
    public void collectsNewNumericFieldsWithoutAnySelectionConfigured() {
        var ingest = new MeasurementIngest(settings(MeasurementSelection.parse(null)),
                new TomilinoMqttFormatV1Decoder(), storage());
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.78125}}"), FIRST);
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.9,\"pressure\":5.2}}"), SECOND);

        assertEquals(Map.of(
                LEVEL, new MetricSample("smh4_level1", "4.9", SECOND, List.of()),
                PRESSURE, new MetricSample("smh4_pressure", "5.2", SECOND, List.of())
        ), measurements);
    }

    @Test
    public void collectsOnlyExplicitlySelectedParameters() {
        var selection = MeasurementSelection.parse("[\"smh4.level1\"]");
        var ingest = new MeasurementIngest(settings(selection), new TomilinoMqttFormatV1Decoder(), storage());
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.9,\"pressure\":5.2}}"), FIRST);

        assertEquals(Map.of(LEVEL, new MetricSample("smh4_level1", "4.9", FIRST, List.of())), measurements);
    }

    @Test
    public void explicitEmptySelectionCollectsAllWithoutCollisions() {
        var selection = MeasurementSelection.parse("[]");
        var ingest = new MeasurementIngest(settings(selection), new TomilinoMqttFormatV1Decoder(), storage());
        ingest.accept(bytes("""
                {"smh4":{"level1":4.9,"a_b":5,"a.b":6},"smh4_a":{"b":7},"smh4.a":{"b":8}}
                """), FIRST);

        assertEquals(5, measurements.size());
        assertEquals("4.9", measurements.get(LEVEL).value());
        assertEquals("5", measurements.get(StorageLocation.global("MEASUREMENTS", "smh4_a_b")).value());
        assertEquals(Set.of("4.9", "5", "6", "7", "8"),
                Set.copyOf(measurements.values().stream().map(MetricSample::value).toList()));
    }

    @Test
    public void preservesPreviousValuesAndTimesWhenOnlySomeFieldsAreValid() {
        var ingest = new MeasurementIngest(settings, new TomilinoMqttFormatV1Decoder(), storage());
        ingest.accept(bytes("""
                {"smh4":{"level1":4.78125,"pressure":3.765625,"unmapped":2.4}}
                """), FIRST);
        ingest.accept(bytes("""
                {"smh4":{"level1":"4.9","pressure":3.1234567890123456789}}
                """), SECOND);
        ingest.accept(bytes("""
                {"smh4":{"level1":null},"matrix":{"level1":5}}
                """), SECOND.plusSeconds(1));

        assertEquals(Map.of(
                LEVEL, new MetricSample("smh4_level1", "4.78125", FIRST, List.of()),
                PRESSURE, new MetricSample("smh4_pressure", "3.1234567890123456789", SECOND, List.of())
        ), measurements);
    }

    @Test
    public void malformedDocumentNeverAppliesPartiallyDecodedMeasurements() {
        var ingest = new MeasurementIngest(settings, new TomilinoMqttFormatV1Decoder(), storage());
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.78125}}"), FIRST);
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.9}, \"matrix\": "), SECOND);
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.9}} {\"smh4\":{}}"), SECOND);
        ingest.accept(bytes("{\"smh4\":{\"level1\":4.9,\"level1\":5}}"), SECOND);

        assertEquals(Map.of(LEVEL, new MetricSample("smh4_level1", "4.78125", FIRST, List.of())), measurements);
    }

    @Test
    public void usesSourceTimeWhenASelectedDecoderSuppliesIt() {
        MeasurementDecoder decoder = payload -> List.of(new MeasurementDecoder.Measurement(
                "smh4.level1", new BigDecimal("4.9"), Optional.of(FIRST)));
        var ingest = new MeasurementIngest(settings, decoder, storage());
        ingest.accept(new byte[0], SECOND);

        assertEquals(new MetricSample("smh4_level1", "4.9", FIRST, List.of()), measurements.get(LEVEL));
    }

    private MetricStorage storage() {
        return new MetricStorage() {
            @Override
            public MetricSample load(StorageLocation location) {
                return measurements.get(location);
            }

            @Override
            public void save(StorageLocation location, MetricSample metric) {
                measurements.put(location, metric);
            }
        };
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static MqttIngestSettings settings(MeasurementSelection selection) {
        return new MqttIngestSettings("tcp://localhost:1883", "DATA_PREPARED_TOPIC", null, new char[0], null,
                TomilinoMqttFormatV1Decoder.ID, "MEASUREMENTS", selection);
    }
}
