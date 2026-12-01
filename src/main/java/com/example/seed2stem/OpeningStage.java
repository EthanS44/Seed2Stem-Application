package com.example.seed2stem;

/**
 * Where a batch that already existed before Seed2Stem went live was when it was added.
 * Its counts start from here; history before then isn't recorded.
 */
public enum OpeningStage {
    PROPAGATION("Propagation"),
    VEGETATIVE("Vegetative"),
    FLOWERING("Flowering"),
    HARVESTED("Harvested");

    private final String displayName;

    OpeningStage(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    /** Propagation and veg happen in B3; flowering and harvest in a flowering room. */
    public boolean isInFloweringRoom() {
        return this == FLOWERING || this == HARVESTED;
    }
}
