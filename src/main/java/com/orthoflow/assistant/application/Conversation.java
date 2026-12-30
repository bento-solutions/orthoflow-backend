package com.orthoflow.assistant.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.orthoflow.assistant.application.AssistantException.Code;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** One person's conversation, in memory while it is in use. */
final class Conversation {

    /** One change waiting for the person: the tool and the exact arguments it will get. */
    record Call(String tool, JsonNode arguments) {
    }

    /** What the person confirms, once. The id ties the button they press to the changes they saw. */
    record Proposal(String id, String summary, List<Call> calls, Instant at) {
    }

    final UUID id;
    final UUID practiceId;
    final UUID userId;
    final ArrayNode messages;
    final RecordNames names = new RecordNames();
    /** Screen steps sent to the browser and not answered yet, by call id. */
    final Map<String, CompletableFuture<String>> screenCalls = new ConcurrentHashMap<>();
    volatile String lang;
    /** The latest request was spoken: the answer will be read aloud. */
    volatile boolean handsFree;
    volatile boolean pagesSent;
    volatile Proposal proposal;
    /** A proposal went unconfirmed: the model is told with the next request. */
    volatile boolean proposalDropped;
    volatile Instant lastUsed = Instant.now();

    /** The person pressed Stop. */
    private boolean stopped;
    /** The browser went away: reading stops, but changes already confirmed are still carried out. */
    private boolean gone;
    /** The thread waiting for the model, the one wait that is cut short when the person stops. */
    private Thread thinking;

    Conversation(UUID id, UUID practiceId, UUID userId, String lang, ArrayNode messages) {
        this.id = id;
        this.practiceId = practiceId;
        this.userId = userId;
        this.lang = lang;
        this.messages = messages;
    }

    synchronized void begin() {
        stopped = false;
        gone = false;
    }

    void stop() {
        interrupt(true);
    }

    void browserGone() {
        interrupt(false);
    }

    private synchronized void interrupt(boolean byPerson) {
        if (byPerson) stopped = true;
        else gone = true;
        screenCalls.values().forEach(f -> f.complete("Error: stopped by the person"));
        if (thinking != null) thinking.interrupt();
    }

    synchronized boolean stoppedByPerson() {
        return stopped;
    }

    synchronized boolean over() {
        return stopped || gone;
    }

    void requireRunning() {
        if (over()) throw new AssistantException(Code.STOPPED, "Stopped");
    }

    /** Runs a wait that the person may cut short. */
    <T> T whileThinking(Supplier<T> work) {
        synchronized (this) {
            requireRunning();
            thinking = Thread.currentThread();
        }
        try {
            return work.get();
        } finally {
            synchronized (this) {
                thinking = null;
                // An interruption that came just after the answer must not hit what this thread does next.
                Thread.interrupted();
            }
        }
    }

    void drop() {
        if (proposal != null) {
            proposal = null;
            proposalDropped = true;
        }
    }
}
