package com.orthoflow.treatment.application.dto;

import com.orthoflow.treatment.domain.model.TreatmentCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public final class TreatmentCategoryDtos {

    private TreatmentCategoryDtos() {
    }

    /** A treatment type and how many catalogue entries carry it. */
    public record TreatmentCategoryView(UUID id, String name, int sortOrder, long treatments) {
        public static TreatmentCategoryView of(TreatmentCategory c, long treatments) {
            return new TreatmentCategoryView(c.getId(), c.getName(), c.getSortOrder(), treatments);
        }
    }

    public record TreatmentCategoryRequest(@NotBlank @Size(max = 50) String name) {
    }
}
