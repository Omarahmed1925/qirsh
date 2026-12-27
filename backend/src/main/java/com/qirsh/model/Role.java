package com.qirsh.model;

/**
 * An admin can see everyone's transfers and reverse them. The app has no way to make one. Someone with access to the
 * database does it, for an account whose email is verified:
 *
 * <pre>
 * UPDATE users SET role = 'ADMIN' WHERE email = 'name@example.com' AND email_verified_at IS NOT NULL;
 * </pre>
 *
 * Use {@code 'USER'} to take it away. Either way that person's login ends at once, and they log in again.
 */
public enum Role { USER, ADMIN }
