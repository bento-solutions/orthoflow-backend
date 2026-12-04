package com.orthoflow.treatment.presentation.controller;

import com.orthoflow.treatment.application.dto.TreatmentCategoryDtos.TreatmentCategoryRequest;
import com.orthoflow.treatment.application.dto.TreatmentCategoryDtos.TreatmentCategoryView;
import com.orthoflow.treatment.application.service.TreatmentCategoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * The clinic's treatment types. Under {@code /stock/treatments} so the catalogue's rules apply:
 * everyone reads, the clinical roles write.
 */
@RestController
@RequestMapping("/stock/treatments/categories")
@RequiredArgsConstructor
public class TreatmentCategoryController {

    private final TreatmentCategoryService service;

    @GetMapping
    public List<TreatmentCategoryView> listTreatmentCategories() {
        return service.list();
    }

    @PostMapping
    public TreatmentCategoryView createTreatmentCategory(@Valid @RequestBody TreatmentCategoryRequest request) {
        return service.create(request.name());
    }

    @PutMapping("/{id}")
    public TreatmentCategoryView renameTreatmentCategory(@PathVariable UUID id, @Valid @RequestBody TreatmentCategoryRequest request) {
        return service.rename(id, request.name());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteTreatmentCategory(@PathVariable UUID id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
