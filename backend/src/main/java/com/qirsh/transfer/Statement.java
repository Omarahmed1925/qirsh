package com.qirsh.transfer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

/**
 * One month of a wallet, oldest line first. Amounts are whole piasters and times are Cairo time.
 *
 * @param lastDay the last day it covers: today if the month isn't over
 */
record Statement(String email, YearMonth month, LocalDate lastDay, boolean soFar, long opening, List<Line> lines) {

    /** One of {@code in} and {@code out} is zero. {@code balance} is the balance after this line. */
    record Line(LocalDateTime time, String description, long in, long out, long balance) {
    }

    long in() {
        return lines.stream().mapToLong(Line::in).reduce(0, Math::addExact);
    }

    long out() {
        return lines.stream().mapToLong(Line::out).reduce(0, Math::addExact);
    }

    long closing() {
        return lines.isEmpty() ? opening : lines.getLast().balance();
    }
}
