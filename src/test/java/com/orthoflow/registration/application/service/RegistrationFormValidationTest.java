package com.orthoflow.registration.application.service;

import com.orthoflow.booking.application.dto.BookingDtos;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RegistrationFormValidationTest {

    private static Validator validator;

    @BeforeAll
    static void setup() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            validator = factory.getValidator();
        }
    }

    @Test
    void acceptsTodayAsDateOfBirth() {
        var form = new RegistrationService.Form(
                "Achraf", "Ouajid", "M", LocalDate.now(), "0674720950",
                "achraf.ouajid@bentosolutions.com", "Casablanca", "BK12345",
                null, null, null, null, null, "fr", true, true, true, ""
        );

        var violations = validator.validate(form);
        assertThat(violations).isEmpty();
    }

    @Test
    void rejectsFutureDateOfBirth() {
        var form = new RegistrationService.Form(
                "Achraf", "Ouajid", "M", LocalDate.now().plusDays(1), "0674720950",
                "achraf.ouajid@bentosolutions.com", "Casablanca", "BK12345",
                null, null, null, null, null, "fr", true, true, true, ""
        );

        var violations = validator.validate(form);
        assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("dateOfBirth"));
    }

    @Test
    void sanitizesEmailWithCommaTypo() {
        var form = new RegistrationService.Form(
                "Test", "Test", "M", LocalDate.now(), "0687989887",
                "achraf.ouajid@bentosolutions,com", "101 bd test", "bk768798",
                null, null, "CNSS", "INS-77665544", "Free", "en", true, true, true, ""
        );

        assertThat(form.email()).isEqualTo("achraf.ouajid@bentosolutions.com");
        var violations = validator.validate(form);
        assertThat(violations).isEmpty();
    }

    @Test
    void sanitizesBookingSubmitEmailAndAcceptsTodayDob() {
        var submit = new BookingDtos.Submit(
                UUID.randomUUID(), UUID.randomUUID(), OffsetDateTime.now().plusDays(2),
                "Test", "Test", "0687989887", "achraf.ouajid@bentosolutions,com",
                LocalDate.now(), "Notes", "fr", true, "", null, null
        );

        assertThat(submit.email()).isEqualTo("achraf.ouajid@bentosolutions.com");
        var violations = validator.validate(submit);
        assertThat(violations).isEmpty();
    }
}
