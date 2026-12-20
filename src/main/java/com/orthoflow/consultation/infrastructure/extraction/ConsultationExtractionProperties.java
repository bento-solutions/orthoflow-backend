package com.orthoflow.consultation.infrastructure.extraction;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-consultation recording and the model that reads the conversation.
 *
 * <p>Off by default, like every stage of the voice pipeline that sends patient
 * content to an outside vendor. It is stricter than the others, because it
 * sends — and keeps — the whole conversation rather than a command: turning it
 * on needs a DPA with each vendor in the chain, a lawful basis, and a CNDP
 * notification under Law 09-08, and the doctor must tell the patient (the
 * start of every consultation asks them to attest that they did).
 *
 * <p>The chain is the same shape as the summary's: {@code provider}/{@code model}
 * first, then each {@code vendor:model} in {@code fallbacks}, skipping any
 * vendor with no key. Keys live once per vendor under
 * {@code orthoflow.voice.providers}. With no usable route the consultation still
 * records and still proposes what simple rules can find (phone, CIN, age,
 * allergies, insurer); the model is what finds the rest.
 */
@Component
@ConfigurationProperties(prefix = "orthoflow.consultation")
@Getter
@Setter
public class ConsultationExtractionProperties {

    /**
     * Whether the consultation feature exists at all. Off, every consultation
     * route answers 404-equivalent and the browser hides the button.
     */
    private boolean enabled = false;

    /**
     * The clinic's time zone. "Today" in the prompt, and what "in 15 days"
     * resolves against, must be the clinic's day — not the server's.
     */
    private String timezone = "Africa/Casablanca";

    /**
     * Whether the consultation log is kept once the consultation is saved: the
     * conversation line by line with the time of each (the {@code consultation_transcript_lines}
     * rows and the {@code consultations.transcript} text), filed on the patient's record as a
     * {@code CONSULTATION_TRANSCRIPT} note. This is what lets the doctor come back after validating
     * and check what the proposals were read from.
     *
     * <p>On by default: the feature exists to be checked afterwards. A clinic that
     * does not want the conversation kept turns it off, and then the lines and the
     * text live only while the consultation is open (so a crashed tab loses
     * nothing) and are erased when it is saved or discarded; what the doctor
     * validated is kept either way. The patient is told which at the start of
     * every consultation (the config endpoint carries the setting).
     */
    private boolean retainTranscript = true;

    /**
     * The consultation cockpit: while recording, one screen with the chart or a
     * section on the stage, the last action and the conversation always in view.
     * On by default; off brings back the two panels of before, without a rebuild.
     */
    private boolean cockpitEnabled = true;

    /**
     * An open consultation nothing has happened on for this long is discarded,
     * transcript and all, by {@code IdleConsultationCleanup}. Long enough to
     * survive a lunch break or a doctor finishing the review the next morning.
     */
    private int idleDiscardHours = 24;

    /**
     * How a consultation started without saying acts on what is said: {@code deferred} (the
     * default — nothing acts while recording; the whole conversation is turned into commands and
     * proposals when it ends, for the doctor to validate) or {@code live} (the chart commands act
     * and are read back while the doctor speaks). The doctor can pick the other at the start.
     */
    private String defaultMode = "deferred";

    /**
     * Whether the audio of the conversation is recorded and kept with its timestamped transcript
     * (the dossier's Documents tab). Only where the transcript itself is kept
     * ({@link #retainTranscript}): a recording of a conversation the clinic does not keep would be
     * the conversation kept.
     */
    private boolean keepAudio = true;

    /** The largest recording accepted, in megabytes: about ten hours of speech at the browser's bit rate. */
    private int maxAudioMegabytes = 100;

    /** Audio is kept only where the transcript is. */
    public boolean audioKept() {
        return keepAudio && retainTranscript;
    }

    private final Extraction extraction = new Extraction();

    private final Retranscribe retranscribe = new Retranscribe();

    /**
     * The finished recording read again as one piece, with who said what, before the analysis at the
     * end of a deferred consultation. Off by default: it sends the whole recording to ElevenLabs.
     */
    @Getter
    @Setter
    public static class Retranscribe {
        private boolean enabled = false;
        private String model = "scribe_v3";
        /** Past this the analysis runs on what was heard live, as it does with this off. */
        private int timeoutMs = 45000;
    }

    @Getter
    @Setter
    public static class Extraction {
        /** When false only the rule-based fallback runs and nothing is sent to a model. */
        private boolean enabled = false;

        private String provider = "groq";

        /**
         * Large on purpose, same reasoning as the summary: a wrong allergy is
         * worse than a slow one, and the smaller models drift from "only what
         * was said" on a long conversation.
         */
        private String model = "openai/gpt-oss-120b";

        private List<String> fallbacks = new ArrayList<>(List.of("groq:qwen/qwen3.8-27b", "deepseek:deepseek-flash"));

        private int timeoutMs = 25000;

        /**
         * What worked on both routes in measured runs. A reasoning model's
         * thinking counts against this and, near the limit, one primary stopped
         * early (valid JSON missing its last sections — the parser now treats
         * that as a failed route). Raising it helps that model, but a fallback on
         * a free tier caps output tokens per minute (qwen on Groq: 1000), so
         * raise it only with a plan that allows it.
         */
        private int maxOutputTokens = 2200;

        /**
         * The longest transcript sent to a model, in characters. A forty-minute
         * conversation is about 40 000. Past this the most recent part is sent.
         */
        private int maxTranscriptChars = 60000;

        /** The language of the labels the model writes, as a name it recognises. */
        private String language = "French";

        /** Treatments offered to the model for matching, so its answer can carry a catalog code. */
        private int maxCatalogEntries = 120;

        private final Tail tail = new Tail();
    }

    /**
     * The fast reading of the conversation's last sentences, so what is said shows
     * within seconds. Off until a route has been chosen by measurement
     * (docs/CONSULTATION.md §5); off, the full reading runs as before, with an upper
     * bound on how long it waits.
     */
    @Getter
    @Setter
    public static class Tail {
        private boolean enabled = false;
        /** How much of the end of the conversation is sent, cut at a line break. */
        private int chars = 1800;
        /** Empty: the full reading's provider and chain. */
        private String provider = "";
        private String model = "";
        private List<String> fallbacks = new ArrayList<>();
        private int timeoutMs = 8000;
        private int maxOutputTokens = 700;
    }
}
