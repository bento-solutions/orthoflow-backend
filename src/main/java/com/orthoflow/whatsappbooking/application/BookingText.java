package com.orthoflow.whatsappbooking.application;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What can be told from a message without a model: whether it answers a question, and whether it may ask
 * for an appointment at all. The chat a number has with itself is also where people keep notes, and a
 * note must neither leave the clinic nor be answered.
 */
final class BookingText {

    /** Starts everything Vocaldent writes there, so its own words are never taken for a request. */
    static final String SIGNATURE = "Vocaldent : ";
    static final int MAX_CHARS = 600;

    enum Kind { YES, NO, CHOICE }

    /** @param number after "oui 2", or the choice itself; null when none was given */
    record Answer(Kind kind, Integer number) {
    }

    private static final Pattern YES = Pattern.compile(
            "(?:oui+|yes|ok|okay|d'?accord|dacord|je confirme|confirme|confirmer|wakha|waxa|ah|iyeh|iyyeh|ayeh|na3am|نعم|واخا|اه|ايه|اوكي|👍)(?:\\s+(\\d{1,2}))?");
    private static final Pattern NO = Pattern.compile(
            "(?:non+|no|nn|la|lla|annule|annuler|annulez|cancel|لا|الغاء)(?:\\s+(\\d{1,2}))?");
    private static final Pattern CHOICE = Pattern.compile("(\\d{1,2})");

    /**
     * Days and moments, in the spellings people type, or a number of one or two digits: an hour, a date.
     * A longer one is a phone number, an amount or a code, which is a note and stays here.
     */
    private static final Pattern WHEN = Pattern.compile("(?<!\\p{Nd})\\p{Nd}{1,2}(?!\\p{Nd})|\\b(?:lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche"
            + "|demain|aujourd'?hui|midi|matin|soir|monday|tuesday|wednesday|thursday|friday|saturday|sunday|today|tomorrow|noon"
            + "|l?had|t?tnin|letnin|tlata?|larb|khmis|lkhmis|jem|jm|sebt|ssebt|ghda|ghedda|gheda|lyoum|lyom|sbah|3chiya|lil)\\b"
            + "|الاحد|الاثنين|الاتنين|التنين|الثلاثاء|التلات|الاربعاء|الاربع|الخميس|الجمعة|السبت|غدا|غدوة|اليوم|الصباح|العشية");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}{2,}");

    private BookingText() {
    }

    /** Null when the message answers nothing. */
    static Answer answer(String body) {
        String text = plain(body);
        if (text.length() > 30) return null;
        Matcher m = YES.matcher(text);
        if (m.matches()) return new Answer(Kind.YES, number(m.group(1)));
        m = NO.matcher(text);
        if (m.matches()) return new Answer(Kind.NO, number(m.group(1)));
        m = CHOICE.matcher(text);
        return m.matches() ? new Answer(Kind.CHOICE, number(m.group(1))) : null;
    }

    static boolean mayAskForAnAppointment(String body) {
        if (body == null || body.length() > MAX_CHARS || body.startsWith(SIGNATURE.trim())) return false;
        String text = plain(body);
        return !text.contains("http") && LETTERS.matcher(text).find() && WHEN.matcher(text).find();
    }

    /** Lower case, without accents, final punctuation or Arabic digits. */
    static String plain(String s) {
        if (s == null) return "";
        String text = Normalizer.normalize(s.toLowerCase(Locale.ROOT).replace('’', '\''), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER) out.append(Character.getNumericValue(c));
            else out.appendCodePoint(c);
        });
        return out.toString().replaceAll("[\\s.!,،؟?]+$", "").replaceAll("\\s+", " ").trim();
    }

    private static Integer number(String digits) {
        return digits == null ? null : Integer.valueOf(digits);
    }
}
