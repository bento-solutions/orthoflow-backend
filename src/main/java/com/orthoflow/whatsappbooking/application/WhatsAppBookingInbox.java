package com.orthoflow.whatsappbooking.application;

import com.orthoflow.common.tenancy.Tenancy;
import com.orthoflow.messaging.application.port.OwnMessageListener;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore.Incoming;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Takes what the staff write to the clinic's own number. The webhook only keeps the message, because the
 * bridge waits for its answer; one thread then handles them in the order they came, so that "oui" never
 * overtakes the request it answers.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WhatsAppBookingInbox implements OwnMessageListener {

    /** An answer means something only for this long after a request. */
    private static final int ANSWERS_HOURS = 24;
    private static final int RETRY_MINUTES = 10;
    private static final int KEEP_DAYS = 7;

    private final WhatsAppBookingSettings settings;
    private final WhatsAppBookingStore store;
    private final WhatsAppBookingService service;
    private final Tenancy tenancy;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("whatsapp-booking").factory());

    @Override
    public void onOwnMessage(UUID practiceId, OwnMessage message) {
        if (!settings.active(practiceId)) {
            return;
        }
        // Anything else is a note to oneself: it is not stored, not sent to a model and not answered.
        boolean answer = BookingText.answer(message.body()) != null;
        boolean ours = answer ? store.anySince(practiceId, OffsetDateTime.now().minusHours(ANSWERS_HOURS))
                : BookingText.mayAskForAnAppointment(message.body());
        if (!ours || !store.keep(practiceId, message, answer)) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                wake();
            }
        });
    }

    /** What a restart left unhandled. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    void wake() {
        try {
            worker.submit(this::handleAll);
        } catch (RejectedExecutionException e) {
            log.debug("Shutting down: the message is handled after the restart");
        }
    }

    @Scheduled(cron = "0 40 3 * * *")
    void forgetOld() {
        store.deleteBefore(OffsetDateTime.now().minusDays(KEEP_DAYS));
    }

    /** Handles every waiting message. Synchronized for the tests, which call it beside the worker. */
    synchronized void handleAll() {
        try {
            for (Optional<Incoming> next = store.claim(RETRY_MINUTES); next.isPresent(); next = store.claim(RETRY_MINUTES)) {
                Incoming message = next.get();
                tenancy.runAs(message.practiceId(), () -> service.handle(message));
            }
        } catch (RuntimeException e) {
            log.error("Handling the staff's WhatsApp messages failed", e);
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
