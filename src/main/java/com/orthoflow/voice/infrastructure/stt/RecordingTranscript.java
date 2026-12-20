package com.orthoflow.voice.infrastructure.stt;

import java.util.List;

/**
 * A whole recording transcribed, word by word, each with its time and its voice.
 *
 * @param error null on success; otherwise the same tags a clip's failure has
 */
public record RecordingTranscript(List<Word> words, String error) {

    /** @param start seconds from the start of the recording; {@code speakerId} may be null */
    public record Word(String text, double start, double end, String speakerId) {}

    static RecordingTranscript ofError(String error) {
        return new RecordingTranscript(List.of(), error);
    }
}
