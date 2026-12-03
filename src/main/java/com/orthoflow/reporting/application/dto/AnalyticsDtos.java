package com.orthoflow.reporting.application.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Practice analytics: procedure activity, doctor time, the income statement and goals. */
public final class AnalyticsDtos {

    private AnalyticsDtos() {
    }

    // ── Procedure activity ──
    public record ProcedureRow(UUID treatmentId, String treatmentName, String category, UUID practitionerId, String practitionerName,
                               String status, long sessions, BigDecimal revenue, BigDecimal materialCost, BigDecimal grossMargin,
                               BigDecimal marginPercent) {
    }

    public record GroupTotal(String key, String label, long sessions, BigDecimal revenue, BigDecimal materialCost, BigDecimal grossMargin) {
    }

    public record ProcedureActivity(LocalDate from, LocalDate to, List<ProcedureRow> rows, GroupTotal total,
                                    List<GroupTotal> byCategory, List<GroupTotal> byPractitioner) {
    }

    // ── Doctor time ──
    public record TimeRow(UUID practitionerId, String practitionerName, String appointmentType, long appointments,
                          BigDecimal activeMinutes, BigDecimal averageMinutes, BigDecimal medianMinutes,
                          BigDecimal plannedAverageMinutes, BigDecimal averageWaitMinutes) {
    }

    public record TimeIssue(UUID appointmentId, java.time.OffsetDateTime when, String practitionerName, String appointmentType,
                            String patientCode, String problem, BigDecimal minutes) {
    }

    /** How trustworthy the figures are: appointments whose stamps are missing or implausible are left out of them. */
    public record DataQuality(long considered, long valid, long missingEnd, long missingStart, long tooShort, long tooLong,
                              long invalidOrder, long completedWithoutTimes, List<TimeIssue> issues) {
    }

    public record DoctorTime(LocalDate from, LocalDate to, int minMinutes, int maxMinutes, List<TimeRow> byPractitioner,
                             List<TimeRow> byProcedure, DataQuality quality) {
    }

    // ── Income statement (CPC) ──
    public enum Group { DAY, WEEK, MONTH, YEAR }

    public enum RowKind { HEADING, LINE, SUBTOTAL, RESULT }

    public record Period(String key, String label, LocalDate from, LocalDate to) {
    }

    /** One line of the statement, with an amount per period (same order as {@code periods}) and the total. */
    public record StatementRow(String code, String label, RowKind kind, int level, List<BigDecimal> amounts, BigDecimal total) {
    }

    public record IncomeStatement(LocalDate from, LocalDate to, Group group, String basis, boolean includeRetrocessions,
                                  List<Period> periods, List<StatementRow> rows, List<String> notes) {
    }

    // ── Goals ──
    public record GoalInputs(BigDecimal fixedCosts, BigDecimal personalNeeds, BigDecimal variableCostPercent, BigDecimal workingDaysPerMonth) {
    }

    /** What the wizard works out from its inputs. */
    public record GoalPlan(GoalInputs inputs, BigDecimal breakEvenMonthly, BigDecimal monthlyTarget, BigDecimal dailyTarget,
                           BigDecimal yearlyTarget) {
    }

    public record GoalSuggestions(BigDecimal fixedCosts, BigDecimal variableCostPercent, BigDecimal workingDaysPerMonth,
                                  LocalDate basedOnFrom, LocalDate basedOnTo) {
    }

    public record GoalMonth(int month, BigDecimal target, BigDecimal actual, BigDecimal progressPercent, BigDecimal variance,
                            BigDecimal projected) {
    }

    public record GoalTracking(int year, String basis, GoalInputs inputs, BigDecimal monthlyTarget, List<GoalMonth> months,
                               BigDecimal yearTarget, BigDecimal yearActual, BigDecimal yearToDateTarget, BigDecimal yearToDateActual,
                               boolean saved) {
    }

    // ── Income-tax simulation: the clinic enters the schedule; nothing is built in ──
    /** One marginal band: the part of the income up to {@code upTo} (open-ended when null) is taxed at {@code ratePercent}. */
    public record TaxBracket(BigDecimal upTo, BigDecimal ratePercent) {
    }

    public record TaxSchedule(int year, boolean configured, String source, List<TaxBracket> brackets,
                              BigDecimal dependentDeduction, int maxDependents) {
    }

    public record SaveTaxSchedule(String source, List<TaxBracket> brackets, BigDecimal dependentDeduction, Integer maxDependents) {
    }

    public record TaxSimulationInput(int year, BigDecimal taxableIncome, Integer dependents) {
    }

    public record TaxBand(BigDecimal from, BigDecimal upTo, BigDecimal ratePercent, BigDecimal amountInBand, BigDecimal tax) {
    }

    public record TaxSimulation(int year, String source, BigDecimal taxableIncome, int dependents, List<TaxBand> bands,
                                BigDecimal grossTax, BigDecimal dependentRelief, BigDecimal tax, BigDecimal effectiveRatePercent,
                                BigDecimal incomeAfterTax) {
    }

    // ── Dashboard: chair utilization and clinical KPIs ──

    /** One chair over the period: minutes booked on it against the minutes the clinic was open. */
    public record ChairLoad(UUID chairId, String name, long bookedMinutes, long openMinutes, Integer utilizationPercent) {
    }

    /**
     * Booked against open minutes per active chair. Open minutes come from the
     * opening hours (breaks excluded); booked minutes are the planned durations of
     * visits that hold a slot (not cancelled, not a no-show). Visits with no chair
     * are counted apart, in {@code unassignedMinutes}, and in no chair's figure.
     */
    public record ChairUtilization(LocalDate from, LocalDate to, long openMinutesPerChair, long bookedMinutes, long unassignedMinutes,
                                   Integer utilizationPercent, List<ChairLoad> chairs) {
    }

    /**
     * Rates for the dashboard's radar over a period, each with the counts behind it.
     * A rate is null when there is nothing to count. Acceptance: quotes accepted
     * among those decided in the period. Confirmation: visits confirmed or further
     * along among those booked. Attendance: past visits that were not no-shows.
     * Completion: past visits marked completed.
     */
    public record ClinicalKpis(LocalDate from, LocalDate to,
                               long quotesDecided, long quotesAccepted, Integer acceptancePercent,
                               long visitsBooked, long visitsConfirmed, Integer confirmationPercent,
                               long visitsPast, long noShows, Integer attendancePercent,
                               long visitsCompleted, Integer completionPercent) {
    }
}
