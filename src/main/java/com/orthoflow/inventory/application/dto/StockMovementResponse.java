package com.orthoflow.inventory.application.dto;

import com.orthoflow.inventory.domain.model.MovementType;
import com.orthoflow.inventory.domain.model.SourceType;
import com.orthoflow.inventory.domain.model.StockMovement;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record StockMovementResponse(
        UUID id,
        StockItemResponse stockItem,
        MovementType movementType,
        BigDecimal quantity,
        BigDecimal quantityBefore,
        BigDecimal quantityAfter,
        SourceType sourceType,
        UUID sourceId,
        String sourceReference,
        /** Whose treatment used the item, when one did and the reader may see patients. */
        SourcePatient sourcePatient,
        String notes,
        UUID createdBy,
        OffsetDateTime createdAt
) {
    public record SourcePatient(UUID id, String name) {
    }

    public static StockMovementResponse from(StockMovement m) {
        return from(m, null);
    }

    public static StockMovementResponse from(StockMovement m, SourcePatient patient) {
        if (m == null) return null;
        return new StockMovementResponse(
                m.getId(),
                StockItemResponse.from(m.getStockItem()),
                m.getMovementType(),
                m.getQuantity(),
                m.getQuantityBefore(),
                m.getQuantityAfter(),
                m.getSourceType(),
                m.getSourceId(),
                m.getSourceReference(),
                patient,
                m.getNotes(),
                m.getCreatedBy(),
                m.getCreatedAt()
        );
    }
}
