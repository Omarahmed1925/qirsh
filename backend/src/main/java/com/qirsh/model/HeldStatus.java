package com.qirsh.model;

/**
 * {@code HELD} waits for an admin. The others are final: an admin released or declined it, the sender cancelled it, or
 * nobody decided in time.
 */
public enum HeldStatus { HELD, RELEASED, DECLINED, CANCELLED, EXPIRED }
