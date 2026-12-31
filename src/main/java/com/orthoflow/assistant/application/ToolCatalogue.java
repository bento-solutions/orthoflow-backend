package com.orthoflow.assistant.application;

import java.util.List;

import static com.orthoflow.assistant.application.ToolSpec.create;
import static com.orthoflow.assistant.application.ToolSpec.read;
import static com.orthoflow.assistant.application.ToolSpec.update;

/**
 * What the assistant can do. Left out on purpose, and to stay out: deleting or cancelling records,
 * tax documents, voiding receipts, writing prescriptions, recording findings on the chart, permissions
 * and settings. Those stay with a person on their own screen.
 *
 * <p>A hands-free request may run some changes without asking ({@link Autonomy}). A tool says so here;
 * one that says nothing always asks. Money received, a quote accepted or refused, an invoice issued
 * (it takes its number for good), patient records, messages in free words and messages to several
 * patients always ask.
 */
final class ToolCatalogue {

    private ToolCatalogue() {
    }

    static final String FILES_READ = "files_read";

    static final List<ToolSpec> TOOLS = List.of(
            // ── Patients ──
            read("patients_search", "/patients/list", "Find patients by name, phone, code or CIN, or list them: who owes money, by insurer or practitioner. "
                    + "Gives each one's id, phone, balance, last visit and next appointment.")
                    .hint("search", "A name, phone number, patient code or CIN").choose("sort", "name", "created", "progress", "balance")
                    .choose("dir", "asc", "desc").hint("size", "Rows per page, at most 100"),
            read("patients_sounding_like", "/patients/sounding-like", "Find patients whose name sounds like the one heard, closest first, whichever alphabet or spelling. "
                    + "Use it for every name that was spoken or written in Arabic script, and whenever patients_search finds nobody.")
                    .hint("name", "The name as heard, in Arabic or Latin letters: first name, last name or both"),
            read("patients_get", "/patients/{id}", "One patient's administrative record: contact, birth date, guardian, insurance, usual practitioner."),
            read("patients_counts", "/patients/kpis", "How many patients the clinic has, by status, and new ones."),
            read("patient_clinical_record", "/patients/{patientId}/clinical-record", "One patient's clinical record: findings per tooth, notes, allergies, "
                    + "medical history. For clinicians only."),
            read("patient_dental_chart", "/patients/{patientId}/dental-chart", "One patient's dental chart: the state of each tooth (FDI numbers).").hide("chartType"),
            read("patient_treatments", "/patients/{patientId}/treatments", "The treatments done or planned for one patient."),
            read("patient_documents", "/files", "The documents kept in one patient's file (X-rays, letters, reports). Read one with files_read.")
                    .fix("ownerType", "PATIENT_DOCUMENT").rename("ownerId", "patientId"),
            read("patient_prescriptions", "/prescriptions", "The prescriptions already written for one patient. For clinicians only."),
            read("consultations_list", "/consultations", "One patient's consultations, newest first, with their reports. For clinicians only."),
            read("insurers_list", "/reference/insurers", "The insurers the clinic works with, with their ids.").hide("includeInactive"),

            // ── Agenda ──
            read("appointments_list", "/appointments", "Appointments between two moments, with patient, practitioner, chair, type and status. Give patientId for one "
                    + "patient's appointments (past and to come). At most 400 days at once.")
                    .hint("from", "Start, with offset, e.g. 2027-01-15T00:00:00+00:00").hint("to", "End (exclusive), with offset").filterByPatient(),
            read("front_desk_board", "/front-desk", "The clinic right now: who is waiting, since when, which chairs are taken, today's waiting times."),
            read("waiting_list", "/scheduling/waiting-list", "Patients waiting for an earlier slot."),
            read("appointment_types_list", "/scheduling/appointment-types", "Appointment types with their ids and usual durations.").hide("includeInactive"),
            read("chairs_list", "/scheduling/chairs", "The treatment chairs, with their ids."),
            read("practitioners_list", "/practitioners", "The clinic's practitioners, with their ids.").hide("includeInactive"),
            read("absences_list", "/scheduling/absences", "Practitioners' absences between two moments."),
            read("calendar_events_list", "/scheduling/events", "Calendar events (meetings, closures) between two moments."),
            read("opening_hours", "/settings/practice/opening-hours", "The clinic's opening hours, day by day."),
            read("practice_profile", "/settings/practice/profile", "The clinic's own details: name, address, phone, legal identifiers."),

            read("booking_requests_list", "/booking/requests", "Appointment requests patients made online or on WhatsApp, to confirm or decline.")
                    .choose("status", "PENDING", "CONFIRMED", "DECLINED").hint("status", "PENDING for those waiting for an answer"),
            read("registrations_list", "/registrations/pending", "Files patients filled in themselves, waiting for the clinic to accept them, with the patients they may already be."),

            // ── Money ──
            read("patient_account", "/patients/{patientId}/account", "One patient's account: invoices with what is left to pay, receipts, credit."),
            read("patient_payment_plans", "/patients/{patientId}/payment-plans", "One patient's instalment plans."),
            read("invoices_list", "/invoices", "Invoices, newest first, for everyone or one patient."),
            read("invoices_get", "/invoices/{id}", "One invoice with its lines and payments."),
            read("quotes_list", "/quotes", "Quotes (devis), for everyone or one patient, with their lines and status."),
            read("cheques_list", "/cheques", "Cheques the clinic holds: to deposit, deposited, cashed, returned, kept as a guarantee."),
            read("instalments_due", "/payment-plans/due", "Instalments due by a date or overdue: who to collect from."),
            read("debts_list", "/finance/debts", "Who owes money to the clinic, and the total.").choose("sort", "balance", "name").hide("debtOnly"),
            read("finance_dashboard", "/finance/dashboard", "Takings, production and expenses of a period."),
            read("finance_collections", "/finance/collections", "Payments taken in a period, by method and practitioner."),
            read("cash_closing", "/finance/cash-closing/{date}", "The cash count of one day: what was taken, by method."),
            read("expenses_list", "/finance/expenses", "The clinic's expenses of a period."),
            read("expense_categories", "/finance/expenses/categories", "Expense categories, with their ids."),
            read("income_statement", "/analytics/income-statement", "Income statement of a period.").choose("basis", "COLLECTED", "PRODUCED").hide("lang", "includeRetrocessions"),

            // ── Activity ──
            read("activity_procedures", "/analytics/procedures", "Procedures done in a period: how many of each, by whom, for how much."),
            read("activity_doctor_time", "/analytics/doctor-time", "Time practitioners spent with patients in a period.").hide("lang", "minMinutes", "maxMinutes"),
            read("activity_chairs", "/analytics/chair-utilization", "How busy the chairs were in a period."),
            read("activity_clinical_kpis", "/analytics/clinical-kpis", "Clinical activity figures of a period: new patients, no-shows, treatments."),
            read("goals", "/analytics/goals/{year}", "The clinic's goals of a year and where it stands."),

            // ── Work to follow up ──
            read("tasks_mine", "/tasks/mine", "The signed-in person's tasks: overdue, today, upcoming."),
            read("tasks_all", "/tasks", "Everyone's tasks, or one person's or one patient's."),
            read("recalls_list", "/recalls/{kind}", "Patients to call back: no visit for 1, 3 or 6 months, nothing scheduled, lost to follow-up, retention check due.")
                    .hide("minProgress", "maxProgress", "sort"),
            read("lab_orders_list", "/lab-orders", "Lab orders: what is at the lab, late, or back."),
            read("labs_list", "/lab-orders/labs", "The labs the clinic works with, with their ids."),
            read("insurance_forms_list", "/insurance-forms", "Insurance care forms and where they stand."),
            read("messages_inbox", "/messaging/inbox", "Messages patients sent to the clinic's number."),
            read("messages_sent", "/messaging/logs", "Messages the clinic sent (reminders, confirmations) and whether they arrived."),
            read("patient_consent", "/patients/{patientId}/consent", "Whether a patient agreed to receive WhatsApp messages or emails. Absent means they were never asked."),
            read("whatsapp_status", "/messaging/whatsapp/status", "Whether the clinic's WhatsApp is connected, and replies waiting."),
            read("staff_people", "/staff-messages/recipients", "Colleagues the person can write to or assign a task to, with their ids."),
            read("staff_threads", "/staff-messages/threads", "The person's internal message threads."),
            read("staff_thread_get", "/staff-messages/threads/{id}", "One internal message thread."),

            // ── Stock and instruments ──
            read("stock_items", "/stock/items", "Stock items: quantity, threshold, supplier.").choose("sortBy", "name", "quantity").choose("sortDir", "ASC", "DESC"),
            read("stock_low", "/stock/items/low-stock", "Items at or under their reorder threshold."),
            read("stock_expiring", "/stock/items/expiring", "Items that expire soon."),
            read("suppliers_list", "/stock/suppliers", "Suppliers, with their ids."),
            read("sterilization_dashboard", "/sterilization/dashboard", "Instruments to sterilize, cycles waiting for control, overdue handpieces."),
            read("treatments_catalogue", "/stock/treatments", "The clinic's treatments and prices."),
            read("ngap_search", "/reference/ngap-acts", "The official NGAP nomenclature: codes, wording and coefficients.").hint("q", "Words or a code"),
            read("help_notes", "/help/notes", "How Vocaldent works: the help notes of every screen. Use them for \"how do I…\" questions."),

            // ── Changes: queued, and run only once the person confirms ──
            create("patients_create", "/patients", "Register a patient. Look for them with patients_search first.").hide("photoFileId"),
            update("patients_update", "/patients/{id}", "Change a patient's administrative record. Give only what changes.").hide("photoFileId").merge(),
            create("patient_note_add", "/patients/{patientId}/clinical-record/notes", "Add a note to a patient's clinical record, in the clinician's words.")
                    .fix("source", "assistant").hide("sessionId")
                    .choose("category", "GENERAL", "CHIEF_COMPLAINT", "OBSERVATION", "DENTAL_HISTORY", "MEDICAL_HISTORY", "DIAGNOSIS", "FOLLOW_UP", "TREATMENT_PLAN")
                    .hint("fdi", "The tooth, as an FDI number, when the note is about one"),
            create("patient_allergy_add", "/patients/{patientId}/clinical-record/allergies", "Record an allergy the patient reported.")
                    .fix("source", "assistant").hide("sessionId").choose("severity", "MILD", "MODERATE", "SEVERE"),
            create("patient_history_add", "/patients/{patientId}/clinical-record/medical-history", "Record a condition, medication or surgery the patient reported.")
                    .fix("source", "assistant").hide("sessionId")
                    .choose("category", "CONDITION", "MEDICATION", "SURGERY", "DENTAL_HISTORY", "FAMILY", "LIFESTYLE", "OTHER"),
            create("patient_document_attach", "/files", "Keep an attached file in a patient's file.")
                    .fix("ownerType", "PATIENT_DOCUMENT").rename("ownerId", "patientId").require("ownerId"),
            create("appointments_create", "/appointments", "Book an appointment. Check the slot with appointments_list first.")
                    .require("patientId", "dateTime", "appointmentTypeId").hide("type", "status", "applianceStep")
                    .hint("dateTime", "Start, still to come, in the clinic's time zone with its offset").upcoming("dateTime").hint("durationMinutes", "Left out: the type's usual duration")
                    .hint("ignoreBlocks", "true only when the person was told the slot falls on an absence or event and wants it anyway").alone(),
            update("appointments_update", "/appointments/{id}", "Move or change an appointment, or its status (CONFIRMED, CANCELLED, NO_SHOW…). Give only what changes.")
                    .hide("type", "applianceStep", "patientId")
                    .hint("dateTime", "The new start, still to come, with the clinic's offset; left out when the appointment does not move").upcoming("dateTime")
                    .hint("ignoreBlocks", "true only when the person was told the slot falls on an absence or event and wants it anyway"),
            create("waiting_list_add", "/scheduling/waiting-list", "Put a patient on the waiting list for an earlier slot.")
                    .hint("preferredWeekdays", "1 (Monday) to 7, separated by commas").alone(),
            create("front_desk_check_in", "/front-desk/{appointmentId}/check-in", "Mark a patient as arrived for today's appointment.").alone(),
            create("front_desk_walk_in", "/front-desk/walk-in", "Put someone who came without an appointment in the waiting room: a patient by patientId, or a first name, last name and phone for someone new.")
                    .alone(),
            create("front_desk_seat", "/front-desk/{appointmentId}/seat", "Bring a waiting patient to a treatment chair. Take the ids from front_desk_board and chairs_list.").alone(),
            create("front_desk_finish", "/front-desk/{appointmentId}/finish", "Mark today's visit as finished: the patient leaves the chair.").alone(),
            create("front_desk_back_to_waiting", "/front-desk/{appointmentId}/back-to-waiting", "Send a patient from the chair back to the waiting room.").alone(),
            create("booking_requests_confirm", "/booking/requests/{id}/confirm", "Accept an appointment request: it is booked and the patient is told, when they can be.")
                    .hint("startsAt", "Only to give another time than the one asked for, with the clinic's offset").upcoming("startsAt")
                    .hint("patientId", "The patient it is for, when they already have a file").hint("ignoreBlocks", "true only when the person was told the slot is taken by an absence or event and wants it anyway")
                    .aloneWhenFull(),
            create("booking_requests_decline", "/booking/requests/{id}/decline", "Decline an appointment request. The patient is told, when they can be.")
                    .hint("reason", "In the patient's language: they read it"),
            create("registrations_approve", "/registrations/{id}/approve", "Accept a file a patient filled in: it becomes a patient, or completes one.")
                    .hint("mergeIntoPatientId", "The patient this person already is; left out to create a new one"),
            create("registrations_reject", "/registrations/{id}/reject", "Turn down a file someone filled in."),
            create("absence_create", "/scheduling/absences", "Record a practitioner's absence."),
            create("calendar_event_create", "/scheduling/events", "Add an event to the clinic's calendar.").hide("color").alone(),
            create("tasks_create", "/tasks", "Create a task, for the person, a colleague or a role.").alone(),
            create("tasks_done", "/tasks/{id}/done", "Mark a task as done.").alone(),
            create("tasks_reopen", "/tasks/{id}/reopen", "Put a finished task back on the list.").alone(),
            create("quotes_create", "/quotes", "Prepare a draft quote (devis) for a patient. Take prices from treatments_catalogue.").hide("consultationId", "regionCode").alone(),
            update("quotes_update", "/quotes/{id}", "Change a draft quote. Give only what changes; lines are replaced as a whole.").hide("consultationId", "regionCode").merge().alone(),
            create("quotes_hand_over", "/quotes/{id}/issue", "Mark a quote as handed to the patient (« Remis »), without sending it."),
            create("quotes_accept", "/quotes/{id}/accept", "Accept a quote (devis) for its patient: it can no longer be changed, and the accepted treatments join their treatment plan.")
                    .hint("lineIds", "The ids of the accepted lines, from quotes_list: all of them, unless the person named some")
                    .hint("createTreatments", "Left out: the treatments are planned"),
            create("quotes_refuse", "/quotes/{id}/refuse", "Record that the patient refused a quote (devis). It can no longer be changed."),
            create("quotes_invoice", "/quotes/{id}/invoice", "Prepare a draft invoice from accepted lines of a quote that are not invoiced yet.")
                    .hint("quoteLineIds", "The accepted lines to invoice, from quotes_list").hint("practiceId", "Leave out").hint("treatmentPlanId", "Leave out")
                    .hint("currency", "MAD").hint("regionCode", "MA").alone(),
            create("invoices_create", "/invoices", "Prepare a draft invoice. invoices_issue issues it.")
                    .fix("currency", "MAD").fix("regionCode", "MA").hide("practiceId", "treatmentPlanId")
                    .hint("actCode", "The treatment's code from treatments_catalogue").hint("discountPct", "0 when there is none").alone(),
            create("invoices_issue", "/invoices/{id}/issue", "Issue a draft invoice: it takes its final number and can no longer be changed. Read it with invoices_get first, and say its patient and total."),
            create("credit_apply", "/patients/{patientId}/credit/apply", "Pay an invoice with the credit a patient has with the clinic.").hint("amount", "Left out: as much as possible"),
            create("instalments_pay", "/payment-plans/instalments/{instalmentId}/pay", "Record that an instalment was paid.").hint("amount", "Left out: the whole instalment"),
            create("cheques_deposit", "/cheques/{id}/deposit", "Record that a cheque was deposited at the bank today."),
            create("cheques_cash", "/cheques/{id}/cash", "Record that the bank paid a cheque today."),
            create("insurance_forms_create", "/insurance-forms", "Fill in an insurer's care form (feuille de soins) or prior agreement for a patient, from care already done or planned.")
                    .hint("send", "true to hand it to the front desk as a task"),
            create("insurance_forms_send", "/insurance-forms/{id}/send", "Send a care form to the front desk, as a task.").alone(),
            create("insurance_forms_printed", "/insurance-forms/{id}/printed", "Mark a care form as printed.").alone(),
            create("insurance_forms_handed_over", "/insurance-forms/{id}/handed-over", "Mark a care form as given to the patient.").alone(),
            create("receipts_record", "/patients/{patientId}/receipts", "Record a payment the clinic received from a patient. It writes the receipt; it does not charge anyone.")
                    .hint("autoAllocate", "true to settle the oldest unpaid invoices first").hint("allocations", "Which invoices it pays, when the person said so"),
            create("expenses_create", "/finance/expenses", "Record an expense. Take the category from expense_categories."),
            create("expenses_pay", "/finance/expenses/{id}/pay", "Record that an expense was paid."),
            create("expense_receipt_attach", "/finance/expenses/{id}/receipt", "Keep an attached file as an expense's receipt."),
            create("lab_orders_create", "/lab-orders", "Create a lab order.").hide("fittingAppointmentId").alone(),
            create("lab_orders_status", "/lab-orders/{id}/status", "Move a lab order to its next status."),
            create("stock_adjust", "/stock/items/{id}/adjustment", "Correct an item's stock by a quantity.")
                    .hint("quantity", "What to add; negative to take out").hint("notes", "Why"),
            create("messages_inbox_handled", "/messaging/inbox/{id}/handled", "Mark a message a patient sent as dealt with.").alone(),
            create("staff_message_send", "/staff-messages/threads", "Write to colleagues inside Vocaldent.").alone(),
            create("staff_message_reply", "/staff-messages/threads/{id}/messages", "Reply in an internal thread.").alone(),

            // ── WhatsApp to a patient: from the clinic's number, to the number on the patient's file ──
            create("quote_send_whatsapp", "/quotes/{id}/send-whatsapp", "Send a quote (devis) to its patient on WhatsApp, as a link to the PDF. A draft counts as handed over from then on.")
                    .choose("lang", "fr", "en", "ar").hint("lang", "Left out: the patient's own language").aloneWhenFull(),
            create("invoice_send_whatsapp", "/invoices/{id}/send-whatsapp", "Send an issued invoice (facture) to its patient on WhatsApp, as a link to the PDF. A draft has to be issued first (invoices_issue).")
                    .choose("lang", "fr", "en", "ar").hint("lang", "Left out: the patient's own language").aloneWhenFull(),
            create("appointment_remind", "/appointments/{id}/remind", "Remind a patient of an appointment still to come, now. The clinic also reminds everyone automatically before their visit.")
                    .aloneWhenFull(),
            create("invoice_remind", "/invoices/{id}/remind", "Remind a patient of what is left to pay on an invoice, now.").aloneWhenFull(),
            create("patient_message_send", "/patients/{patientId}/messages", "Write to a patient on WhatsApp in your own words, for what no other tool sends. Repeat the exact text in your reply.")
                    .hint("text", "The whole message, in the patient's language, signed with the clinic's name; no diagnosis or treatment advice"),
            update("patient_consent_set", "/patients/{patientId}/consent", "Record that a patient agreed to receive messages, or no longer does. Only when the person says the patient said so.")
                    .choose("channel", "WHATSAPP", "EMAIL").hint("optedIn", "true: the patient agreed").require("optedIn"),
            create("recall_reminders_send", "/recalls/send-reminders", "Send the clinic's recall message to patients, by their ids. It reaches the patients.")
    );
}
