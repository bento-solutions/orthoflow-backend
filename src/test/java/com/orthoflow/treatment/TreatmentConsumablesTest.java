package com.orthoflow.treatment;

import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.common.web.IdReference;
import com.orthoflow.inventory.domain.model.StockCategory;
import com.orthoflow.inventory.domain.model.StockItem;
import com.orthoflow.inventory.domain.repository.StockItemRepository;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import com.orthoflow.treatment.application.dto.TreatmentConsumableRequest;
import com.orthoflow.treatment.application.dto.TreatmentRequest;
import com.orthoflow.treatment.application.dto.TreatmentSurfacePriceDto;
import com.orthoflow.treatment.application.service.TreatmentService;
import com.orthoflow.treatment.domain.model.Treatment;
import com.orthoflow.treatment.domain.model.TreatmentConsumable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Saving a treatment again with materials or a tariff it already had: the catalogue's edit dialog
 * and the treatments screen's quantity steppers both send the whole treatment back.
 */
class TreatmentConsumablesTest extends SpringDbTest {

    @Autowired
    private TreatmentService treatments;

    @Autowired
    private StockItemRepository stockItems;

    private StockItem item(String name) {
        return stockItems.save(StockItem.builder()
                .name(name)
                .sku(name.toUpperCase() + "-" + System.nanoTime())
                .category(StockCategory.CONSUMABLES)
                .unit("box")
                .unitSize(BigDecimal.ONE)
                .unitLabel("box")
                .purchasePrice(new BigDecimal("10"))
                .pricePerUse(new BigDecimal("1"))
                .build());
    }

    private static TreatmentConsumableRequest line(StockItem item, String qty) {
        TreatmentConsumableRequest r = new TreatmentConsumableRequest();
        IdReference ref = new IdReference();
        ref.setId(item.getId());
        r.setStockItem(ref);
        r.setQuantityUsed(new BigDecimal(qty));
        return r;
    }

    private static TreatmentRequest treatment(String code, List<TreatmentConsumableRequest> lines, List<TreatmentSurfacePriceDto> tariff) {
        TreatmentRequest r = new TreatmentRequest();
        r.setName("Adjustment");
        r.setCode(code);
        r.setBasePrice(new BigDecimal("300"));
        r.setConsumables(lines);
        r.setSurfacePrices(tariff);
        return r;
    }

    private static Map<String, BigDecimal> quantities(Treatment t) {
        return t.getConsumables().stream().collect(Collectors.toMap(c -> c.getStockItem().getName(), TreatmentConsumable::getQuantityUsed));
    }

    @Test
    void aKeptMaterialIsUpdatedADroppedOneGoesAndANewOneIsAdded() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        StockItem gloves = item("Gloves");
        StockItem masks = item("Masks");
        StockItem bibs = item("Bibs");
        String code = "ADJ-" + System.nanoTime();
        Treatment saved = treatments.saveTreatment(treatment(code, List.of(line(gloves, "1"), line(masks, "1")), null), null);

        Treatment again = treatments.saveTreatment(treatment(code, List.of(line(gloves, "2"), line(bibs, "3")), null), saved.getId());

        assertThat(quantities(again)).containsOnly(
                Map.entry("Gloves", new BigDecimal("2")), Map.entry("Bibs", new BigDecimal("3")));
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM treatment_consumables WHERE treatment_id = ?", Integer.class, saved.getId()))
                .isEqualTo(2);
    }

    @Test
    void theSameTariffSavedAgainIsKeptAndAChangedPriceIsTaken() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        String code = "COMP-" + System.nanoTime();
        Treatment saved = treatments.saveTreatment(treatment(code, null, List.of(
                new TreatmentSurfacePriceDto(1, new BigDecimal("250")),
                new TreatmentSurfacePriceDto(2, new BigDecimal("400")))), null);

        treatments.saveTreatment(treatment(code, null, List.of(
                new TreatmentSurfacePriceDto(1, new BigDecimal("260")),
                new TreatmentSurfacePriceDto(2, new BigDecimal("400")))), saved.getId());

        assertThat(treatments.priceFor(saved.getId(), "occlusal").price()).isEqualByComparingTo("260");
        assertThat(treatments.priceFor(saved.getId(), "proximal").price()).isEqualByComparingTo("400");
    }

    @Test
    void theSameMaterialListedTwiceIsRefused() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        StockItem gloves = item("Gloves");
        assertThatThrownBy(() -> treatments.saveTreatment(
                treatment("DUP-" + System.nanoTime(), List.of(line(gloves, "1"), line(gloves, "2")), null), null))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void anUnknownMaterialIsNotFound() {
        signInTo(PostgresTestSupport.newPractice(PostgresTestSupport.jdbc()));
        StockItem ghost = StockItem.builder().id(UUID.randomUUID()).name("Ghost").build();
        assertThatThrownBy(() -> treatments.saveTreatment(
                treatment("GHOST-" + System.nanoTime(), List.of(line(ghost, "1")), null), null))
                .hasMessageContaining("Stock item not found");
    }
}
