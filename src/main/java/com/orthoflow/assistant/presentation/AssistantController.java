package com.orthoflow.assistant.presentation;

import com.orthoflow.assistant.application.AssistantException;
import com.orthoflow.assistant.application.AssistantException.Code;
import com.orthoflow.assistant.application.AssistantFiles;
import com.orthoflow.assistant.application.AssistantModel;
import com.orthoflow.assistant.application.AssistantService;
import com.orthoflow.assistant.application.Autonomy;
import com.orthoflow.assistant.infrastructure.AssistantStore;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.voice.application.dto.TranscriptionResponse;
import com.orthoflow.voice.application.service.SpeechToTextService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * The chat assistant for signed-in people ({@code /assistant}), and its settings for those who manage
 * the clinic's. Who may ask is decided by those settings, on top of the URL matrix.
 */
@RestController
@RequestMapping("/assistant")
@RequiredArgsConstructor
public class AssistantController {

    private final AssistantService assistant;
    private final AssistantStore store;
    private final AssistantModel model;
    private final SpeechToTextService speech;
    private final CurrentUserProvider currentUser;

    /** @param refusal why the assistant does not answer this person; null when it does */
    public record AssistantStatus(boolean available, Code refusal) {
    }

    public record AssistantConversationRef(@NotNull UUID conversationId) {
    }

    public record AssistantConfirm(@NotNull UUID conversationId, @NotNull String proposalId) {
    }

    public record AssistantScreenResult(@NotNull UUID conversationId, @NotNull String callId, String result) {
    }

    public record AssistantTranscript(String text) {
    }

    public record AssistantSettingsView(boolean configured, String model, boolean enabled, BigDecimal monthlyBudgetUsd,
                                        BigDecimal spentThisMonthUsd, Autonomy autonomy, List<AssistantStore.Member> members) {
    }

    /** @param autonomy left out: as it was */
    public record AssistantSettingsUpdate(@NotNull Boolean enabled,
                                          @NotNull @DecimalMin("0") @DecimalMax("10000") BigDecimal monthlyBudgetUsd,
                                          @NotNull List<UUID> userIds, Autonomy autonomy) {
    }

    @GetMapping("/status")
    public AssistantStatus status(HttpServletRequest http) {
        Code refusal = assistant.refusal(caller(http));
        return new AssistantStatus(refusal == null, refusal);
    }

    @PostMapping(value = "/ask", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter ask(@RequestBody AssistantService.Ask request, HttpServletRequest http, HttpServletResponse response) {
        return unbuffered(response, assistant.ask(caller(http), request));
    }

    @PostMapping(value = "/confirm", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter confirm(@Valid @RequestBody AssistantConfirm request, HttpServletRequest http, HttpServletResponse response) {
        return unbuffered(response, assistant.confirm(caller(http), request.conversationId(), request.proposalId()));
    }

    @PostMapping("/screen-result")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void screenResult(@Valid @RequestBody AssistantScreenResult request, HttpServletRequest http) {
        assistant.screenResult(caller(http), request.conversationId(), request.callId(), request.result());
    }

    @PostMapping("/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@Valid @RequestBody AssistantConversationRef request, HttpServletRequest http) {
        assistant.cancel(caller(http), request.conversationId());
    }

    @DeleteMapping("/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void forget(@PathVariable UUID id, HttpServletRequest http) {
        assistant.forget(caller(http), id);
    }

    /** A file attached in the chat box, named by its id in the next request. */
    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public AssistantFiles.Uploaded upload(@RequestPart("file") MultipartFile file, HttpServletRequest http) {
        return assistant.upload(caller(http), file);
    }

    /** What was said to the assistant, or dictated into its chat box. {@code language=auto}: whichever is spoken. The clip is not kept. */
    @PostMapping(value = "/transcribe", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AssistantTranscript transcribe(@RequestPart("audio") MultipartFile audio, @RequestParam(required = false) String language,
                                          HttpServletRequest http) {
        assistant.requireAccess(caller(http));
        TranscriptionResponse heard = speech.transcribe(audio, language, null);
        if (heard.error() != null) {
            throw new AssistantException(Code.MODEL_FAILED, "The recording could not be transcribed");
        }
        return new AssistantTranscript(heard.text() == null ? "" : heard.text());
    }

    @GetMapping("/settings")
    public AssistantSettingsView settings() {
        UUID practice = currentUser.requirePracticeId();
        AssistantStore.Settings s = store.settings(practice);
        return new AssistantSettingsView(model.configured(), model.modelName(), s.enabled(), s.monthlyBudgetUsd(),
                store.spentThisMonth(practice), s.autonomy(), store.members(practice));
    }

    @PutMapping("/settings")
    public AssistantSettingsView saveSettings(@Valid @RequestBody AssistantSettingsUpdate request) {
        if (request.userIds().contains(null)) {
            throw new ValidationException("userIds: an id is missing");
        }
        UUID practice = currentUser.requirePracticeId();
        store.save(practice, new AssistantStore.Settings(request.enabled(), request.monthlyBudgetUsd(), new LinkedHashSet<>(request.userIds()),
                request.autonomy() != null ? request.autonomy() : store.settings(practice).autonomy()), currentUser.requireUserId());
        return settings();
    }

    @ExceptionHandler(AssistantException.class)
    ProblemDetail refused(AssistantException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
        problem.setProperty("code", e.getCode());
        return problem;
    }

    /** Events must reach the browser as they are sent: a proxy in front is told not to hold them back. */
    private static SseEmitter unbuffered(HttpServletResponse response, SseEmitter emitter) {
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache, no-transform");
        return emitter;
    }

    private AssistantService.Caller caller(HttpServletRequest request) {
        AuthenticatedUser user = currentUser.require();
        String header = request.getHeader("Authorization");
        // The only way to sign in is a bearer token, so a signed-in request has one.
        return new AssistantService.Caller(user.practiceId(), user.id(), user.role(), header.substring("Bearer ".length()));
    }
}
