package com.example.seed2stem;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Running totals for one batch, derived from its APPROVED entries. Weights are
 * kg. Also computes material on hand awaiting destruction and the drying and
 * processing loss: wet - (fan leaves + stems + trim + dry flower).
 */
public class BatchTotals {

    private int seedsReceived;
    private int clonesCut;
    private int plantsTransferred;
    private int plantsToVeg;
    private int plantsHarvested;
    private int plantsTopped;
    private int plantsBottomed;
    private int plantsDestroyed;
    private double wetKg;
    private double topsKg;
    private double bottomsKg;
    /** Fan leaves and stems: debucking (one weight now; older entries split them) plus stems from trimming. */
    private double fanLeafAndStemKg;
    private double trimKg;
    private double flowerTrimmedKg;
    /** Retired "Weigh dried flower" entries; only used for batches with no trimmed flower recorded. */
    private double weighedDryKg;
    private boolean hasWeighedDry;
    /** Weighed material destroyed (stems, fan leaves, trim, dry flower); whole plants are in {@link #plantsDestroyed}. */
    private double destroyedKg;
    private final Map<DestructionMaterial, Double> destroyedKgByMaterial = new EnumMap<>(DestructionMaterial.class);
    private final Map<Room, Integer> transferredByRoom = new EnumMap<>(Room.class);
    private final Map<Room, Integer> vegByRoom = new EnumMap<>(Room.class);
    private LocalDate firstVegDate;
    private LocalDate firstTransferDate;
    private LocalDate firstHarvestDate;

    public static BatchTotals of(List<BatchRecordEntry> approvedEntries) {
        return of(null, approvedEntries);
    }

    /** Totals for a batch: its opening balance (if it was added as already existing), plus its entries. */
    public static BatchTotals of(Batch batch, List<BatchRecordEntry> approvedEntries) {
        BatchTotals t = new BatchTotals();
        if (batch != null) t.addOpening(batch);
        for (BatchRecordEntry e : approvedEntries) t.add(e);
        return t;
    }

    /** A batch that existed before Seed2Stem: every plant got as far as its opening stage. */
    private void addOpening(Batch b) {
        if (b.getOpeningStage() == null || b.getOpeningPlants() == null) return;
        int n = b.getOpeningPlants();
        if (b.getSource() == BatchSource.SEEDS) seedsReceived += n; else clonesCut += n;
        OpeningStage s = b.getOpeningStage();
        if (s == OpeningStage.PROPAGATION) return;
        plantsToVeg += n;
        if (s == OpeningStage.VEGETATIVE) {
            vegByRoom.merge(Room.PROPAGATION, n, Integer::sum);
            return;
        }
        plantsTransferred += n;
        if (b.getRoom() != null) transferredByRoom.merge(b.getRoom(), n, Integer::sum);
        if (s == OpeningStage.HARVESTED) {
            plantsHarvested += n;
            wetKg += kg(b.getOpeningWetKg());
        }
    }

    private void add(BatchRecordEntry e) {
        int plants = e.getPlantCount() != null ? e.getPlantCount() : 0;
        switch (e.getAction()) {
            case RECEIVE_SEEDS -> seedsReceived += plants;
            case CLONING -> clonesCut += plants;
            case TRANSFER_TO_VEG -> {
                plantsToVeg += plants;
                if (e.getRoom() != null) vegByRoom.merge(e.getRoom(), plants, Integer::sum);
                firstVegDate = earliest(firstVegDate, e.getEntryDate());
            }
            case TRANSFER_TO_FLOWER -> {
                plantsTransferred += plants;
                if (e.getRoom() != null) transferredByRoom.merge(e.getRoom(), plants, Integer::sum);
                firstTransferDate = earliest(firstTransferDate, e.getEntryDate());
            }
            case HARVEST -> {
                // Whole plants (no part). Older two-pass harvests: tops then bottoms both
                // added wet weight, and a plant was only harvested once its bottoms were in.
                if (e.getHarvestPart() == HarvestPart.TOPS) {
                    plantsTopped += plants;
                    topsKg += kg(e.getWeightKg());
                } else {
                    plantsHarvested += plants;
                    if (e.getHarvestPart() == HarvestPart.BOTTOMS) {
                        plantsBottomed += plants;
                        bottomsKg += kg(e.getWeightKg());
                    }
                }
                wetKg += kg(e.getWeightKg());
                firstHarvestDate = earliest(firstHarvestDate, e.getEntryDate());
            }
            case DEBUCK_DESTEM -> {
                fanLeafAndStemKg += kg(e.getWeightKg()) + kg(e.getFanLeafKg()) + kg(e.getStemKg());
            }
            case TRIMMING -> {
                trimKg += kg(e.getTrimKg());
                fanLeafAndStemKg += kg(e.getStemKg());   // stems from trimming join the fan leaves and stems pool
                flowerTrimmedKg += kg(e.getFlowerTrimmedKg());
            }
            case DRY_WEIGHT -> {
                weighedDryKg += kg(e.getWeightKg());
                hasWeighedDry = true;
            }
            case DESTRUCTION -> {
                // Whole plants are counted, not weighed; the rest is tracked by weight.
                if (e.getMaterial() != null && e.getMaterial().isCountedByPlants()) {
                    plantsDestroyed += plants;
                } else {
                    destroyedKg += kg(e.getWeightKg());
                    if (e.getMaterial() != null) destroyedKgByMaterial.merge(e.getMaterial(), kg(e.getWeightKg()), Double::sum);
                }
            }
            default -> { }
        }
    }

    private static double kg(Double v) {
        return v != null ? v : 0.0;
    }

    private static LocalDate earliest(LocalDate a, LocalDate b) {
        if (a == null) return b;
        if (b == null) return a;
        return b.isBefore(a) ? b : a;
    }

