package com.orthoflow.patient.application.dto;

import java.util.List;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class PatientDirectoryDtos {

    private PatientDirectoryDtos() {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "PatientDirectoryRow")
    public record Row(UUID id, String patientCode, String firstName, String lastName, String gender,
                      LocalDate dateOfBirth, Integer age, String phone, String email, String status,
                      String insurerName, UUID primaryPractitionerId, String primaryPractitionerName,
                      int progress, OffsetDateTime nextAppointment, OffsetDateTime lastVisit,
                      UUID photoFileId, OffsetDateTime createdAt, java.math.BigDecimal balanceDue, java.math.BigDecimal credit) {
    }

    /** A patient whose name sounds like the one heard. */
    public record SoundsLike(UUID id, String patientCode, String firstName, String lastName, LocalDate dateOfBirth, String phone) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "PatientKpis")
    /**
     * The clinic's patient figures, counted by the database over every patient. The dashboard used to
     * count them in the browser over the first 200 it had loaded (audit P1).
     *
     * @param activeWithoutUpcoming active patients with no appointment ahead of them
     * @param admissionsByMonth     patients created in each month of the current year, January first (12 values)
     */
    public record Kpis(long total, long newThisMonth, long male, long female, long otherGender, Double averageAge,
                       long active, long completed, long onHold, long activeWithoutUpcoming, List<Long> admissionsByMonth) {
    }

    public record DuplicatePair(Person first, Person second, String reason, double score) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "DirectoryPerson")
    public record Person(UUID id, String patientCode, String firstName, String lastName, LocalDate dateOfBirth,
                         String phone, String cin, String email, OffsetDateTime createdAt) {
    }

    /** {@code formCode}: null keeps the form OrthoFlow knows for the code; blank clears an override. */
    public record InsurerRequest(@NotBlank @Size(max = 30) String code, @NotBlank @Size(max = 150) String name,
                                 @Pattern(regexp = "PUBLIC|PRIVATE") String kind, Boolean active,
                                 @Size(max = 40) @Pattern(regexp = "^[a-z0-9-]*$") String formCode) {
    }

    public record InsurerResponse(UUID id, String code, String name, String kind, boolean active, String formCode) {
    }

    public record ReferralSourceRequest(@NotBlank @Size(max = 120) String name, Boolean active, Integer displayOrder) {
    }

    public record ReferralSourceResponse(UUID id, String name, boolean active, int displayOrder) {
    }
}
