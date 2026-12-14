package io.github.byzatic.tessera.industrial_pipeline.services.service_mqtt_measurement_ingest;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** The DFE service thread owns each Paho session. Paho delivers publications serially on its callback thread. */
final class MqttSubscription {
    private static final Logger LOGGER = LoggerFactory.getLogger(MqttSubscription.class);
    private static final int QOS = 1;
    private static final long OPERATION_TIMEOUT_MILLIS = 6_000;

    private final String brokerUri;
    private final String topic;
    private final MqttConnectOptions options;
    private final String clientId = UUID.randomUUID().toString().replace("-", "").substring(0, 23);
    private final CountDownLatch stop = new CountDownLatch(1);

    MqttSubscription(MqttIngestSettings settings) {
        this.brokerUri = settings.brokerUri();
        this.topic = settings.topic();
        this.options = connectOptions(settings);
    }

    void run(BiConsumer<byte[], Instant> publication) throws InterruptedException {
        // The DFE lifecycle owns retries for both initial and later connection failures.
        while (!stopping()) {
            runSession(publication);
            stop.await(1, TimeUnit.SECONDS);
        }
    }

    void stop() {
        stop.countDown();
    }

    private void runSession(BiConsumer<byte[], Instant> publication) throws InterruptedException {
        MqttAsyncClient client = null;
        boolean connecting = true;
        try {
            client = new MqttAsyncClient(brokerUri, clientId, new MemoryPersistence());
            client.setCallback(new PublicationCallback(publication));
            client.connect(options).waitForCompletion(OPERATION_TIMEOUT_MILLIS);
            connecting = false;
            if (stopping()) {
                return;
            }
            IMqttToken subscription = client.subscribe(topic, QOS);
            subscription.waitForCompletion(OPERATION_TIMEOUT_MILLIS);
            int[] grantedQos = subscription.getGrantedQos();
            if (grantedQos.length != 1 || grantedQos[0] > QOS) {
                LOGGER.warn("MQTT broker rejected the subscription to {}. Will retry.", topic);
                return;
            }
            LOGGER.info("Subscribed to MQTT topic {} with QoS {}", topic, grantedQos[0]);
            while (client.isConnected() && !stopping()) {
                stop.await(1, TimeUnit.SECONDS);
            }
        } catch (MqttException e) {
            if (e.getCause() instanceof InterruptedException interrupted) {
                throw interrupted;
            }
            if (!stopping()) {
                LOGGER.warn("MQTT connection or subscription failed for {} (reason {}). Will retry.",
                        topic, e.getReasonCode());
            }
        } finally {
            if (client != null) {
                close(client, connecting);
            }
        }
    }

    private boolean stopping() {
        return stop.getCount() == 0;
    }

    private void close(MqttAsyncClient client, boolean connecting) {
        try {
            // Also abort sessions that timed out before the broker sent a CONNACK.
            boolean connected = client.isConnected();
            if (connected || connecting) {
                client.disconnectForcibly(500, 500, connected);
            }
        } catch (MqttException e) {
            LOGGER.warn("Could not disconnect MQTT client for {} (reason {})", topic, e.getReasonCode());
        } finally {
            try {
                client.close(true);
            } catch (MqttException e) {
                LOGGER.warn("Could not close MQTT client for {} (reason {})", topic, e.getReasonCode());
            }
        }
    }

    private static MqttConnectOptions connectOptions(MqttIngestSettings settings) {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        options.setCleanSession(true);
        options.setAutomaticReconnect(false);
        options.setConnectionTimeout(5);
        options.setKeepAliveInterval(15);
        options.setHttpsHostnameVerificationEnabled(true);
        if (settings.username() != null) {
            options.setUserName(settings.username());
        }
        if (settings.password().length > 0) {
            options.setPassword(settings.password());
        } else if (settings.passwordEnv() != null) {
            String password = System.getenv(settings.passwordEnv());
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("MQTT password environment variable is unset or empty: "
                        + settings.passwordEnv());
            }
            char[] chars = password.toCharArray();
            try {
                options.setPassword(chars);
            } finally {
                Arrays.fill(chars, '\0');
            }
        }
        return options;
    }

    private final class PublicationCallback implements MqttCallback {
        private final BiConsumer<byte[], Instant> publication;

        private PublicationCallback(BiConsumer<byte[], Instant> publication) {
            this.publication = publication;
        }

        @Override
        public void connectionLost(Throwable cause) {
            if (!stopping()) {
                LOGGER.warn("MQTT connection lost for topic {}. Will reconnect.", topic);
            }
        }

        @Override
        public void messageArrived(String incomingTopic, MqttMessage message) {
            if (!stopping()) {
                publication.accept(message.getPayload(), Instant.now());
            }
        }

        @Override
        public void deliveryComplete(IMqttDeliveryToken token) {
            // This client subscribes only.
        }
    }
}
