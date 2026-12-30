package com.orthoflow.booking.application.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.scheduling.application.dto.AppointmentResponse;
import jakarta.validation.constraints.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class BookingDtos {

    private BookingDtos() {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "BookingSettings")
    public record Settings(boolean enabled, @Min(0) int leadTimeHours, @Min(1) @Max(365) int maxDaysAhead,
                           @Min(5) @Max(60) int slotStepMinutes, boolean autoConfirm) {
    }

    // ── Public side ──
    public record PublicType(UUID id, String nameFr, String nameEn, String nameAr, String color, int durationMinutes) {
    }

    public record PublicPractitioner(UUID id, String name, String color) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "BookingPublicConfig")
    public record PublicConfig(String clinicName, String clinicAddress, String clinicPhone, String baileysPhone,
                               String emergencyMarker, String defaultLanguage, String timeZone,
                               String captchaSiteKey, boolean captchaEnabled) {
    }

    /**
     * What the booking page may show: the clinic's name and what can be booked. No patient data, ever.
     * {@code timeZone} is the clinic's zone (for example {@code Africa/Casablanca}): the free times are
     * clock times in that zone. A page books one by sending it back as {@code startsAtLocal}.
     */
    @io.swagger.v3.oas.annotations.media.Schema(name = "BookingPublicInfo")
    public record PublicInfo(String clinicName, String clinicAddress, String phone, String city, List<PublicType> types,
                             List<PublicPractitioner> practitioners, int maxDaysAhead, String defaultLanguage,
                             String timeZone, String baileysPhone, String emergencyMarker,
                             String captchaSiteKey, boolean captchaEnabled,
                             UUID lockedPractitionerId, String lockedPractitionerName) {
    }

    public record Availability(Map<LocalDate, List<String>> days) {
    }

    /**
     * The moment a visitor picked. {@code startsAtLocal} is the free time as it was shown, read on the clinic's
     * clock by this server alone. {@code startsAt} carries an offset the caller worked out, and a phone whose
     * time-zone rules are out of date gets it wrong: 10:00 in Morocco then arrives as 09:00. So the shown time wins.
     */
    private static OffsetDateTime pickedStart(LocalDateTime startsAtLocal, OffsetDateTime startsAt, ZoneId clinicZone) {
        if (startsAtLocal != null) {
            return startsAtLocal.atZone(clinicZone).toOffsetDateTime();
        }
        if (startsAt == null) {
            throw new ValidationException("Choose a day and a time");
        }
        return startsAt;
    }

    /** Send {@code startsAtLocal}; {@code startsAt} is for callers that hold a real moment. One of them is needed. */
    public record Submit(@NotNull UUID appointmentTypeId, UUID practitionerId, OffsetDateTime startsAt,
                         @NotBlank @Size(max = 255) String firstName, @NotBlank @Size(max = 255) String lastName,
                         @Size(max = 40) String phone, @Email @Size(max = 255) String email, @PastOrPresent LocalDate dateOfBirth,
                         @Size(max = 1000) String note, @Pattern(regexp = "fr|en|ar") String language,
                         @AssertTrue(message = "consent is required") boolean consent,
                         /** A hidden field a person never fills; a bot does. */ String website,
                         /** The page the request was made on: BOOKING_PAGE (default) or the clinic's LANDING_PAGE. */
                         @Pattern(regexp = "BOOKING_PAGE|LANDING_PAGE") String source,
                         /** The free time as shown, for example 2027-01-12T10:00, on the clinic's clock. */ LocalDateTime startsAtLocal) {

        public Submit {
            if (email != null) {
                email = email.trim();
                if (email.isEmpty()) {
                    email = null;
                } else {
                    email = email.replaceFirst(",([a-zA-Z]{2,})$", ".$1");
                }
            }
        }

        public Submit(UUID appointmentTypeId, UUID practitionerId, OffsetDateTime startsAt, String firstName, String lastName,
                      String phone, String email, LocalDate dateOfBirth, String note, String language, boolean consent, String website) {
            this(appointmentTypeId, practitionerId, startsAt, firstName, lastName, phone, email, dateOfBirth, note, language, consent, website, null, null);
        }

        public OffsetDateTime start(ZoneId clinicZone) {
            return pickedStart(startsAtLocal, startsAt, clinicZone);
        }

        public boolean fromLandingPage() {
            return "LANDING_PAGE".equals(source);
        }
    }

    /** Deliberately says nothing about the request beyond its reference. */
    public record Received(String reference) {
    }

    /** Send {@code startsAtLocal}; {@code startsAt} is for callers that hold a real moment. One of them is needed. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "DirectBookRequest")
    public record DirectBookRequest(
            @NotNull UUID appointmentTypeId,
            UUID practitionerId,
            OffsetDateTime startsAt,
            @NotBlank @Size(max = 255) String fullName,
            @NotBlank @Size(max = 40) String phone,
            @Size(max = 10) String countryCode,
            @Size(max = 1000) String notes,
            @Pattern(regexp = "fr|en|ar") String language,
            @AssertTrue(message = "consent is required") boolean consent,
            @Size(max = 4096) String captchaToken,
            /** A hidden field a person never fills; a bot does. */
            String website,
            /** The free time as shown, for example 2027-01-12T10:00, on the clinic's clock. */
            LocalDateTime startsAtLocal) {

        public DirectBookRequest(UUID appointmentTypeId, UUID practitionerId, OffsetDateTime startsAt, String fullName, String phone,
                                 String countryCode, String notes, String language, boolean consent, String captchaToken, String website) {
            this(appointmentTypeId, practitionerId, startsAt, fullName, phone, countryCode, notes, language, consent, captchaToken, website, null);
        }

        public OffsetDateTime start(ZoneId clinicZone) {
            return pickedStart(startsAtLocal, startsAt, clinicZone);
        }
    }

    /**
     * Response for an atomic public booking.
     * {@code registrationUrl} is populated ONLY for newly created patients whose form is incomplete
     * so they can optionally fill it on the website — never for existing patients (privacy) and never via GET.
     * {@code confirmationByWhatsapp} is true only when the confirmation really goes out: the page says nothing about WhatsApp otherwise.
     */
    @io.swagger.v3.oas.annotations.media.Schema(name = "DirectBookResponse")
    public record DirectBookResponse(
            String reference,
            UUID appointmentId,
            OffsetDateTime startsAt,
            int durationMinutes,
            String doctorName,
            String clinicName,
            String clinicAddress,
            String appointmentTypeName,
            String registrationUrl,
            boolean registrationAlreadyCompleted,
            boolean existingPatient,
            boolean registrationLinkSentByWhatsapp,
            boolean confirmationByWhatsapp) {
    }

    // ── Staff side ──
    public record RequestView(UUID id, UUID appointmentTypeId, String typeName, UUID practitionerId, String practitionerName,
                              OffsetDateTime startsAt, int durationMinutes, String firstName, String lastName, String phone,
                              String email, LocalDate dateOfBirth, String note, String language, String status, UUID patientId,
                              UUID appointmentId, String declineReason, OffsetDateTime createdAt, boolean slotStillFree,
                              String source) {
    }

    public record Confirm(UUID patientId, UUID practitionerId, UUID chairId, OffsetDateTime startsAt, Boolean ignoreBlocks) {
    }

    /** The appointment, plus {@code patientMessage}: the channel the patient is told on, null when no message goes out. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "BookingConfirmed")
    public record Confirmed(@JsonUnwrapped AppointmentResponse appointment, MessageChannel patientMessage) {
    }

    /** {@code patientMessage}: the channel the patient is told on, null when no message goes out and staff must call. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "BookingDeclined")
    public record Declined(MessageChannel patientMessage) {
    }

    public record Decline(@Size(max = 500) String reason) {
    }
}
