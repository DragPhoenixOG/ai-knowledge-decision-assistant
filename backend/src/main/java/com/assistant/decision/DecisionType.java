package com.assistant.decision;

/** The kinds of System 1 decision the rule engine produces. */
public enum DecisionType {
    /** Yes/no, e.g. "is the visitor eligible?" */
    BOOLEAN,
    /** One option out of a fixed set, e.g. which policy category applies. */
    CHOICE,
    /** A 0–100 strength score built from weighted sub-factors. */
    SCORE
}
