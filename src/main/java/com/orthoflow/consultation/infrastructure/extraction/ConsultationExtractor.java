package com.orthoflow.consultation.infrastructure.extraction;

import com.orthoflow.consultation.domain.model.ConsultationDraft;
import com.orthoflow.consultation.infrastructure.extraction.ConsultationPromptBuilder.CatalogEntry;
import com.orthoflow.voice.infrastructure.provider.ChatCompletionClient;
import com.orthoflow.voice.infrastructure.provider.VoiceProviderProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a consultation's transcript and says what it established.
 *
 * <p>Tries each model route in the configured chain until one answers with
 * something {@link ConsultationDraftParser} accepts; a route that is down,
 * rate-limited, or answers with something that is not the JSON asked for counts
 * as failed and the next gets the same transcript. If none answers — or the
 * model is switched off — the rule-based reading is returned instead, with a
 * tag saying why, so the side panel is never left blank. The two are never
 * combined: a model that answered is trusted on its own.
 *
 * <p>This is stateless: it re-reads the whole transcript every time. A
 * conversation is a few thousand words, a model reads that in a couple of
 * seconds, and re-reading is what lets a later correction ("non, plutôt le 06…")
 * replace an earlier mistake without any bookkeeping here.
 */
@Component
@Slf4j
public class ConsultationExtractor {

    /** One model on one vendor. */
    public record Route(String vendor, String model) {
        static Route parse(String spec) {
            String trimmed = spec == null ? "" : spec.trim();
            int colon = trimmed.indexOf(':');
            if (colon <= 0 || colon == trimmed.length() - 1) return null;
            return new Route(trimmed.substring(0, colon).trim(), trimmed.substring(colon + 1).trim());
        }
    }

    /**
     * @param error null when a model read the conversation; otherwise
     *              {@code extraction-disabled} or {@code extraction-failed},
     *              and {@code draft} is the rule-based reading
     * @param truncated the transcript was longer than the model is sent
     */
    public record Extraction(ConsultationDraft draft, String error, boolean truncated,
                             List<ConsultationDraftParser.ChartMention> chartMentions,
                             List<ConsultationDraftParser.Correction> corrections, String mode) {
        public Extraction(ConsultationDraft draft, String error, boolean truncated) {
            this(draft, error, truncated, List.of(), List.of(), "full");
        }
    }

    /** Nothing new: what a tail reading answers when no route could read it — never the rules' reading. */
    static ConsultationDraft emptyDraft(String source) {
        return new ConsultationDraft(ConsultationDraft.PatientFields.empty(), null, List.of(), List.of(), List.of(),
                List.of(), null, source);
    }

    /** No model is configured: the rules' reading is all there will be. */
    public static final String DISABLED = "extraction-disabled";

    /** Every model route failed this time: the rules' reading stands in for it. */
    public static final String FAILED = "extraction-failed";

    private final ConsultationExtractionProperties properties;
    private final VoiceProviderProperties vendors;
    private final ChatCompletionClient chat;

    public ConsultationExtractor(ConsultationExtractionProperties properties, VoiceProviderProperties vendors,
                                 ChatCompletionClient chat) {
        this.properties = properties;
        this.vendors = vendors;
        this.chat = chat;
    }

    /** Routes that have a key and an endpoint, in the order they are tried. */
    public List<Route> routes() {
        ConsultationExtractionProperties.Extraction cfg = properties.getExtraction();
        List<Route> routes = new ArrayList<>();
        routes.add(new Route(cfg.getProvider(), cfg.getModel()));
        if (cfg.getFallbacks() != null) {
            for (String spec : cfg.getFallbacks()) {
                Route route = Route.parse(spec);
                if (route != null && !routes.contains(route)) routes.add(route);
            }
        }
        return routes.stream().filter(route -> !key(route).isBlank() && !baseUrl(route).isBlank()).toList();
    }

