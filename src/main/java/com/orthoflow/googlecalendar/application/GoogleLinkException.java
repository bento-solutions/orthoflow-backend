package com.orthoflow.googlecalendar.application;

/** A link that could not be made, with a code the screen turns into a sentence in the person's language. */
public class GoogleLinkException extends RuntimeException {

    public enum Problem { NOT_CONFIGURED, NOT_ALLOWED, EXPIRED, REFUSED, CALENDAR_UNTICKED, UNREACHABLE }

    private final Problem problem;

    public GoogleLinkException(Problem problem, String message) {
        super(message);
        this.problem = problem;
    }

    public Problem problem() {
        return problem;
    }
}
