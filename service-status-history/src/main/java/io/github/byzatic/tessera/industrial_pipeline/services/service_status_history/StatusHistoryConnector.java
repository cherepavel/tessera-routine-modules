package io.github.byzatic.tessera.industrial_pipeline.services.service_status_history;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

final class StatusHistoryConnector {
    private static final Logger LOGGER = LoggerFactory.getLogger(StatusHistoryConnector.class);
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private final URI observationsUri;
    private final Duration timeout;
    private final HttpClient client;

    StatusHistoryConnector(URI observationsUri, Duration timeout) {
        this.observationsUri = observationsUri;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    int post(StatusObservation observation) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(observationsUri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(observation)))
                .build();
        // The response headers acknowledge the request. Release the body without waiting for it.
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try {
            response.body().close();
        } catch (IOException e) {
            LOGGER.debug("Could not close response body for storageId={} dataId={}",
                    observation.storageId(), observation.dataId(), e);
        }
        return response.statusCode();
    }
}
