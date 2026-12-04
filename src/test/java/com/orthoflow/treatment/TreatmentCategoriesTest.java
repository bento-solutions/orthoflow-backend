package com.orthoflow.treatment;

import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import com.orthoflow.treatment.application.dto.TreatmentCategoryDtos.TreatmentCategoryView;
import com.orthoflow.treatment.application.dto.TreatmentRequest;
import com.orthoflow.treatment.application.service.TreatmentCategoryService;
import com.orthoflow.treatment.application.service.TreatmentService;
import com.orthoflow.treatment.domain.model.Treatment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The clinic's own treatment types: added by the doctors, carried by name on each treatment. */
class TreatmentCategoriesTest extends SpringDbTest {

    @Autowired
    private TreatmentCategoryService categories;

    @Autowired
    private TreatmentService treatments;

    private Treatment save(String category, Treatment.TreatmentType type) {
        TreatmentRequest r = new TreatmentRequest();
        r.setName("Composite filling");
        r.setCode("CAT-" + System.nanoTime());
        r.setBasePrice(new BigDecimal("400"));
        r.setCategory(category);
        r.setType(type);
        return treatments.saveTreatment(r, null);
    }

    @Test
    void aTypeIsAddedOnceWhateverItsCase() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        categories.create("Restorative");
        assertThatThrownBy(() -> categories.create("  restorative ")).isInstanceOf(ConflictException.class);
        assertThat(categories.list()).extracting(TreatmentCategoryView::name).containsExactly("Restorative");
    }

    @Test
    void aTreatmentSavedWithANewTypeAddsItAndKeepsTheClinicsSpelling() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        categories.create("Endodontics");
        Treatment rootCanal = save("endodontics", Treatment.TreatmentType.SPECIFIC);
        Treatment scaling = save("Preventive", Treatment.TreatmentType.GENERAL);

        assertThat(rootCanal.getCategory()).isEqualTo("Endodontics");
        assertThat(scaling.getType()).isEqualTo(Treatment.TreatmentType.GENERAL);
        assertThat(categories.list()).extracting(TreatmentCategoryView::name, TreatmentCategoryView::treatments)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Endodontics", 1L), org.assertj.core.groups.Tuple.tuple("Preventive", 1L));
    }

    @Test
    void aRenameIsCarriedToTheTreatmentsAndADeleteLeavesThemWithoutAType() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        UUID surgery = categories.create("Surgery").id();
        Treatment extraction = save("Surgery", Treatment.TreatmentType.SPECIFIC);

        categories.rename(surgery, "Oral surgery");
        assertThat(treatments.getTreatmentById(extraction.getId()).orElseThrow().getCategory()).isEqualTo("Oral surgery");

        categories.delete(surgery);
        assertThat(treatments.getTreatmentById(extraction.getId()).orElseThrow().getCategory()).isNull();
        assertThat(categories.list()).isEmpty();
    }

    @Test
    void anotherClinicsTypesAreNotSeen() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        categories.create("Cosmetic");
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        assertThat(categories.list()).isEmpty();
        categories.create("Cosmetic");
    }
}
