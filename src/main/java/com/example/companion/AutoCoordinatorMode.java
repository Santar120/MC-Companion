package com.example.companion;

/**
 * The auto-coordinator's mode for a companion: what the autonomy brain is currently doing.
 *
 * <ul>
 *   <li>{@link #IDLE} — not managing; the companion runs its current job normally.</li>
 *   <li>{@link #HEADING_HOME} — inventory is full; navigating to the designated home area.</li>
 *   <li>{@link #DUMPING} — arrived home; dumping the inventory into the home's chests.</li>
 * </ul>
 */
public enum AutoCoordinatorMode {
    IDLE,
    HEADING_HOME,
    DUMPING
}