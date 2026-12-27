package com.qirsh.model;

/** Which rule a held payment matched. Only admins see it. */
public enum HoldReason {
    /** A large amount to someone the sender first paid less than 24 hours ago, or never. */
    NEW_RECIPIENT,
    /** A large total in 24 hours. */
    DAILY_TOTAL
}
