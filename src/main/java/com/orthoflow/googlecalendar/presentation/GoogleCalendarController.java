package com.orthoflow.googlecalendar.presentation;

import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarCallback;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarConsent;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarOptions;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarStatus;
import com.orthoflow.googlecalendar.application.GoogleCalendarService;
import com.orthoflow.googlecalendar.application.GoogleLinkException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The signed-in person's own Google Calendar. Under {@code /me}: nobody links, reads or unlinks someone else's. Who may
 * link at all is checked in the service, because it depends on the practitioner record as much as on the role.
 */
@RestController
@RequestMapping("/me/google-calendar")
@RequiredArgsConstructor
public class GoogleCalendarController {

    private final GoogleCalendarService service;

    @GetMapping
    public GoogleCalendarStatus googleCalendar() {
        return service.status();
    }

    /** Google's own sign-in and consent page, for the browser to go to. */
    @GetMapping("/consent")
    public GoogleCalendarConsent consent(@RequestParam(required = false) UUID practitionerId) {
        return new GoogleCalendarConsent(service.consentUrl(practitionerId));
    }

    @PostMapping("/callback")
    public GoogleCalendarStatus callback(@Valid @RequestBody GoogleCalendarCallback request) {
        return service.link(request.code(), request.state());
    }

    @PutMapping
    public GoogleCalendarStatus options(@Valid @RequestBody GoogleCalendarOptions request) {
        return service.changeOptions(request);
    }

    @PostMapping("/sync")
    public GoogleCalendarStatus syncNow() {
        return service.syncNow();
    }

    @DeleteMapping
    public GoogleCalendarStatus unlink() {
        return service.unlink();
    }

    @ExceptionHandler(GoogleLinkException.class)
    ProblemDetail refused(GoogleLinkException e) {
        HttpStatus status = switch (e.problem()) {
            case NOT_ALLOWED -> HttpStatus.FORBIDDEN;
            case UNREACHABLE -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.CONFLICT;
        };
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setProperty("code", e.problem().name());
        return problem;
    }
}
