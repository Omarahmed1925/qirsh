package com.qirsh.model;

/** What a notification is about. The app has the words for each. */
public enum NotificationKind {
    RECEIVED, REQUESTED, REQUEST_DECLINED,
    PLANNED_SENT, PLANNED_HELD, PLANNED_MISSED,
    HELD_RELEASED, HELD_DECLINED, HELD_EXPIRED,
    /** A reversal: for the person who loses the money, and for the one who gets it again. */
    TAKEN_BACK, CAME_BACK,
    FROZEN, UNFROZEN
}
