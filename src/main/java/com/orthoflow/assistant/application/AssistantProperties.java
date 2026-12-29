package com.orthoflow.assistant.application;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * {@code orthoflow.assistant}: the model behind the chat assistant. The vendor's key, address and
 * data-protection attestation are the ones shared with the voice pipeline
 * ({@code orthoflow.voice.providers}); a vendor that may not receive patient data leaves the
 * assistant switched off.
 *
 * <p>Prices are per million tokens in US dollars at the vendor's list rate. They only count each
 * request against the clinic's monthly budget.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "orthoflow.assistant")
public class AssistantProperties {

    /** A vendor of {@code orthoflow.voice.providers} that speaks the chat-completions format with tools. */
    private String provider = "deepseek";
    private String model = "deepseek-v4-pro";
    /** low, medium, high; {@code off} for DeepSeek without thinking; empty for the vendor's default. */
    private String reasoningEffort = "low";
    private int maxTokens = 8000;
    private int timeoutSeconds = 120;
    /** Model calls allowed for one request: each round of tools or of screen work is one. */
    private int maxSteps = 30;
    private int requestMinutes = 20;
    /** A conversation, and the files attached in it, are deleted after sitting idle this long. */
    private int conversationMinutes = 480;
    /** Past this many characters the oldest exchanges are dropped. */
    private int maxHistoryChars = 500_000;
    /** Changes one request may queue for a single confirmation. */
    private int maxQueuedCalls = 30;
    private BigDecimal defaultMonthlyBudgetUsd = new BigDecimal("30");

    private BigDecimal priceInputMiss = new BigDecimal("1.32");
    private BigDecimal priceInputHit = new BigDecimal("0.044");
    private BigDecimal priceOutput = new BigDecimal("3.96");
    /** Applied outside the vendor's peak hours; 1 for a vendor with one price. */
    private BigDecimal offPeakFactor = new BigDecimal("0.5");
    /** UTC, Monday to Friday, as "from-to" hour ranges. */
    private String peakHoursUtc = "01-04,06-10";

    /** Reads attached pictures and scans. Another vendor, since the main model may not see images. */
    private String visionProvider = "gemini";
    private String visionModel = "gemini-3.5-flash";
    private BigDecimal visionPriceInput = new BigDecimal("0.50");
    private BigDecimal visionPriceOutput = new BigDecimal("3.00");

    boolean isPeak(ZonedDateTime when) {
        ZonedDateTime utc = when.withZoneSameInstant(ZoneOffset.UTC);
        if (utc.getDayOfWeek() == DayOfWeek.SATURDAY || utc.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return false;
        }
        int hour = utc.getHour();
        for (String range : peakHoursUtc.split(",")) {
            String[] fromTo = range.trim().split("-");
            if (fromTo.length == 2 && hour >= Integer.parseInt(fromTo[0].trim()) && hour < Integer.parseInt(fromTo[1].trim())) {
                return true;
            }
        }
        return false;
    }
}