    public boolean isModelEnabled() {
        return properties.getExtraction().isEnabled() && !routes().isEmpty();
    }

    public Extraction extract(String transcript, List<CatalogEntry> catalog, LocalDate today) {
        ConsultationDraft rules = RuleBasedExtractor.extract(transcript);
        if (!properties.getExtraction().isEnabled()) {
            return new Extraction(rules, DISABLED, false);
        }
        List<Route> routes = routes();
        if (routes.isEmpty()) {
            return new Extraction(rules, DISABLED, false);
        }
        if (transcript == null || transcript.isBlank()) {
            return new Extraction(rules, null, false);
        }

        ConsultationExtractionProperties.Extraction cfg = properties.getExtraction();
        boolean truncated = transcript.length() > cfg.getMaxTranscriptChars();
        String sent = truncated ? transcript.substring(transcript.length() - cfg.getMaxTranscriptChars()) : transcript;
        List<CatalogEntry> offered = catalog == null ? List.of()
                : catalog.stream().limit(cfg.getMaxCatalogEntries()).toList();

        String system = ConsultationPromptBuilder.system(cfg.getLanguage(), offered);
        String user = ConsultationPromptBuilder.user(today, sent, truncated);

        for (Route route : routes) {
            ChatCompletionClient.Result result = chat.complete(new ChatCompletionClient.Request(
                    baseUrl(route), key(route), route.model(), system, user,
                    cfg.getMaxOutputTokens(), true, cfg.getTimeoutMs(), effort(route)));
            if (!result.succeeded()) {
                log.warn("Consultation extraction on {}:{} failed ({}) — trying the next route",
                        route.vendor(), route.model(), result.error());
                continue;
            }
            // Quotes are checked against what was sent, not what was kept: a
            // model cannot cite the part that was cut.
            ConsultationDraftParser.Result parsed = ConsultationDraftParser.parse(
                    result.text(), sent, offered, today, route.vendor() + ":" + route.model());
            if (parsed == null) {
                log.warn("Consultation extraction on {}:{} did not answer with a JSON object — trying the next route",
                        route.vendor(), route.model());
                continue;
            }
            // The model's answer stands alone. Adding what the rules found to it
            // put a spouse's allergy and an injected phrase on a patient the
            // model had read correctly (see RuleBasedExtractor).
            return new Extraction(parsed.draft(), null, truncated, parsed.chartMentions(), List.of(), "full");
        }
        log.warn("Consultation extraction: every route failed; using the rule-based reading");
        return new Extraction(rules, FAILED, truncated);
    }

    /** The tail reading's chain: its own provider and fallbacks when set, else the full reading's. */
    public List<Route> tailRoutes() {
        ConsultationExtractionProperties.Tail tail = properties.getExtraction().getTail();
        if (tail.getProvider() == null || tail.getProvider().isBlank()) return routes();
        List<Route> routes = new ArrayList<>();
        routes.add(new Route(tail.getProvider(), tail.getModel()));
        for (String spec : tail.getFallbacks() == null ? List.<String>of() : tail.getFallbacks()) {
            Route route = Route.parse(spec);
            if (route != null && !routes.contains(route)) routes.add(route);
        }
        return routes.stream().filter(route -> !key(route).isBlank() && !baseUrl(route).isBlank()).toList();
    }

    public boolean isTailEnabled() {
        return isModelEnabled() && properties.getExtraction().getTail().isEnabled() && !tailRoutes().isEmpty();
    }

    /** The last {@code chars} of the conversation, starting at a line so no sentence is cut in half. */
    static String tailOf(String transcript, int chars) {
        if (transcript == null) return "";
        if (transcript.length() <= chars) return transcript;
        int from = transcript.length() - chars;
        int line = transcript.indexOf('\n', from);
        return line >= 0 && line < transcript.length() - 1 ? transcript.substring(line + 1) : transcript.substring(from);
    }

