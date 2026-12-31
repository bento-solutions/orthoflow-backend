package com.orthoflow.voice.infrastructure.stt;

import java.util.List;
import java.util.Locale;

/**
 * The words a recogniser is told to expect, shared by every provider that takes a key-term list.
 *
 * <p>Uncommon clinical words only, and few of them. Measured on noisy consultation audio, a long
 * list of common phrases ("needs a crown") made AssemblyAI emit those phrases from pure handpiece
 * noise. ElevenLabs adds a second reason: above 100 terms every request is billed as at least
 * 20 seconds, and a dictated clip lasts three. Its limits also hold for each term: at most 50
 * characters and five words.
 */
final class ClinicalKeyTerms {

    static final List<String> FRENCH = List.of(
            "Calypso", "carie récurrente", "carie profonde", "couronne à remplacer", "couronne défectueuse",
            "traitement canalaire", "dévitalisée", "abcès", "mobilité", "poche parodontale",
            "récession gingivale", "gingivite", "parodontite", "tartre", "détartrage", "obturation",
            "composite", "amalgame", "inlay core", "scellement de sillons", "facette", "racine résiduelle",
            "occlusale", "mésiale", "distale", "vestibulaire", "linguale", "palatine", "pénicilline",
            "antécédents médicaux", "pulpite", "nécrose pulpaire", "granulome", "avulsion", "inlay", "onlay",
            "mésio-occlusale", "occluso-distale", "anticoagulants");

    /** The English counterpart of {@link #FRENCH}, held to the same rule. */
    static final List<String> ENGLISH = List.of(
            "Calypso", "recurrent caries", "deep caries", "crown replacement", "defective crown",
            "root canal", "devitalised", "abscess", "mobility", "periodontal pocket",
            "gingival recession", "gingivitis", "periodontitis", "calculus", "scaling", "filling",
            "composite", "amalgam", "inlay core", "fissure sealant", "veneer", "retained root",
            "occlusal", "mesial", "distal", "buccal", "lingual", "palatal", "penicillin",
            "medical history", "pulpitis", "pulp necrosis", "granuloma", "avulsion", "inlay", "onlay",
            "mesio-occlusal", "occluso-distal", "anticoagulants");

    /**
     * What people ask the assistant for, whichever language they speak: the words Moroccan staff say in
     * French in the middle of a Darija sentence, and the ones recognisers do not know. No plain verb
     * and nothing that is a whole command, for the reason given above.
     */
    static final List<String> REQUESTS = List.of(
            "Calypso", "devis", "facture", "ordonnance", "rendez-vous", "dossier", "consultation", "acompte",
            "feuille de soins", "mutuelle", "CNSS", "CNOPS", "AMO", "panoramique", "détartrage", "WhatsApp",
            "الدوسي", "الدوفي", "الفاكتورة", "الرونديفو", "لوردونونس");

    private ClinicalKeyTerms() {}

    /** English for English dictation; French, the clinic's language, for anything else or no language. */
    static List<String> forLanguage(String language) {
        if (TranscriptionProvider.isAnyLanguage(language)) return REQUESTS;
        return isEnglish(language) ? ENGLISH : FRENCH;
    }

    static boolean isEnglish(String language) {
        return language != null && language.trim().toLowerCase(Locale.ROOT).startsWith("en");
    }
}
