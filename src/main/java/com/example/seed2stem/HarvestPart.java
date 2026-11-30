package com.example.seed2stem;

/**
 * Older harvests only: for a while harvest was done in two passes, tops first, then
 * bottoms. Both added wet weight; a plant counted as harvested once its bottoms were in.
 * New harvests are whole plants and have no part. Kept so those records still load.
 */
public enum HarvestPart {
    TOPS("Tops"),
    BOTTOMS("Bottoms");

    private final String displayName;

    HarvestPart(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