    public int getPlantsStarted() { return seedsReceived + clonesCut; }

    /** Plants still alive in the batch: started, minus harvested, minus whole plants destroyed. */
    public int getLivePlants() { return Math.max(0, getPlantsStarted() - plantsHarvested - plantsDestroyed); }

    /**
     * Plants in flower and not yet harvested: only plants transferred to flower can be
     * harvested, so seedlings or clones that never left propagation don't count.
     */
    public int getPlantsLeftToHarvest() {
        return Math.max(0, Math.min(getLivePlants(), plantsTransferred - plantsHarvested));
    }

    /**
     * Older two-pass harvests: plants with their tops off and no bottoms yet. Harvest is
     * whole plants now, so once a batch's live plants are harvested none are left waiting.
     */
    public int getPlantsAwaitingBottoms() { return Math.min(getLivePlants(), Math.max(0, plantsTopped - plantsBottomed)); }

    public double getDestroyedKg(DestructionMaterial m) { return destroyedKgByMaterial.getOrDefault(m, 0.0); }

    /** Fan leaves and stems destroyed, including older entries that destroyed them separately. */
    public double getFanLeafAndStemDestroyedKg() {
        return getDestroyedKg(DestructionMaterial.FAN_LEAVES_AND_STEMS)
                + getDestroyedKg(DestructionMaterial.STEMS) + getDestroyedKg(DestructionMaterial.FAN_LEAVES);
    }

    /** Fan leaves, stems and trim destroyed (everything weighed except dry flower). */
    public double getWasteDestroyedKg() { return round3(destroyedKg - getDestroyedKg(DestructionMaterial.DRY_FLOWER)); }

    public double getDryFlowerDestroyedKg() { return round3(getDestroyedKg(DestructionMaterial.DRY_FLOWER)); }

    /** kg recorded but not yet destroyed, for the material types that are weighed beforehand. */
    public double getOnHandKg(DestructionMaterial m) {
        // Fan leaves and stems are one pool, whichever of the three materials destroyed them.
        if (m.isFanLeavesOrStems()) {
            return Math.max(0.0, round3(fanLeafAndStemKg - getFanLeafAndStemDestroyedKg()));
        }
        double recorded = switch (m) {
            case TRIM -> trimKg;
            case DRY_FLOWER -> getDryKg();
            default -> 0.0;
        };
        return Math.max(0.0, round3(recorded - getDestroyedKg(m)));
    }

    public double getOnHandFanLeafAndStemKg() { return getOnHandKg(DestructionMaterial.FAN_LEAVES_AND_STEMS); }
    public double getOnHandTrimKg() { return getOnHandKg(DestructionMaterial.TRIM); }
    public double getOnHandDryFlowerKg() { return getOnHandKg(DestructionMaterial.DRY_FLOWER); }

    /** Loss in kg once a dry weight exists, else null. */
    public Double getLossKg() {
        if (!isHasDryWeight()) return null;
        return round3(wetKg - (fanLeafAndStemKg + trimKg + getDryKg()));
    }

    /** Loss as a percentage of wet weight, else null. */
    public Double getLossPercent() {
        Double loss = getLossKg();
        if (loss == null || wetKg <= 0) return null;
        return Math.round(loss / wetKg * 1000.0) / 10.0;
    }

    public static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    public int getSeedsReceived() { return seedsReceived; }
    public int getClonesCut() { return clonesCut; }
    public int getPlantsTransferred() { return plantsTransferred; }
    public int getPlantsToVeg() { return plantsToVeg; }
    public Map<Room, Integer> getVegByRoom() { return vegByRoom; }
    public LocalDate getFirstVegDate() { return firstVegDate; }
    public int getPlantsHarvested() { return plantsHarvested; }
    public int getPlantsTopped() { return plantsTopped; }
    public double getTopsKg() { return round3(topsKg); }
    public double getBottomsKg() { return round3(bottomsKg); }
    public int getPlantsDestroyed() { return plantsDestroyed; }
    public double getWetKg() { return round3(wetKg); }
    public double getFanLeafAndStemKg() { return round3(fanLeafAndStemKg); }
    public double getTrimKg() { return round3(trimKg); }
    public double getFlowerTrimmedKg() { return round3(flowerTrimmedKg); }
    /**
     * Final dried flower weight: the flower trimmed in the Trimming task. Batches from before
     * that change, with an old "Weigh dried flower" entry and no trimmed flower, use that.
     */
    public double getDryKg() { return round3(flowerTrimmedKg > 0 ? flowerTrimmedKg : weighedDryKg); }
    public boolean isHasDryWeight() { return flowerTrimmedKg > 0 || hasWeighedDry; }
    public double getDestroyedKg() { return round3(destroyedKg); }
    public Map<Room, Integer> getTransferredByRoom() { return transferredByRoom; }
    public LocalDate getFirstTransferDate() { return firstTransferDate; }
    public LocalDate getFirstHarvestDate() { return firstHarvestDate; }

    /** In veg right now: transferred to veg and not yet moved on to flowering or harvest. */
    public boolean isInVeg() { return "Vegetative".equals(getStage()); }

    /** Derived growth stage, from the furthest step recorded. */
    public String getStage() {
        if (isHasDryWeight()) return "Dried";
        if (getPlantsAwaitingBottoms() > 0) return "Harvesting";
        if (plantsHarvested > 0) return "Harvested";
        if (plantsTransferred > 0) return "Flowering";
        // Veg is optional: a batch is only "Vegetative" once it's been transferred to veg.
        if (plantsToVeg > 0) return "Vegetative";
        if (getPlantsStarted() > 0) return "Propagation";
        return "Started";
    }
}
