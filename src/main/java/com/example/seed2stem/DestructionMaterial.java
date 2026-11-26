package com.example.seed2stem;

import java.util.Arrays;
import java.util.List;

public enum DestructionMaterial {
    FAN_LEAVES_AND_STEMS("Fan leaves and stems"),
    /** Retired: fan leaves and stems are weighed together now. Kept so old records load. */
    STEMS("Stems"),
    /** Retired: fan leaves and stems are weighed together now. Kept so old records load. */
    FAN_LEAVES("Fan leaves"),
    TRIM("Sugar leaves / trim"),
    DRY_FLOWER("Dry flower"),
    WHOLE_PLANTS("Whole plants");

    private final String displayName;

    DestructionMaterial(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    /** Whole plants are destroyed by count; everything else by weight. */
    public boolean isCountedByPlants() {
        return this == WHOLE_PLANTS;
    }

    /** Fan leaves and stems, whether weighed together (now) or separately (older records). */
    public boolean isFanLeavesOrStems() {
        return this == FAN_LEAVES_AND_STEMS || this == STEMS || this == FAN_LEAVES;
    }

    /** Materials offered in the Destruction task's dropdown. */
    public static List<DestructionMaterial> selectable() {
        return Arrays.stream(values()).filter(m -> m != STEMS && m != FAN_LEAVES).toList();
    }
}
