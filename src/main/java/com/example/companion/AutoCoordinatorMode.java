package com.example.companion;

/**
 * The auto-coordinator's mode for a companion: what the autonomy brain is currently doing.
 *
 * <ul>
 *   <li>{@link #IDLE} — not managing; the companion runs its current job normally.</li>
 *   <li>{@link #HEADING_HOME} — inventory is full; navigating to the designated home area.</li>
 *   <li>{@link #DUMPING} — arrived home; dumping the inventory into the home's chests.</li>
 *   <li>{@link #SUPPLY_RUN} — torches/pickaxes low; navigating home to restock.</li>
 *   <li>{@link #RESTOCKING} — arrived home; grabbing torches/pickaxes from the home chests.</li>
 *   <li>{@link #FOOD_RUN} — hunger very low with no food in inventory; navigating home to eat.</li>
 *   <li>{@link #EATING} — arrived home; eating food from the home chests (or asking the player).</li>
 * </ul>
 */
public enum AutoCoordinatorMode {
    IDLE,
    HEADING_HOME,
    DUMPING,
    SUPPLY_RUN,
    RESTOCKING,
    LOADOUT,
    FOOD_RUN,
    EATING
}