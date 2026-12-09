package com.example.seed2stem;

public enum AccountType {
    TECHNICIAN, MANAGER, ADMIN, DEVELOPER,
    /** A manager who never clocks in or out and starts on the Home (Dave) screen. */
    DAVE;

    /** Managers and Dave: everything a manager can see and do. */
    public boolean isManagerLevel() { return this == MANAGER || this == DAVE; }

    /** Doesn't clock in or out, and can work tasks without a shift. */
    public boolean isClockExempt() { return this == DAVE; }

    public String label() { return this == DAVE ? "Dave" : name().charAt(0) + name().substring(1).toLowerCase(); }
}
