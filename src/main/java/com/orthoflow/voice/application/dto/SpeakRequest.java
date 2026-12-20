package com.orthoflow.voice.application.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A short answer to speak: what was understood, never who the patient is.
 *
 * @param voice one of {@code GET /voice/voices}; anything else is read by the first of them
 */
public record SpeakRequest(@NotBlank @Size(max = 300) String text, @Size(max = 12) String language,
                           @Size(max = 40) String voice) {}
