package com.urbanmove.reservations.infrastructure.in.events;

import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/** Consumidor SQS de `reservations-queue` con long polling, idempotencia y derivación a DLQ en fallos. */
public final class SqsEventConsumer implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(SqsEventConsumer.class);

    private final SqsClient sqs;
    private final String queueUrl;
    private final int waitSeconds;
    private final EventTranslator translator;
    private final RideEventDispatcher dispatcher;
    private volatile boolean running = true;

    public SqsEventConsumer(
            SqsClient sqs,
            String queueUrl,
            int waitSeconds,
            EventTranslator translator,
            RideEventDispatcher dispatcher) {
        this.sqs = Objects.requireNonNull(sqs, "sqs");
        this.queueUrl = Objects.requireNonNull(queueUrl, "queueUrl");
        this.waitSeconds = waitSeconds;
        this.translator = Objects.requireNonNull(translator, "translator");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    @Override
    public void run() {
        log.atInfo().addKeyValue("queueUrl", queueUrl).log("Reservations event consumer started");
        while (running) {
            try {
                pollOnce();
            } catch (SdkException e) {
                if (running) {
                    log.atWarn()
                            .addKeyValue("error", e.getClass().getSimpleName())
                            .addKeyValue("reason", e.getMessage())
                            .log("Cannot read from SQS, retrying in 2 s");
                    sleep(Duration.ofSeconds(2));
                }
            } catch (RuntimeException e) {
                log.error("Unexpected error in reservations event consumer", e);
                sleep(Duration.ofSeconds(2));
            }
        }
        log.info("Reservations event consumer stopped");
    }

    public int pollOnce() {
        List<Message> messages = sqs.receiveMessage(r -> r.queueUrl(queueUrl)
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(waitSeconds)
                        .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)
                        .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(waitSeconds + 5L))
                                .apiCallAttemptTimeout(Duration.ofSeconds(waitSeconds + 5L))))
                .messages();
        for (Message message : messages) {
            handle(message);
        }
        return messages.size();
    }

    public void stop() {
        running = false;
    }

    private void handle(Message message) {
        translator.extractCorrelationId(message.body())
                .ifPresent(id -> MDC.put(JsonLogEncoder.CORRELATION_ID, id));
        String attempt = message.attributes()
                .getOrDefault(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, "?");
        try {
            apply(message);
            deleteQuietly(message);
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("messageId", message.messageId())
                    .addKeyValue("attempt", attempt)
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .addKeyValue("reason", e.getMessage())
                    .log("Event not processed, it will be retried or sent to the DLQ");
        } finally {
            MDC.remove(JsonLogEncoder.CORRELATION_ID);
        }
    }

    private void apply(Message message) {
        translator.translate(message.body()).ifPresentOrElse(
                dispatcher::dispatch,
                () -> log.atInfo()
                        .addKeyValue("messageId", message.messageId())
                        .log("Event not consumed by reservations, ignored"));
    }

    private void deleteQuietly(Message message) {
        try {
            sqs.deleteMessage(r -> r.queueUrl(queueUrl).receiptHandle(message.receiptHandle()));
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("messageId", message.messageId())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .addKeyValue("reason", e.getMessage())
                    .log("Event processed but failed to delete SQS message; redelivery is safe due to idempotency");
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}
