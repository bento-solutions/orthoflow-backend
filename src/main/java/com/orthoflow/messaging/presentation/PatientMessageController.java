package com.orthoflow.messaging.presentation;

import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.messaging.application.service.PatientWhatsAppService;
import com.orthoflow.messaging.application.service.PatientWhatsAppService.PatientMessageQueued;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** A WhatsApp message written by someone at the clinic to one patient. */
@RestController
@RequiredArgsConstructor
public class PatientMessageController {

    public record PatientText(@NotBlank @Size(max = 1000) String text) {
    }

    private final PatientWhatsAppService whatsApp;
    private final CurrentUserProvider currentUser;

    @PostMapping("/patients/{patientId}/messages")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PatientMessageQueued send(@PathVariable UUID patientId, @Valid @RequestBody PatientText request) {
        return whatsApp.sendText(currentUser.requirePracticeId(), patientId, request.text(), currentUser.requireUserId());
    }
}
