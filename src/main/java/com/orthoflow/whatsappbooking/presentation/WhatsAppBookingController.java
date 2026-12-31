package com.orthoflow.whatsappbooking.presentation;

import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.whatsappbooking.application.WhatsAppBookingSettings;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/settings/whatsapp-booking")
@RequiredArgsConstructor
public class WhatsAppBookingController {

    @Schema(name = "WhatsAppBookingSwitch")
    public record Switch(boolean enabled) {
    }

    private final WhatsAppBookingSettings settings;
    private final CurrentUserProvider currentUser;

    @GetMapping
    public WhatsAppBookingSettings.View whatsAppBooking() {
        return settings.get(currentUser.requirePracticeId());
    }

    @PutMapping
    public WhatsAppBookingSettings.View switchWhatsAppBooking(@RequestBody Switch request) {
        return settings.put(currentUser.requirePracticeId(), request.enabled());
    }
}
