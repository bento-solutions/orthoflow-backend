package com.orthoflow.assistant.application;

import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orthoflow.assistant.application.AssistantException.Code;
import com.orthoflow.assistant.application.Conversation.Call;
import com.orthoflow.assistant.application.Conversation.Proposal;
import com.orthoflow.assistant.infrastructure.AssistantStore;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.common.tenancy.Tenancy;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The chat assistant: a free-form request answered by a model that works with the app's own API, as
 * the person who asked (ported from the Bento CRM's).
 *
 * <p>A change always takes two steps. The model reads freely; a change it calls does not run, it is
 * checked and queued with its exact arguments. The reply shows what is queued, and only when the
 * person confirms (once, within {@link #PROPOSAL_TTL}) does the server run it, in order, exactly as
 * shown. The model is then told what each call returned.
 *
 * <p>Answers stream as server-sent events: {@code start}, {@code progress}, {@code screen},
 * {@code reply}, then {@code done} or {@code error}. Work runs off the request thread, which must not
 * touch JPA: with open-in-view its session, and the connection it holds, would last as long as the
 * stream.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantService {

    static final Duration PROPOSAL_TTL = Duration.ofMinutes(15);
    static final int MAX_REQUEST_CHARS = 8_000;
    /** More messages to patients than this in one hands-free request are confirmed, whatever the clinic allows. */
    static final int MAX_MESSAGES_ALONE = 2;
    /** How long the browser has to carry out a screen step. */
    private static final Duration SCREEN_WAIT = Duration.ofSeconds(40);
    /** The request's thread is still writing headers when the work starts. */
    private static final Duration HANDOVER = Duration.ofMillis(150);
    private static final String DISCARD = "changes_discard";
    private static final String DROPPED_RESULT = "(This result was dropped to keep the conversation short: call the tool again if you need it.)";
    private static final Pattern MARKDOWN = Pattern.compile("\\*\\*|__|`|^#{1,6}\\s+", Pattern.MULTILINE);

    private final AssistantModel model;
    private final AssistantTools tools;
    private final AssistantStore store;
    private final AssistantFiles files;
    private final AssistantProperties props;
    private final PracticeZone zones;
    private final Tenancy tenancy;
    private final ObjectMapper json;

    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "assistant-heartbeat");
        t.setDaemon(true);
        return t;
    });
    private final Map<UUID, Conversation> conversations = new ConcurrentHashMap<>();
    private final Set<UUID> busyUsers = ConcurrentHashMap.newKeySet();

    @PreDestroy
    void shutDown() {
        heartbeat.shutdownNow();
        runs.shutdownNow();
    }

    /** Who is asking, taken from the signed-in request before work moves to another thread. */
    public record Caller(UUID practiceId, UUID userId, String role, String token) {
        @Override
        public String toString() {
            return "Caller[" + userId + "]";
        }
    }

    /** @param handsFree spoken, and answered aloud: what the clinic allows runs without a confirmation ({@link Autonomy}) */
    @Schema(name = "AssistantAsk")
    public record Ask(String text, String lang, AssistantPrompts.Context context, UUID conversationId,
                      List<AssistantPrompts.Page> pages, String screen, List<String> fileIds, Boolean handsFree) {
    }

    // ── Access ──

    /** Null when the assistant answers this person, otherwise why it does not. */
    public Code refusal(Caller caller) {
        if (!model.configured()) return Code.NOT_SET_UP;
        AssistantStore.Settings settings = store.settings(caller.practiceId());
        if (!settings.enabled()) return Code.OFF;
        if (!settings.userIds().contains(caller.userId())) return Code.NOT_ALLOWED;
        return store.spentThisMonth(caller.practiceId()).compareTo(settings.monthlyBudgetUsd()) >= 0 ? Code.BUDGET_REACHED : null;
    }

    /**
     * One call to the model on the clinic's behalf, with nobody signed in: no conversation, no access to
     * the app's data, no change. It counts against the clinic's budget like any request. The feature that
     * calls it has its own switch, so the assistant's does not matter here.
     */
    public JsonNode completeForClinic(UUID practiceId, String kind, ArrayNode messages, ArrayNode definitions) {
        if (!model.configured()) {
            throw new AssistantException(Code.NOT_SET_UP, "The assistant is not set up on this server");
        }
        if (store.spentThisMonth(practiceId).compareTo(store.settings(practiceId).monthlyBudgetUsd()) >= 0) {
            throw new AssistantException(Code.BUDGET_REACHED, "This month's budget for the assistant is used up");
        }
        JsonNode completion = model.complete(messages, definitions);
        recordUsage(new Caller(practiceId, null, null, null), kind, completion);
        return completion;
    }

    public void requireAccess(Caller caller) {
        Code refusal = refusal(caller);
        if (refusal != null) {
            throw new AssistantException(refusal, switch (refusal) {
                case NOT_SET_UP -> "The assistant is not set up on this server";
                case OFF -> "The assistant is switched off for this clinic";
                case NOT_ALLOWED -> "You do not have access to the assistant: ask an administrator";
                default -> "This month's budget for the assistant is used up";
            });
        }
    }

    // ── Requests ──

    public AssistantFiles.Uploaded upload(Caller caller, MultipartFile file) {
        requireAccess(caller);
        return files.upload(caller.practiceId(), caller.userId(), file);
    }

    public SseEmitter ask(Caller caller, Ask request) {
        String said = request.text() == null ? "" : request.text().trim();
        boolean attached = request.fileIds() != null && !request.fileIds().isEmpty();
        if ((said.isEmpty() && !attached) || said.length() > MAX_REQUEST_CHARS) {
            throw new AssistantException(Code.BAD_REQUEST, "Write something, at most " + MAX_REQUEST_CHARS + " characters");
        }
        requireAccess(caller);
        requireFree(caller);
        if (attached) files.check(caller.practiceId(), caller.userId(), request.fileIds());
        Conversation existing = conversation(caller, request.conversationId());
        Conversation c = existing != null ? existing : open(caller, request.lang());
        return start(caller, c, emitter -> {
            if (request.lang() != null && !request.lang().equals(c.lang)) {
                c.lang = request.lang();
                c.messages.set(0, message("system", AssistantPrompts.system(c.lang)));
            }
            // Asking something else drops a change that was waiting: it is never run later by surprise.
            c.drop();
            c.handsFree = Boolean.TRUE.equals(request.handsFree());
            String attachments = "";
            if (attached) {
                send(emitter, "progress", Map.of("tool", ToolCatalogue.FILES_READ));
                attachments = "\n" + files.describe(caller, request.fileIds());
            }
            trim(c);
            List<AssistantPrompts.Page> pages = c.pagesSent ? List.of() : AssistantPrompts.pages(request.pages());
            String prompt = (c.proposalDropped ? AssistantPrompts.NOT_CONFIRMED : "")
                    + (c.handsFree ? AssistantPrompts.HANDS_FREE : "")
                    + AssistantPrompts.request(said.isEmpty() ? AssistantPrompts.texts(c.lang).filesOnly() : said,
                    ZonedDateTime.now(zone(caller)), caller.role(), request.context(), pages, request.screen()) + attachments;
            c.proposalDropped = false;
            Turn turn = turn(caller, c, prompt, "ask", emitter);
            if (!pages.isEmpty()) c.pagesSent = true;
            if (c.handsFree && runsAlone(caller, turn.queued())) {
                c.requireRunning();
                Proposal allowed = new Proposal(UUID.randomUUID().toString(), "", List.copyOf(turn.queued()), Instant.now());
                Applied applied = apply(caller, c, allowed, emitter);
                reply(caller, emitter, c, told(caller, c, applied, AssistantPrompts.RAN_ALONE, emitter), applied.results(), allowed);
                return Map.of("changed", applied.changed());
            }
            reply(caller, emitter, c, turn, List.of(), null);
            return Map.of("changed", List.of());
        });
    }

    public SseEmitter confirm(Caller caller, UUID conversationId, String proposalId) {
        requireAccess(caller);
        Conversation c = conversation(caller, conversationId);
        Proposal proposal = c == null ? null : c.proposal;
        if (proposal == null || !proposal.id().equals(proposalId) || proposal.at().plus(PROPOSAL_TTL).isBefore(Instant.now())) {
            if (c != null) c.drop();
            throw new AssistantException(Code.PROPOSAL_EXPIRED, "That proposal has expired or was already used: ask again");
        }
        return start(caller, c, emitter -> {
            // Taken here, where this person's only running request is: two clicks cannot both have it.
            if (c.proposal != proposal) {
                throw new AssistantException(Code.PROPOSAL_EXPIRED, "That proposal was already used: ask again");
            }
            c.proposal = null;
            Applied applied = apply(caller, c, proposal, emitter);
            reply(caller, emitter, c, told(caller, c, applied, AssistantPrompts.CONFIRMED, emitter), applied.results(), null);
            return Map.of("changed", applied.changed());
        });
    }

    /** Whether the clinic lets a hands-free request make all of these changes without asking. One that needs asking holds them all. */
    private boolean runsAlone(Caller caller, List<Call> queued) {
        if (queued.isEmpty()) return false;
        Autonomy allowed = store.settings(caller.practiceId()).autonomy();
        return queued.stream().allMatch(call -> tools.runsAlone(call.tool(), call.arguments(), allowed))
                && queued.stream().filter(call -> tools.reachesPatient(call.tool())).count() <= MAX_MESSAGES_ALONE;
    }

    /** What the model says once changes ran. They are made whatever happens to it: the person is told so, not shown an error. */
    private Turn told(Caller caller, Conversation c, Applied applied, String how, SseEmitter emitter) {
        try {
            return turn(caller, c, AssistantPrompts.ran(how, applied.told(), applied.allDone()), "confirm", emitter);
        } catch (AssistantException e) {
            log.warn("Assistant could not summarize a change: {}", e.getMessage());
            AssistantPrompts.Texts texts = AssistantPrompts.texts(c.lang);
            Turn turn = new Turn(applied.allDone() ? texts.done() : texts.notAllDone(), List.of());
            repair(c);
            c.messages.add(message("assistant", turn.text()));
            return turn;
        }
    }

    /** Drops what waits for confirmation and stops a running request at once, or after the change being written. */
    public void cancel(Caller caller, UUID conversationId) {
        Conversation c = conversation(caller, conversationId);
        if (c == null) return;
        c.stop();
        if (!busyUsers.contains(caller.userId())) {
            c.drop();
            save(c);
        }
    }

    /** Forgets a conversation: the person started a new one. */
    public void forget(Caller caller, UUID conversationId) {
        Conversation c = conversation(caller, conversationId);
        if (c == null || busyUsers.contains(caller.userId())) return;
        conversations.remove(c.id);
        store.deleteConversation(c.id, c.practiceId, c.userId);
    }

    /** The browser's answer to a screen step: what it did and the new screen. */
    public void screenResult(Caller caller, UUID conversationId, String callId, String result) {
        Conversation c = conversation(caller, conversationId);
        CompletableFuture<String> waiting = c == null || callId == null ? null : c.screenCalls.get(callId);
        if (waiting == null) {
            throw new AssistantException(Code.NOT_WAITING, "No screen step is waiting for this answer");
        }
        waiting.complete(cut(result, 30_000));
    }

    // ── Replies ──

    /** @param ran changes made without a confirmation: shown with their values, like those that wait for one */
    private void reply(Caller caller, SseEmitter emitter, Conversation c, Turn turn, List<Map<String, Object>> results, Proposal ran) {
        String text = MARKDOWN.matcher(turn.text()).replaceAll("").replaceAll("\n{3,}", "\n\n").trim();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("conversationId", c.id);
        if (!turn.queued().isEmpty()) {
            if (text.isEmpty()) text = AssistantPrompts.texts(c.lang).confirm();
            c.proposal = new Proposal(UUID.randomUUID().toString(), text, List.copyOf(turn.queued()), Instant.now());
            out.put("proposal", view(caller, c, c.proposal));
        }
        out.put("text", text);
        if (!results.isEmpty()) out.put("results", results);
        if (ran != null) out.put("ran", view(caller, c, ran));
        send(emitter, "reply", out);
    }

    /** What the person is asked to confirm: each change, its values, and who or what the ids in them are. */
    private Map<String, Object> view(Caller caller, Conversation c, Proposal proposal) {
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Call call : proposal.calls()) {
            Map<String, String> names = new LinkedHashMap<>();
            name(caller, c, "", call.arguments(), names);
            steps.add(Map.of("tool", call.tool(), "arguments", call.arguments(), "names", names));
        }
        return Map.of("id", proposal.id(), "steps", steps);
    }

    private void name(Caller caller, Conversation c, String field, JsonNode value, Map<String, String> names) {
        if (value.isObject()) {
            value.fields().forEachRemaining(e -> name(caller, c, e.getKey(), e.getValue(), names));
        } else if (value.isArray()) {
            value.forEach(v -> name(caller, c, field, v, names));
        } else if (value.isTextual() && RecordNames.isId(value.asText())) {
            String id = value.asText();
            // The patient open on the screen may never have been read: who it is matters most here.
            if (c.names.get(id) == null && field.startsWith("patientId")) {
                c.names.learn(tools.call("patients_get", json.createObjectNode().put("id", id), caller.token(), zone(caller)).value());
            }
            if (c.names.get(id) != null) names.put(id, c.names.get(id));
        }
    }

    // ── Confirmed changes ──

    /**
     * @param told    what the model is told about each call
     * @param results what the screen shows about each: tool, ok and, when it failed, why
     */
    private record Applied(List<String> told, List<Map<String, Object>> results, List<String> changed, boolean allDone) {
    }

    /** Runs the calls in order, exactly as shown. One that fails stops the rest, which usually builds on it. */
    private Applied apply(Caller caller, Conversation c, Proposal proposal, SseEmitter emitter) {
        List<String> told = new ArrayList<>();
        List<Map<String, Object>> results = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        List<JsonNode> values = new ArrayList<>();
        String stopped = null;
        for (Call call : proposal.calls()) {
            if (stopped == null && c.stoppedByPerson()) stopped = "the person stopped it";
            if (stopped != null) {
                told.add(call.tool() + ": NOT RUN (" + stopped + ")");
                results.add(Map.of("tool", call.tool(), "ok", false, "skipped", true));
                continue;
            }
            send(emitter, "progress", Map.of("tool", call.tool()));
            AssistantTools.Result r;
            try {
                r = tools.call(call.tool(), resolve(call.arguments(), values), caller.token(), zone(caller));
            } catch (UnresolvedReference e) {
                r = AssistantTools.Result.error(e.getMessage());
            }
            values.add(r.value());
            c.names.learn(r.value());
            if (r.ok()) {
                changed.add(call.tool());
                told.add(call.tool() + ": done. Returned " + cut(r.content(), 4_000));
                results.add(Map.of("tool", call.tool(), "ok", true));
            } else {
                stopped = "an earlier change failed";
                told.add(call.tool() + ": FAILED. " + r.content());
                results.add(Map.of("tool", call.tool(), "ok", false, "message", cut(r.content().replaceFirst("^Error: ", ""), 300)));
            }
        }
        return new Applied(told, results, changed, stopped == null);
    }

    private static final class UnresolvedReference extends RuntimeException {
        UnresolvedReference(String message) {
            super(message);
        }
    }

    /** The arguments with every "$N.field" swapped for that field of what change N returned. */
    private JsonNode resolve(JsonNode value, List<JsonNode> earlier) {
        if (value.isTextual()) {
            Matcher m = ToolSchemas.REFERENCE.matcher(value.asText());
            if (!m.matches()) return value;
            int n = Integer.parseInt(m.group(1));
            JsonNode found = n >= 1 && n <= earlier.size() ? earlier.get(n - 1) : null;
            String path = m.group(2) == null ? "id" : m.group(2);
            for (String part : path.split("\\.")) {
                if (found == null) break;
                found = found.isArray() && part.matches("\\d+") ? found.get(Integer.parseInt(part)) : found.get(part);
            }
            if (found == null || !found.isValueNode() || found.isNull()) {
                throw new UnresolvedReference("step " + n + " returned no \"" + path + "\" to use here");
            }
            return found;
        }
        if (value.isArray()) {
            ArrayNode copy = json.createArrayNode();
            value.forEach(v -> copy.add(resolve(v, earlier)));
            return copy;
        }
        if (value.isObject()) {
            ObjectNode copy = json.createObjectNode();
            value.fields().forEachRemaining(e -> copy.set(e.getKey(), resolve(e.getValue(), earlier)));
            return copy;
        }
        return value;
    }

    private ZoneId zone(Caller caller) {
        return tenancy.callAs(caller.practiceId(), () -> zones.of(caller.practiceId()));
    }

    /** A change the model called: checked, then kept for the person. Returns what the model is told. */
    private String queue(Caller caller, List<Call> queued, String name, String argumentsJson) {
        JsonNode arguments;
        try {
            arguments = argumentsJson.isBlank() ? json.createObjectNode() : json.readTree(argumentsJson);
        } catch (IOException e) {
            return "Error: not queued, the arguments were not valid JSON";
        }
        String wrong = tools.check(name, arguments);
        if (wrong == null) wrong = badReference(arguments, queued.size());
        ZoneId zone = zone(caller);
        if (wrong == null) wrong = AssistantTools.wrongOffset(arguments, zone);
        if (wrong == null) wrong = tools.inThePast(name, arguments, ZonedDateTime.now(zone));
        if (wrong != null) return "Error: not queued, " + wrong + ". Call it again with the right arguments.";
        if (queued.size() >= props.getMaxQueuedCalls()) {
            return "Error: not queued, " + props.getMaxQueuedCalls() + " changes are already waiting. Reply now so the person can confirm them, then go on.";
        }
        queued.add(new Call(name, arguments));
        return "Queued as step " + queued.size() + ": nothing is written yet. It runs, exactly as given, when the person confirms. "
                + "A later call can use what it creates with \"$" + queued.size() + ".id\".";
    }

    private static String badReference(JsonNode value, int queuedBefore) {
        if (value.isTextual()) {
            Matcher m = ToolSchemas.REFERENCE.matcher(value.asText());
            if (!m.matches()) return null;
            int n = Integer.parseInt(m.group(1));
            return n >= 1 && n <= queuedBefore ? null : "\"" + value.asText() + "\" points at step " + n + ", but "
                    + (queuedBefore == 0 ? "nothing is queued yet" : "only steps 1 to " + queuedBefore + " are queued");
        }
        for (JsonNode child : value) {
            String wrong = badReference(child, queuedBefore);
            if (wrong != null) return wrong;
        }
        return null;
    }

    // ── The loop ──

    private record Turn(String text, List<Call> queued) {
    }

    private Turn turn(Caller caller, Conversation c, String prompt, String kind, SseEmitter emitter) {
        if (prompt.contains(AssistantPrompts.SCREEN_OPEN)) forgetOlderScreens(c);
        c.messages.add(message("user", prompt));
        ArrayNode definitions = definitions();
        List<Call> queued = new ArrayList<>();
        Instant deadline = Instant.now().plus(Duration.ofMinutes(props.getRequestMinutes())).minusSeconds(props.getTimeoutSeconds());
        for (int step = 0; step < props.getMaxSteps(); step++) {
            c.requireRunning();
            if (step > 0 && Instant.now().isAfter(deadline)) {
                return closing(caller, c, kind, definitions, queued, "This is taking too long: stop here.");
            }
            if (step > 0 && step % 8 == 0 && refusal(caller) == Code.BUDGET_REACHED) {
                return closing(caller, c, kind, definitions, queued, "This month's budget for the assistant is used up: stop here.");
            }
            shrink(c);
            JsonNode answer = complete(caller, c, kind, definitions);
            JsonNode calls = answer.path("tool_calls");
            if (!calls.isArray() || calls.isEmpty()) {
                return new Turn(answer.path("content").asText(""), queued);
            }
            for (JsonNode call : calls) {
                c.requireRunning();
                c.messages.add(toolMessage(call, run(caller, c, queued, emitter,
                        call.path("function").path("name").asText(""), call.path("function").path("arguments").asText(""))));
            }
        }
        return closing(caller, c, kind, definitions, queued, "You have used all the steps this request may take: stop here.");
    }

    private String run(Caller caller, Conversation c, List<Call> queued, SseEmitter emitter, String name, String arguments) {
        if (ScreenTools.NAMES.contains(name)) {
            send(emitter, "progress", Map.of("tool", name));
            forgetOlderScreens(c);
            return onScreen(c, emitter, name, arguments.isBlank() ? "{}" : arguments);
        }
        if (DISCARD.equals(name)) {
            int dropped = queued.size();
            queued.clear();
            return dropped == 0 ? "Nothing was queued." : "The " + dropped + " queued changes were discarded; nothing was written. "
                    + "Queue the right ones again; step numbers start again at 1.";
        }
        if (tools.writes(name)) return queue(caller, queued, name, arguments);
        send(emitter, "progress", Map.of("tool", name));
        if (ToolCatalogue.FILES_READ.equals(name)) {
            try {
                JsonNode a = json.readTree(arguments);
                return files.read(caller, a.path("fileId").asText(""), a.path("fromChar").asInt(0));
            } catch (IOException e) {
                return "Error: the arguments were not valid JSON";
            }
        }
        AssistantTools.Result result = tools.call(name, arguments, caller.token(), zone(caller));
        c.names.learn(result.value());
        return result.content();
    }

    private ArrayNode definitions() {
        ArrayNode out = tools.definitions();
        ObjectNode file = out.addObject().put("type", "function").putObject("function").put("name", ToolCatalogue.FILES_READ)
                .put("description", "Read a file's text: one attached in the chat, or a document in a patient's file. Long files come in parts.")
                .putObject("parameters").put("type", "object");
        file.putArray("required").add("fileId");
        ObjectNode fields = file.putObject("properties");
        fields.putObject("fileId").put("type", "string").put("format", "uuid");
        fields.putObject("fromChar").put("type", "integer").put("description", "Where to read on from; 0 at first");
        ScreenTools.addTo(out, json);
        out.addObject().put("type", "function").putObject("function").put("name", DISCARD)
                .put("description", "Discard every change queued so far in this request (nothing was written yet), to queue the right ones again.")
                .putObject("parameters").put("type", "object").putObject("properties");
        return out;
    }

    /** One model call. Its message is kept whole: vendors want its reasoning and tool calls back. */
    private JsonNode complete(Caller caller, Conversation c, String kind, ArrayNode definitions) {
        JsonNode completion = c.whileThinking(() -> model.complete(c.messages, definitions));
        recordUsage(caller, kind, completion);
        JsonNode answer = completion.path("choices").path(0).path("message");
        if (answer.isMissingNode()) {
            throw new AssistantException(Code.MODEL_FAILED, "The AI service gave an empty answer");
        }
        ObjectNode kept = json.createObjectNode().put("role", "assistant");
        kept.set("content", answer.path("content").isMissingNode() ? json.nullNode() : answer.get("content"));
        if (answer.hasNonNull("reasoning_content")) kept.set("reasoning_content", answer.get("reasoning_content"));
        if (answer.path("tool_calls").isArray() && !answer.get("tool_calls").isEmpty()) kept.set("tool_calls", answer.get("tool_calls"));
        c.messages.add(kept);
        return answer;
    }

    /**
     * Out of steps, time or budget: one last call, told to use no tool, says where things stand. What
     * was queued is still offered for confirmation.
     */
    private Turn closing(Caller caller, Conversation c, String kind, ArrayNode definitions, List<Call> queued, String why) {
        c.messages.add(message("user", "[" + why + " Do not call any tool. Say in a few lines what you did, what is left, "
                + "and what the person should ask next to finish. Changes you queued are still shown for confirmation.]"));
        try {
            JsonNode answer = complete(caller, c, kind, definitions);
            for (JsonNode call : answer.path("tool_calls")) {
                c.messages.add(toolMessage(call, "Error: not run, the request was stopped"));
            }
            String text = answer.path("content").asText("");
            if (!text.isBlank() && answer.path("tool_calls").isEmpty()) return new Turn(text, queued);
        } catch (AssistantException e) {
            if (e.getCode() == Code.STOPPED) throw e;
            log.warn("Assistant could not close a long request: {}", e.getMessage());
        }
        String fallback = AssistantPrompts.texts(c.lang).stoppedEarly();
        c.messages.add(message("assistant", fallback));
        return new Turn(fallback, queued);
    }

    /** Hands a step to the browser and waits for the new screen, or for the person to stop. */
    private String onScreen(Conversation c, SseEmitter emitter, String tool, String arguments) {
        String callId = UUID.randomUUID().toString();
        CompletableFuture<String> answer = new CompletableFuture<>();
        c.screenCalls.put(callId, answer);
        try {
            c.requireRunning();
            send(emitter, "screen", Map.of("callId", callId, "tool", tool, "arguments", arguments));
            String result = answer.get(SCREEN_WAIT.toMillis(), TimeUnit.MILLISECONDS);
            c.requireRunning();
            return result;
        } catch (TimeoutException e) {
            return "Error: the screen did not answer in time";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssistantException(Code.STOPPED, "Stopped", e);
        } catch (ExecutionException e) {
            return "Error: the screen step failed";
        } finally {
            c.screenCalls.remove(callId);
        }
    }

    // ── What the model keeps of a long conversation ──

    /** Only the latest screen is worth the model's attention, and its price. */
    private void forgetOlderScreens(Conversation c) {
        for (JsonNode node : c.messages) {
            ObjectNode m = (ObjectNode) node;
            String content = m.path("content").asText("");
            if (m.path("role").asText().equals("user")) {
                int open = content.indexOf(AssistantPrompts.SCREEN_OPEN);
                int close = open < 0 ? -1 : content.indexOf(AssistantPrompts.SCREEN_CLOSE, open);
                if (close > open) {
                    m.put("content", content.substring(0, open) + AssistantPrompts.OLDER_SCREEN
                            + content.substring(close + AssistantPrompts.SCREEN_CLOSE.length()));
                }
            } else if (m.path("role").asText().equals("tool") && content.startsWith("{") && content.contains("\"screen\"")) {
                try {
                    if (json.readTree(content) instanceof ObjectNode o && o.path("screen").isTextual()) {
                        o.put("screen", AssistantPrompts.OLDER_SCREEN);
                        m.put("content", o.toString());
                    }
                } catch (IOException e) {
                    // Cut mid-way, so no longer JSON: its screen goes with the cut.
                    m.put("content", cut(content, 600) + AssistantPrompts.OLDER_SCREEN);
                }
            }
        }
    }

    /** Within one long request, the results of its earliest steps go once the conversation outgrows the cap. */
    private void shrink(Conversation c) {
        int size = 0;
        for (JsonNode m : c.messages) size += m.path("content").asText("").length();
        for (int i = 1; i < c.messages.size() - 6 && size > props.getMaxHistoryChars(); i++) {
            ObjectNode m = (ObjectNode) c.messages.get(i);
            int length = m.path("content").asText("").length();
            if (!m.path("role").asText().equals("tool") || length <= DROPPED_RESULT.length() + 200) continue;
            m.put("content", DROPPED_RESULT);
            size -= length - DROPPED_RESULT.length();
        }
    }

    /** A conversation past the cap drops its oldest exchanges, whole, keeping the rules and the latest ones. */
    private void trim(Conversation c) {
        int size = 0;
        for (JsonNode m : c.messages) size += m.toString().length();
        if (size <= props.getMaxHistoryChars()) return;
        List<Integer> starts = new ArrayList<>();
        for (int i = 1; i < c.messages.size(); i++) {
            if (c.messages.get(i).path("role").asText().equals("user")) starts.add(i);
        }
        int dropTo = 1;
        for (int k = 1; k < starts.size() && size > props.getMaxHistoryChars() / 2; k++) {
            for (int i = dropTo; i < starts.get(k); i++) size -= c.messages.get(i).toString().length();
            dropTo = starts.get(k);
        }
        // One endless exchange cannot be cut cleanly, so it starts over.
        if (starts.size() <= 1) dropTo = c.messages.size();
        for (int i = dropTo - 1; i >= 1; i--) c.messages.remove(i);
        c.pagesSent = false;
        c.messages.insert(1, message("user", "[Earlier parts of this conversation were dropped to keep it short. Read data again with the tools rather than relying on them.]"));
        c.messages.insert(2, message("assistant", "Understood."));
    }

    /**
     * A request stopped mid-step can leave tool calls with no answer, which vendors refuse at the next
     * request: each gets one, and the next request starts after an answer.
     */
    private void repair(Conversation c) {
        Set<String> answered = new HashSet<>();
        for (JsonNode m : c.messages) {
            if (m.path("role").asText().equals("tool")) answered.add(m.path("tool_call_id").asText());
        }
        for (int i = 0; i < c.messages.size(); i++) {
            JsonNode m = c.messages.get(i);
            if (!m.path("tool_calls").isArray()) continue;
            int at = i + 1;
            while (at < c.messages.size() && c.messages.get(at).path("role").asText().equals("tool")) at++;
            for (JsonNode call : m.path("tool_calls")) {
                if (answered.add(call.path("id").asText(""))) {
                    c.messages.insert(at++, toolMessage(call, "Error: not run, the request was stopped"));
                }
            }
        }
        String last = c.messages.get(c.messages.size() - 1).path("role").asText();
        if (last.equals("tool") || last.equals("user")) {
            c.messages.add(message("assistant", "(Stopped before finishing.)"));
        }
    }

    // ── Cost ──

    private void recordUsage(Caller caller, String kind, JsonNode completion) {
        JsonNode usage = completion.path("usage");
        int prompt = usage.path("prompt_tokens").asInt(0);
        int hit = usage.has("prompt_cache_hit_tokens") ? usage.path("prompt_cache_hit_tokens").asInt(0)
                : usage.path("prompt_tokens_details").path("cached_tokens").asInt(0);
        int miss = Math.max(0, prompt - hit);
        int output = usage.path("completion_tokens").asInt(0);
        try {
            store.record(caller.practiceId(), new AssistantStore.Usage(caller.userId(), kind, model.modelName(), prompt, hit, output,
                    cost(miss, hit, output, ZonedDateTime.now())));
        } catch (RuntimeException e) {
            log.warn("Could not record assistant usage", e);
        }
    }

    BigDecimal cost(int inputMiss, int inputHit, int output, ZonedDateTime when) {
        BigDecimal cost = props.getPriceInputMiss().multiply(BigDecimal.valueOf(inputMiss))
                .add(props.getPriceInputHit().multiply(BigDecimal.valueOf(inputHit)))
                .add(props.getPriceOutput().multiply(BigDecimal.valueOf(output)));
        if (!props.isPeak(when)) cost = cost.multiply(props.getOffPeakFactor());
        return cost.divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
    }

    // ── Plumbing ──

    /** A request's work; returns what the closing {@code done} event carries. */
    private interface Work {
        Map<String, Object> run(SseEmitter emitter);
    }

    private void requireFree(Caller caller) {
        if (busyUsers.contains(caller.userId())) throw busy();
    }

    private static AssistantException busy() {
        return new AssistantException(Code.BUSY, "The assistant is still on your previous request");
    }

    /** One request at a time per person. */
    private SseEmitter start(Caller caller, Conversation c, Work work) {
        if (!busyUsers.add(caller.userId())) {
            throw busy();
        }
        c.begin();
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(props.getRequestMinutes()).toMillis());
        // A line every few seconds: a proxy never sees the stream go quiet while the model thinks.
        ScheduledFuture<?> beat = heartbeat.scheduleAtFixedRate(() -> {
            try {
                emitter.send(SseEmitter.event().comment("working"));
            } catch (IOException | IllegalStateException e) {
                c.browserGone();
            }
        }, 10, 10, TimeUnit.SECONDS);
        emitter.onTimeout(c::browserGone);
        emitter.onError(e -> c.browserGone());
        // Sent before the emitter is handed back: Spring holds it and writes it on the request's thread.
        send(emitter, "start", Map.of("conversationId", c.id));
        runs.submit(() -> {
            String event = "done";
            Map<String, Object> data;
            try {
                Thread.sleep(HANDOVER.toMillis());
                data = work.run(emitter);
            } catch (AssistantException e) {
                if (e.getCode() != Code.STOPPED) log.warn("Assistant request failed: {} {}", e.getCode(), e.getMessage());
                event = "error";
                data = Map.of("code", e.getCode(), "message", e.getMessage());
            } catch (InterruptedException e) {
                event = "error";
                data = Map.of("code", Code.STOPPED, "message", "Stopped");
            } catch (RuntimeException e) {
                log.error("Assistant request failed", e);
                event = "error";
                data = Map.of("code", Code.FAILED, "message", "The assistant could not finish this request");
            }
            beat.cancel(false);
            try {
                c.lastUsed = Instant.now();
                repair(c);
                save(c);
            } finally {
                // Only once the conversation is saved and the person free to ask again does the stream end.
                busyUsers.remove(caller.userId());
                send(emitter, event, data);
                emitter.complete();
            }
        });
        return emitter;
    }

    private Conversation open(Caller caller, String lang) {
        ArrayNode messages = json.createArrayNode();
        messages.add(message("system", AssistantPrompts.system(lang)));
        Conversation c = new Conversation(UUID.randomUUID(), caller.practiceId(), caller.userId(), lang, messages);
        conversations.put(c.id, c);
        return c;
    }

    /** One of this person's own conversations, or null. */
    private Conversation conversation(Caller caller, UUID id) {
        // Out of memory after a quiet hour; the database keeps it for the full idle time.
        Instant cold = Instant.now().minus(Duration.ofMinutes(Math.min(60, props.getConversationMinutes())));
        conversations.values().removeIf(c -> c.lastUsed.isBefore(cold) && !busyUsers.contains(c.userId));
        if (id == null) return null;
        Conversation c = conversations.get(id);
        if (c == null) {
            c = load(id, caller);
            if (c != null) {
                Conversation raced = conversations.putIfAbsent(id, c);
                if (raced != null) c = raced;
            }
        }
        return c != null && c.userId.equals(caller.userId()) && c.practiceId.equals(caller.practiceId()) ? c : null;
    }

    private Conversation load(UUID id, Caller caller) {
        try {
            AssistantStore.SavedConversation saved = store.loadConversation(id, caller.practiceId(), caller.userId());
            if (saved == null || saved.lastUsed().isBefore(idleSince())) return null;
            JsonNode state = json.readTree(saved.state());
            if (state.path("version").asInt(0) != AssistantPrompts.VERSION) return null;
            if (!(json.readTree(saved.messages()) instanceof ArrayNode messages) || messages.isEmpty()) return null;
            Conversation c = new Conversation(saved.id(), saved.practiceId(), saved.userId(), state.path("lang").asText(null), messages);
            c.lastUsed = saved.lastUsed();
            c.pagesSent = state.path("pagesSent").asBoolean(false);
            c.proposalDropped = state.path("proposalDropped").asBoolean(false);
            state.path("names").fields().forEachRemaining(e -> c.names.put(e.getKey(), e.getValue().asText()));
            JsonNode proposal = state.path("proposal");
            if (proposal.isObject()) {
                List<Call> calls = new ArrayList<>();
                proposal.path("calls").forEach(call -> calls.add(new Call(call.path("tool").asText(""), call.get("arguments"))));
                if (calls.stream().allMatch(call -> tools.writes(call.tool()) && call.arguments() != null)) {
                    c.proposal = new Proposal(proposal.path("id").asText(), proposal.path("summary").asText(""), calls,
                            Instant.parse(proposal.path("at").asText()));
                }
            }
            return c;
        } catch (Exception e) {
            log.warn("Could not load assistant conversation {}: {}", id, e.getMessage());
            return null;
        }
    }

    private void save(Conversation c) {
        try {
            ObjectNode state = json.createObjectNode();
            state.put("version", AssistantPrompts.VERSION);
            state.put("lang", c.lang);
            state.put("pagesSent", c.pagesSent);
            state.put("proposalDropped", c.proposalDropped);
            state.set("names", json.valueToTree(c.names.all()));
            Proposal proposal = c.proposal;
            if (proposal != null) {
                ObjectNode p = state.putObject("proposal").put("id", proposal.id()).put("summary", proposal.summary())
                        .put("at", proposal.at().toString());
                ArrayNode calls = p.putArray("calls");
                proposal.calls().forEach(call -> calls.addObject().put("tool", call.tool()).set("arguments", call.arguments()));
            }
            store.saveConversation(new AssistantStore.SavedConversation(c.id, c.practiceId, c.userId,
                    c.messages.toString(), state.toString(), c.lastUsed));
        } catch (RuntimeException e) {
            log.warn("Could not save assistant conversation {}: {}", c.id, e.getMessage());
        }
    }

    private Instant idleSince() {
        return Instant.now().minus(Duration.ofMinutes(props.getConversationMinutes()));
    }

    /** Conversations nobody came back to, and the files attached in them, are deleted. */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    public void deleteIdle() {
        try {
            store.deleteConversationsIdleSince(idleSince());
            files.deleteBefore(idleSince());
        } catch (RuntimeException e) {
            log.warn("Could not delete idle assistant conversations: {}", e.getMessage());
        }
    }

    /** For tests: the id of the conversation most recently opened. */
    UUID latestConversation() {
        return conversations.values().stream().max(java.util.Comparator.comparing(c -> c.lastUsed)).orElseThrow().id;
    }

    /** For tests: forgets what is in memory, as a restart does. */
    void forgetCached() {
        conversations.clear();
    }

    private ObjectNode message(String role, String content) {
        return json.createObjectNode().put("role", role).put("content", content);
    }

    private ObjectNode toolMessage(JsonNode call, String content) {
        return json.createObjectNode().put("role", "tool").put("tool_call_id", call.path("id").asText("")).put("content", content);
    }

    private static String cut(String s, int max) {
        return s == null ? "" : s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(json.writeValueAsString(data)));
        } catch (IOException | IllegalStateException e) {
            // The browser went away: confirmed changes still finish, nothing more is sent.
        }
    }
}
