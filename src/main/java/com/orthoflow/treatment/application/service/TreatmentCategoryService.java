package com.orthoflow.treatment.application.service;

import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.treatment.application.dto.TreatmentCategoryDtos.TreatmentCategoryView;
import com.orthoflow.treatment.domain.model.Treatment;
import com.orthoflow.treatment.domain.model.TreatmentCategory;
import com.orthoflow.treatment.domain.repository.TreatmentRepository;
import com.orthoflow.treatment.infrastructure.adapter.persistence.TreatmentCategoryJpaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The clinic's treatment types, which its doctors add, rename and remove. A treatment carries its
 * type by name in {@code treatments.category}, the column retrocession overrides and the procedures
 * report already read, so a rename is carried to both.
 */
@Service
@RequiredArgsConstructor
public class TreatmentCategoryService {

    private final TreatmentCategoryJpaRepository categories;
    private final TreatmentRepository treatments;
    private final CurrentUserProvider currentUser;
    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public List<TreatmentCategoryView> list() {
        Map<String, Long> counts = treatments.findAll().stream()
                .filter(t -> t.getCategory() != null && !t.getCategory().isBlank())
                .collect(Collectors.groupingBy(t -> key(t.getCategory()), Collectors.counting()));
        return categories.findAllByOrderBySortOrderAscNameAsc().stream()
                .map(c -> TreatmentCategoryView.of(c, counts.getOrDefault(key(c.getName()), 0L)))
                .toList();
    }

    @Transactional
    public TreatmentCategoryView create(String rawName) {
        String name = clean(rawName);
        if (find(name).isPresent()) {
            throw new ConflictException("The treatment type \"" + name + "\" already exists.");
        }
        return TreatmentCategoryView.of(add(name), 0);
    }

    /** Renames a type, and every treatment and retrocession override that names it. */
    @Transactional
    public TreatmentCategoryView rename(UUID id, String rawName) {
        TreatmentCategory category = require(id);
        String name = clean(rawName);
        Optional<TreatmentCategory> clash = find(name);
        if (clash.isPresent() && !clash.get().getId().equals(id)) {
            throw new ConflictException("The treatment type \"" + name + "\" already exists.");
        }
        String old = category.getName();
        category.setName(name);
        long count = 0;
        for (Treatment t : treatments.findAll()) {
            if (t.getCategory() != null && key(t.getCategory()).equals(key(old))) {
                t.setCategory(name);
                treatments.save(t);
                count++;
            }
        }
        jdbc.update("""
                UPDATE retrocession_rule_overrides o SET category = ?
                FROM retrocession_rules r
                WHERE o.rule_id = r.id AND r.practice_id = ? AND lower(trim(o.category)) = ?
                """, name, currentUser.requirePracticeId(), key(old));
        return TreatmentCategoryView.of(categories.save(category), count);
    }

    /** Removes a type. The treatments that carried it stay in the catalogue, without a type. */
    @Transactional
    public void delete(UUID id) {
        TreatmentCategory category = require(id);
        for (Treatment t : treatments.findAll()) {
            if (t.getCategory() != null && key(t.getCategory()).equals(key(category.getName()))) {
                t.setCategory(null);
                treatments.save(t);
            }
        }
        categories.delete(category);
    }

    /**
     * The clinic's spelling of a type a treatment is saved with, adding the type when it is new.
     * Null or blank means no type.
     */
    @Transactional
    public String ensure(String rawName) {
        if (rawName == null || rawName.isBlank()) return null;
        String name = clean(rawName);
        return find(name).map(TreatmentCategory::getName).orElseGet(() -> add(name).getName());
    }

    private TreatmentCategory add(String name) {
        int next = categories.findAllByOrderBySortOrderAscNameAsc().stream()
                .mapToInt(TreatmentCategory::getSortOrder).max().orElse(0) + 1;
        return categories.save(TreatmentCategory.builder().name(name).sortOrder(next).build());
    }

    private Optional<TreatmentCategory> find(String name) {
        return categories.findAllByOrderBySortOrderAscNameAsc().stream()
                .filter(c -> key(c.getName()).equals(key(name)))
                .findFirst();
    }

    private TreatmentCategory require(UUID id) {
        return categories.findById(id).orElseThrow(() -> new NotFoundException("Treatment type not found: " + id));
    }

    private static String clean(String name) {
        String trimmed = name == null ? "" : name.trim().replaceAll("\\s+", " ");
        if (trimmed.isEmpty()) throw new ValidationException("A treatment type needs a name.");
        if (trimmed.length() > 50) throw new ValidationException("A treatment type name is 50 characters at most.");
        return trimmed;
    }

    private static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
