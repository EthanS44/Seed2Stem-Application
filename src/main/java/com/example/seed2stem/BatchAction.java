package com.example.seed2stem;

/**
 * What a standard task does to the batch record. Chosen per task in the task
 * builder; the run form adds this action's inputs (plus room and batch) on top
 * of any ordinary checklist questions.
 */
public enum BatchAction {
    NONE("None", "Ordinary checklist; nothing is written to a batch record."),
    RECEIVE_SEEDS("Receive seeds",
            "Asks for variety, seed count, supplier or source, lot number and destination room. Creates batch YYMMDD-VVV-Room."),
    CLONING("Cloning",
            "Asks for variety, clones cut, destination room and, optionally, the source batch (a batch in veg not yet cloned from). The first entry of the day for a variety and room creates the batch; later entries join it."),
    TRANSFER_TO_VEG("Transfer to veg",
            "Asks for the batch, the veg room and plants moved. The batch moves to that room on approval. Veg comes before flowering but is optional."),
    TRANSFER_TO_FLOWER("Transfer to flower",
            "Asks for the batch, the flowering room and plants moved. The batch moves to that room on approval. Records \"X plants transferred to B1 for flowering\"."),
    FILTER_CHANGE("Clean and change filters",
            "Asks for filters cleaned or changed, number of filters, MERV rating (8 minimum) and notes. Shows days since the room's last change; due after 7 days, overdue after 14."),
    HARVEST("Harvest",
            "Asks whether the tops or the bottoms are being harvested, plants cut and wet weight (kg). Tops come first; plants count as harvested once their bottoms are in."),
    DEBUCK_DESTEM("Debucking and destemming",
            "Asks for the weight of fan leaves and stems together (kg). Held as material awaiting destruction."),
    TRIMMING("Trimming",
            "Asks for trim (sugar leaf) weight and flower trimmed (kg). Flower trimmed is the batch's final dried flower weight and sets the drying and processing loss. Trim is held as material awaiting destruction."),
    /** Retired: the final dried weight now comes from "flower trimmed" in Trimming. Kept so old records load. */
    DRY_WEIGHT("Weigh dried flower (retired)",
            "No longer used: the final dried flower weight comes from flower trimmed in the Trimming task."),
    DESTRUCTION("Destruction",
            "Asks for material type, then the number of plants for whole plants or the weight (kg) for stems, fan leaves, trim and dry flower, plus method and a witness who is clocked in. Can't exceed material on hand.");

    private final String displayName;
    private final String description;

    BatchAction(String displayName, String description) {
        this.displayName = displayName;
        this.description = description;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getDescription() {
        return description;
    }

    /** No longer offered for new tasks; old records still use it. */
    public boolean isRetired() {
        return this == DRY_WEIGHT;
    }

    /** Actions a standard task can be given in the task builder. */
    public static java.util.List<BatchAction> selectable() {
        return java.util.Arrays.stream(values()).filter(a -> !a.isRetired()).toList();
    }

    /** Transfers move the batch's plants into another room (veg or flowering). */
    public boolean isTransfer() {
        return this == TRANSFER_TO_VEG || this == TRANSFER_TO_FLOWER;
    }

    /** Seeds and cloning start a new batch instead of adding to an existing one. */
    public boolean isCreatesBatch() {
        return this == RECEIVE_SEEDS || this == CLONING;
    }
}
