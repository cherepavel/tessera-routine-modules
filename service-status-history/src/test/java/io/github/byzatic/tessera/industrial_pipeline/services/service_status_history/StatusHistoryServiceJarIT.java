package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import io.github.byzatic.tessera.lib.configio.infrastructure.factory.ServiceEditorMetadataLoaderFactory;
import io.github.byzatic.tessera.lib.configio.unified.spi.service.ServiceStorageRole;
import io.github.byzatic.tessera.service.service.ServiceFactoryInterface;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;

import static org.junit.Assert.assertEquals;

public class StatusHistoryServiceJarIT {
    @Rule
    public final TemporaryFolder modules = new TemporaryFolder();

    @Test
    public void registersFactoryAndEditorMetadataInPackagedJar() throws Exception {
        Path artifact = Path.of(System.getProperty("routine.artifact"));
        Path directory = modules.getRoot().toPath();
        Path installed = Files.copy(artifact, directory.resolve(artifact.getFileName()));
        try (var jar = new JarFile(installed.toFile());
             var entry = jar.getInputStream(jar.getJarEntry("META-INF/services/" + ServiceFactoryInterface.class.getName()));
             var loader = ServiceEditorMetadataLoaderFactory.create(directory, (ClassLoader) null)) {
            assertEquals(StatusHistoryServiceFactory.class.getName(),
                    new String(entry.readAllBytes(), StandardCharsets.UTF_8).strip());
            var metadata = loader.findMetadata("StatusHistoryService").orElseThrow();
            assertEquals("1.0.0", metadata.getVersion());
            assertEquals(installed.getFileName().toString(), metadata.getArtifactFileName());
            var parameters = metadata.getDescriptor().getParameters();
            assertEquals(List.of("projectId", "storageId", "equipmentByDataId", "pollIntervalMillis",
                            "connectorBaseUrl", "requestTimeoutMillis", "observedAtOffset"),
                    parameters.stream().map(parameter -> parameter.getParameterId()).toList());
            assertEquals(ServiceStorageRole.INPUT, parameters.get(1).getStorageRole());
        }
    }
}
