package com.orthoflow.treatment.application.service;

import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.treatment.application.dto.TreatmentConsumableRequest;
import com.orthoflow.treatment.application.dto.TreatmentRequest;
import com.orthoflow.inventory.domain.model.StockItem;
import com.orthoflow.treatment.application.dto.TreatmentPriceResponse;
import com.orthoflow.treatment.application.dto.TreatmentSurfacePriceDto;
import com.orthoflow.treatment.domain.model.SurfacePricing;
import com.orthoflow.treatment.domain.model.Treatment;
import com.orthoflow.treatment.domain.model.TreatmentSurfacePrice;
import com.orthoflow.treatment.domain.model.TreatmentConsumable;
import com.orthoflow.inventory.domain.repository.StockItemRepository;
import com.orthoflow.treatment.domain.repository.TreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TreatmentService {

    private final TreatmentRepository treatmentRepository;
    private final StockItemRepository stockItemRepository;
    private final NgapNomenclature nomenclature;
    private final TreatmentCategoryService categories;

    public List<Treatment> getAllTreatments() {
        return treatmentRepository.findAll();
    }

    public Optional<Treatment> getTreatmentById(UUID id) {
        return treatmentRepository.findById(id);
    }

    public Optional<Treatment> getTreatmentByCode(String code) {
        return treatmentRepository.findByCode(code);
    }

    /**
     * Creates or updates a treatment catalog entry depending on whether
     * {@code id} is present. `id`/`createdAt`/`updatedAt` are server-owned
     * — binding the entity directly (the previous behaviour) let a client
     * set those and skip validation on `name`/`code`/`basePrice` entirely
     * (see audit I.5 / V.6).
     */
    @Transactional
    public Treatment saveTreatment(TreatmentRequest request, UUID id) {
        Treatment treatment;
        if (id != null) {
            treatment = treatmentRepository.findById(id)
                    .orElseThrow(() -> new NotFoundException("Treatment not found: " + id));
        } else {
            treatment = new Treatment();
        }

        treatment.setName(request.getName());
        treatment.setCode(request.getCode());
        treatment.setDescription(request.getDescription());
        treatment.setBasePrice(request.getBasePrice());
        treatment.setActive(request.isActive());
        treatment.setType(request.getType() != null ? request.getType() : Treatment.TreatmentType.SPECIFIC);
        treatment.setCategory(categories.ensure(request.getCategory()));
        treatment.setDurationMinutes(request.getDurationMinutes());
        applyInsurerAct(treatment, request);

        applyConsumables(treatment, request.getConsumables());
        applySurfacePrices(treatment, request.getSurfacePrices());

        return treatmentRepository.save(treatment);
    }

    /**
     * The materials the treatment uses, one line per stock item (the table's key). A line kept from
     * before is updated where it is: dropping it and adding it again in one session gives Hibernate
     * two objects with the same id, and the save fails. A kept line also keeps its variance allowance.
     */
    private void applyConsumables(Treatment treatment, List<TreatmentConsumableRequest> lines) {
        Map<UUID, TreatmentConsumable> existing = new HashMap<>();
        for (TreatmentConsumable line : treatment.getConsumables()) {
            existing.put(line.getId().getStockItemId(), line);
        }
        Set<UUID> kept = new HashSet<>();
        for (TreatmentConsumableRequest request : lines == null ? List.<TreatmentConsumableRequest>of() : lines) {
            UUID stockItemId = request.getStockItem().getId();
            if (!kept.add(stockItemId)) {
                throw new ValidationException("The same stock item is listed twice.");
            }
            TreatmentConsumable line = existing.get(stockItemId);
            if (line == null) {
                StockItem stockItem = stockItemRepository.findById(stockItemId)
                        .orElseThrow(() -> new NotFoundException("Stock item not found: " + stockItemId));
                line = TreatmentConsumable.builder().build();
                line.setStockItem(stockItem);
                treatment.addConsumable(line);
            }
            line.setQuantityUsed(request.getQuantityUsed());
            line.setOptional(request.isOptional());
            line.setNotes(request.getNotes());
        }
        treatment.getConsumables().removeIf(line -> !kept.contains(line.getId().getStockItemId()));
    }

    /**
     * One price per number of faces, replacing the tariff wholesale (null leaves it alone). A face
     * count priced before keeps its row: Hibernate inserts before it deletes, so a new row for the
     * same count would break the unique (treatment, faces) key.
     */
    private void applySurfacePrices(Treatment treatment, List<TreatmentSurfacePriceDto> prices) {
        if (prices == null) return;
        Set<Integer> seen = new HashSet<>();
        for (TreatmentSurfacePriceDto price : prices) {
            if (!seen.add(price.surfaceCount())) {
                throw new ValidationException("The price for " + price.surfaceCount() + " face(s) is given twice.");
            }
        }
        Map<Integer, TreatmentSurfacePrice> existing = new HashMap<>();
        for (TreatmentSurfacePrice row : treatment.getSurfacePrices()) {
            existing.put(row.getSurfaceCount(), row);
        }
        treatment.getSurfacePrices().removeIf(row -> !seen.contains(row.getSurfaceCount()));
        for (TreatmentSurfacePriceDto price : prices) {
            TreatmentSurfacePrice row = existing.get(price.surfaceCount());
            if (row != null) {
                row.setPrice(price.price());
            } else {
                treatment.getSurfacePrices().add(TreatmentSurfacePrice.builder()
                        .treatment(treatment)
                        .surfaceCount(price.surfaceCount())
                        .price(price.price())
                        .build());
            }
        }
    }

    /** What the treatment costs on this part of the tooth (null surface: the base price). */
    @Transactional(readOnly = true)
    public TreatmentPriceResponse priceFor(UUID treatmentId, String surface) {
        Treatment treatment = treatmentRepository.findById(treatmentId)
                .orElseThrow(() -> new NotFoundException("Treatment not found: " + treatmentId));
        SurfacePricing.Quote quote = SurfacePricing.quote(treatment.getBasePrice(), treatment.getSurfacePrices(), surface);
        return new TreatmentPriceResponse(treatment.getId(), surface, quote.faceCount(), quote.price(),
                treatment.getBasePrice(), quote.basis());
    }

    /**
     * The insurer's act code must be an act of the NGAP (V57); its coefficient defaults to the
     * nomenclature's, and may be set otherwise where the text says so (a child's 50 % increase,
     * an act noted at half its coefficient in a session with another).
     */
    private void applyInsurerAct(Treatment treatment, TreatmentRequest request) {
        if (request.getActCode() == null || request.getActCode().isBlank()) {
            treatment.setActCode(null);
            treatment.setActCoefficient(request.getActCoefficient());
            return;
        }
        NgapNomenclature.NgapAct act = nomenclature.find(request.getActCode())
                .orElseThrow(() -> new ValidationException("Unknown NGAP act code: " + request.getActCode().trim()));
        treatment.setActCode(act.code());
        treatment.setActCoefficient(request.getActCoefficient() != null ? request.getActCoefficient() : act.coefficient());
    }

    @Transactional
    public void deleteTreatment(UUID id) {
        treatmentRepository.deleteById(id);
    }
}