    /**
     * Reads only the end of the conversation, against what the browser says it
     * already has ({@code known}: labels only, never who the patient is), and
     * answers with what is new or corrected. When no route answers, the answer is
     * an empty draft marked failed — never the rules' reading, which merged as a
     * partial reading would add to the model's.
     */
    public Extraction extractTail(String transcript, List<String> known, List<CatalogEntry> catalog, LocalDate today) {
        if (!isTailEnabled()) return new Extraction(emptyDraft("tail"), DISABLED, false, List.of(), List.of(), "tail");
        ConsultationExtractionProperties.Extraction cfg = properties.getExtraction();
        ConsultationExtractionProperties.Tail tailCfg = cfg.getTail();
        String tail = tailOf(transcript, tailCfg.getChars());
        if (tail.isBlank()) return new Extraction(emptyDraft("tail"), null, false, List.of(), List.of(), "tail");
        List<String> labels = known == null ? List.of() : known.stream().limit(50)
                .map(label -> label.length() > 160 ? label.substring(0, 160) : label).toList();
        String system = ConsultationPromptBuilder.systemTail(cfg.getLanguage());
        String user = ConsultationPromptBuilder.userTail(today, labels, tail);
        for (Route route : tailRoutes()) {
            ChatCompletionClient.Result result = chat.complete(new ChatCompletionClient.Request(
                    baseUrl(route), key(route), route.model(), system, user,
                    tailCfg.getMaxOutputTokens(), true, tailCfg.getTimeoutMs(), effort(route)));
            if (!result.succeeded()) {
                log.warn("Consultation tail reading on {}:{} failed ({}) — trying the next route",
                        route.vendor(), route.model(), result.error());
                continue;
            }
            ConsultationDraftParser.Result parsed = ConsultationDraftParser.parseTail(
                    result.text(), tail, catalog, today, route.vendor() + ":" + route.model(), labels);
            if (parsed == null) continue;
            return new Extraction(withCatalog(parsed.draft(), catalog), null, false,
                    parsed.chartMentions(), parsed.corrections(), "tail");
        }
        log.warn("Consultation tail reading: every route failed");
        return new Extraction(emptyDraft("tail"), FAILED, false, List.of(), List.of(), "tail");
    }

    /** Plan lines the tail reading found, given their act from the catalogue when they have none. */
    private static ConsultationDraft withCatalog(ConsultationDraft draft, List<CatalogEntry> catalog) {
        if (draft.treatmentPlan() == null || draft.treatmentPlan().isEmpty()) return draft;
        List<ConsultationDraft.PlanItem> plan = draft.treatmentPlan().stream().map(item -> {
            if (item.treatmentId() != null) return item;
            CatalogEntry match = CatalogMatcher.match(item.label(), catalog);
            if (match == null) return item;
            boolean spoken = "SPOKEN".equals(item.priceSource());
            return new ConsultationDraft.PlanItem(item.key(), item.label(), match.id(), match.code(), item.teeth(),
                    spoken ? item.price() : match.basePrice(),
                    spoken ? "SPOKEN" : match.basePrice() != null ? "CATALOG" : null, item.notes(), item.quote(),
                    item.performed());
        }).toList();
        return new ConsultationDraft(draft.patient(), draft.chiefComplaint(), draft.activeTreatments(), draft.allergies(),
                draft.medicalHistory(), plan, draft.nextAppointment(), draft.source(), draft.payments());
    }

    private String key(Route route) {
        return vendors.keyFor(route.vendor(), properties.getExtraction().getProvider(), "");
    }

    private String baseUrl(Route route) {
        VoiceProviderProperties.Vendor vendor = vendors.vendor(route.vendor());
        return vendor == null ? "" : vendor.chatBase();
    }

    private String effort(Route route) {
        VoiceProviderProperties.Vendor vendor = vendors.vendor(route.vendor());
        return vendor == null ? null : vendor.effort();
    }
}
