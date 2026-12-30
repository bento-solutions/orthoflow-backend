package com.orthoflow.assistant.application;

/**
 * What a hands-free request may do without a confirmation, chosen by the clinic's administrator. Asked
 * from the chat panel, every change is confirmed whatever this says.
 */
public enum Autonomy {
    /** Nothing: every change is confirmed. */
    ASK,
    /** The clinic's own work that is easily put right: bookings, tasks, drafts. */
    STANDARD,
    /** Also a document or a reminder to a patient, sent to the number on their file. */
    FULL
}
