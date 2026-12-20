package com.orthoflow.consultation.application.dto;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * The finished recording, read again as one piece.
 *
 * @param error why there is nothing here ({@code retranscribe-off}, {@code no-recording}, or the
 *              recogniser's own tag); null when {@code lines} is the answer. Never a failure of the
 *              request: the browser then analyses the lines heard live, as it always did
 * @param from  when the recording starts; what was said outside {@code from}–{@code until} is only
 *              in the live lines
 * @param lines every sentence, with who said it ({@code speaker}: DOCTOR, OTHER, or null throughout
 *              when the doctor's voice could not be told)
 */
public record RetranscriptionResponse(String error, OffsetDateTime from, OffsetDateTime until,
                                      List<ConsultationLogResponse.Line> lines) {

    public static RetranscriptionResponse failed(String error) {
        return new RetranscriptionResponse(error, null, null, List.of());
    }
}
