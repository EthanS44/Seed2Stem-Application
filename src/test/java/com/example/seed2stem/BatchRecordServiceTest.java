package com.example.seed2stem;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BatchRecordServiceTest {

    @Mock private BatchRepository batchRepo;
    @Mock private BatchRecordEntryRepository entryRepo;
    @Mock private VarietyRepository varietyRepo;
    @Mock private ChecklistRunRepository runRepo;
    @Mock private ChecklistRunService runService;
    @Mock private TimeEntryRepository timeEntryRepo;

    @InjectMocks
    private BatchRecordService service;

    private User tech;
    private User manager;
    private ChecklistRun run;
    private Variety blueDream;

    @BeforeEach
    void setUp() {
        tech = new User("tech", "h", "Tech", "One", AccountType.TECHNICIAN);
        tech.setId(1L);
        manager = new User("mgr", "h", "Manager", "One", AccountType.MANAGER);
        manager.setId(2L);
        run = new ChecklistRun();
        run.setId(10L);
        run.setCompletedBy(tech);
        run.setStartTime(LocalDateTime.of(2026, 10, 8, 9, 0));
        run.setStatus(ChecklistRunStatus.IN_PROGRESS);
        blueDream = new Variety("Blue Dream", "BLD");
        blueDream.setId(5L);
    }

    private BatchRecordEntry entry(BatchAction action) {
        BatchRecordEntry e = new BatchRecordEntry();
        e.setId(100L);
        e.setRun(run);
        e.setAction(action);
        e.setTechnician(tech);
        e.setEntryDate(LocalDate.of(2026, 10, 8));
        e.setRoom(Room.B1);
        e.setStatus(BatchEntryStatus.PENDING);
        return e;
    }

    /** An approved batch of Blue Dream that's been transferred to veg in B3, so clones can be cut from it. */
    private Batch vegBatch() {
        Batch b = new Batch();
        b.setId(60L);
        b.setBatchCode("261001-BLD-B1");
        b.setVariety(blueDream);
        b.setRoom(Room.B3);
        b.setSource(BatchSource.CLONES);
        BatchRecordEntry veg = approved(BatchAction.TRANSFER_TO_VEG, 20, null);
        veg.setRoom(Room.B3);
        lenient().when(batchRepo.findByBatchCode(b.getBatchCode())).thenReturn(Optional.of(b));
        lenient().when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 20, null), veg));
        return b;
    }

    /** Puts someone on the clock, so they can be chosen as a witness. */
    private User clockedIn(String first, String last) {
        User u = new User(first.toLowerCase(), "h", first, last, AccountType.TECHNICIAN);
        u.setId((long) (first + last).hashCode());
        TimeEntry t = new TimeEntry();
        t.setUser(u);
        t.setDate(LocalDate.now());
        t.setClockInTime(LocalDateTime.now().minusHours(1));
        List<TimeEntry> active = new ArrayList<>(timeEntryRepo.findAllActive());
        active.add(t);
        lenient().when(timeEntryRepo.findAllActive()).thenReturn(active);
        return u;
    }

    private Batch batch(BatchSource source) {
        Batch b = new Batch();
        b.setId(50L);
        b.setBatchCode("261008-BLD-B1");
        b.setVariety(blueDream);
        b.setRoom(Room.B1);
        b.setSource(source);
        b.setStartDate(LocalDate.of(2026, 10, 8));
        return b;
    }

    private static BatchRecordEntry approved(BatchAction action, Integer plants, Double weight) {
        BatchRecordEntry e = new BatchRecordEntry();
        e.setId((long) (Math.random() * 1_000_000) + 1000);
        e.setAction(action);
        e.setStatus(BatchEntryStatus.APPROVED);
        e.setEntryDate(LocalDate.of(2026, 10, 8));
        e.setRoom(Room.B1);
        e.setPlantCount(plants);
        e.setWeightKg(weight);
        return e;
    }

    // --- batch numbers ---

    @Test
    void buildBatchCode_usesYymmddVarietyRoom() {
        assertEquals("261008-ABC-B1", BatchRecordService.buildBatchCode(LocalDate.of(2026, 10, 8), "ABC", Room.B1));
    }

    // --- totals and loss ---

    @Test
    void totals_lossIsWetMinusEverythingWeighedAfter() {
        BatchRecordEntry debuck = approved(BatchAction.DEBUCK_DESTEM, 10, null);
        debuck.setFanLeafKg(2.0);
        debuck.setStemKg(1.0);
        BatchRecordEntry trim = approved(BatchAction.TRIMMING, null, null);
        trim.setTrimKg(0.5);
        trim.setFlowerTrimmedKg(1.5);   // flower trimmed is the final dried weight
        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.HARVEST, 10, 10.0), debuck, trim));

        assertEquals(1.5, t.getDryKg(), 1e-9);
        assertEquals(5.0, t.getLossKg(), 1e-9);
        assertEquals(50.0, t.getLossPercent(), 1e-9);
        assertEquals("Dried", t.getStage());
    }

    @Test
    void totals_oldWeighInOnlyCountsWhenNoFlowerTrimmed() {
        BatchTotals old = BatchTotals.of(List.of(approved(BatchAction.HARVEST, 10, 10.0),
                approved(BatchAction.DRY_WEIGHT, null, 2.0)));
        assertEquals(2.0, old.getDryKg(), 1e-9);
        assertTrue(old.isHasDryWeight());

        BatchRecordEntry trim = approved(BatchAction.TRIMMING, null, null);
        trim.setFlowerTrimmedKg(1.8);
        BatchTotals both = BatchTotals.of(List.of(approved(BatchAction.HARVEST, 10, 10.0),
                approved(BatchAction.DRY_WEIGHT, null, 2.0), trim));
        assertEquals(1.8, both.getDryKg(), 1e-9);
    }

    @Test
    void weighDriedFlower_isNoLongerOfferedForNewTasks() {
        assertFalse(BatchAction.selectable().contains(BatchAction.DRY_WEIGHT));
        assertTrue(BatchAction.selectable().contains(BatchAction.TRIMMING));
    }

    @Test
    void totals_noDryWeight_lossIsNull() {
        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.HARVEST, 10, 10.0)));
        assertNull(t.getLossKg());
        assertEquals("Harvested", t.getStage());
    }

    @Test
    void totals_onHandSubtractsDestroyedMaterial() {
        BatchRecordEntry debuck = approved(BatchAction.DEBUCK_DESTEM, null, 4.0);   // fan leaves and stems together
        BatchRecordEntry destroyed = approved(BatchAction.DESTRUCTION, null, 1.25);
        destroyed.setMaterial(DestructionMaterial.FAN_LEAVES_AND_STEMS);

        BatchTotals t = BatchTotals.of(List.of(debuck, destroyed));

        assertEquals(4.0, t.getFanLeafAndStemKg(), 1e-9);
        assertEquals(2.75, t.getOnHandFanLeafAndStemKg(), 1e-9);
    }

    @Test
    void totals_trimmingStemsAddToTheFanLeafAndStemWeight() {
        BatchRecordEntry debuck = approved(BatchAction.DEBUCK_DESTEM, null, 4.0);
        BatchRecordEntry trim = approved(BatchAction.TRIMMING, null, null);
        trim.setTrimKg(0.5);
        trim.setStemKg(0.75);
        trim.setFlowerTrimmedKg(1.5);

        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.HARVEST, 10, 10.0), debuck, trim));

        assertEquals(4.75, t.getFanLeafAndStemKg(), 1e-9);
        assertEquals(4.75, t.getOnHandFanLeafAndStemKg(), 1e-9);
        assertEquals(0.5, t.getTrimKg(), 1e-9);
        assertEquals(3.25, t.getLossKg(), 1e-9);              // 10 - (4.75 + 0.5 + 1.5)
        assertEquals(1.25, trim.getLogWeightKg(), 1e-9);      // trim + stems
        assertTrue(trim.getDetails().contains("stems 0.750 kg"));
    }

    @Test
    void totals_olderSplitFanLeafAndStemEntriesCountTowardTheCombinedWeight() {
        BatchRecordEntry oldDebuck = approved(BatchAction.DEBUCK_DESTEM, 10, null);
        oldDebuck.setStemKg(3.0);
        oldDebuck.setFanLeafKg(1.0);
        BatchRecordEntry newDebuck = approved(BatchAction.DEBUCK_DESTEM, null, 2.0);
        BatchRecordEntry oldStemsDestroyed = approved(BatchAction.DESTRUCTION, null, 0.5);
        oldStemsDestroyed.setMaterial(DestructionMaterial.STEMS);

        BatchTotals t = BatchTotals.of(List.of(oldDebuck, newDebuck, oldStemsDestroyed));

        assertEquals(6.0, t.getFanLeafAndStemKg(), 1e-9);
        assertEquals(5.5, t.getOnHandFanLeafAndStemKg(), 1e-9);
        assertEquals(5.5, t.getOnHandKg(DestructionMaterial.STEMS), 1e-9);   // one shared pool
        assertFalse(DestructionMaterial.selectable().contains(DestructionMaterial.STEMS));
        assertFalse(DestructionMaterial.selectable().contains(DestructionMaterial.FAN_LEAVES));
    }

    @Test
    void totals_olderTwoPassHarvests_plantsAreHarvestedOnlyOnceBottomsAreIn() {
        BatchRecordEntry tops = approved(BatchAction.HARVEST, 10, 6.0);
        tops.setHarvestPart(HarvestPart.TOPS);
        BatchRecordEntry bottoms = approved(BatchAction.HARVEST, 4, 3.5);
        bottoms.setHarvestPart(HarvestPart.BOTTOMS);

        BatchTotals topsOnly = BatchTotals.of(List.of(approved(BatchAction.CLONING, 12, null), tops));
        assertEquals(0, topsOnly.getPlantsHarvested());
        assertEquals(12, topsOnly.getLivePlants());
        assertEquals(10, topsOnly.getPlantsAwaitingBottoms());
        assertEquals(6.0, topsOnly.getWetKg(), 1e-9);
        assertEquals("Harvesting", topsOnly.getStage());

        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.CLONING, 12, null), tops, bottoms));
        assertEquals(4, t.getPlantsHarvested());
        assertEquals(8, t.getLivePlants());
        assertEquals(6, t.getPlantsAwaitingBottoms());
        assertEquals(9.5, t.getWetKg(), 1e-9);
        assertEquals(6.0, t.getTopsKg(), 1e-9);
        assertEquals(3.5, t.getBottomsKg(), 1e-9);
    }

    @Test
    void totals_wholePlantHarvestAfterOlderTopsClearsThePlantsWaitingForBottoms() {
        BatchRecordEntry tops = approved(BatchAction.HARVEST, 10, 6.0);
        tops.setHarvestPart(HarvestPart.TOPS);
        BatchRecordEntry whole = approved(BatchAction.HARVEST, 12, 4.0);   // no part: whole plants

        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.CLONING, 12, null), tops, whole));

        assertEquals(12, t.getPlantsHarvested());
        assertEquals(0, t.getLivePlants());
        assertEquals(0, t.getPlantsAwaitingBottoms());
        assertEquals(10.0, t.getWetKg(), 1e-9);
        assertEquals("Harvested", t.getStage());
    }

    @Test
    void submit_wholePlantHarvest_needsNoPartAndCountsThePlants() {
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.HARVEST);
        e.setBatch(b);
        e.setPlantCount(11);
        e.setWeightKg(2.0);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 10, null), approved(BatchAction.TRANSFER_TO_FLOWER, 10, null)));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.PENDING)).thenReturn(List.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().startsWith("Only 10 plants in"), ex.getMessage());
        assertTrue(ex.getMessage().endsWith("are in flower and left to harvest."), ex.getMessage());
    }

    @Test
    void submit_harvest_onlyCountsPlantsThatWentToFlower() {
        // 40 seeds, only 38 moved on through veg to flower; the 2 left in propagation can't be harvested.
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.HARVEST);
        e.setBatch(b);
        e.setPlantCount(39);
        e.setWeightKg(50.0);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED)).thenReturn(List.of(
                approved(BatchAction.CLONING, 40, null), approved(BatchAction.TRANSFER_TO_VEG, 38, null),
                approved(BatchAction.TRANSFER_TO_FLOWER, 38, null)));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.PENDING)).thenReturn(List.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().startsWith("Only 38 plants in"), ex.getMessage());

        e.setPlantCount(38);
        service.submitRun(10L, List.of());
        assertEquals(BatchEntryStatus.PENDING, e.getStatus());
    }

    @Test
    void totals_plantsLeftToHarvest_areThoseInFlowerNotYetHarvested() {
        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.CLONING, 40, null),
                approved(BatchAction.TRANSFER_TO_FLOWER, 38, null), approved(BatchAction.HARVEST, 30, 5.0)));
        assertEquals(10, t.getLivePlants());
        assertEquals(8, t.getPlantsLeftToHarvest());
    }

    @Test
    void totals_wholePlantsAreCountedNotWeighed() {
        BatchRecordEntry stems = approved(BatchAction.DESTRUCTION, null, 1.5);
        stems.setMaterial(DestructionMaterial.STEMS);
        // An older entry may still carry a weight; whole plants never count toward kg destroyed.
        BatchRecordEntry plants = approved(BatchAction.DESTRUCTION, 4, 9.0);
        plants.setMaterial(DestructionMaterial.WHOLE_PLANTS);

        BatchTotals t = BatchTotals.of(List.of(approved(BatchAction.CLONING, 20, null), stems, plants));

        assertEquals(4, t.getPlantsDestroyed());
        assertEquals(1.5, t.getDestroyedKg(), 1e-9);
        assertEquals(16, t.getLivePlants());
    }

    @Test
    void entry_wholePlantDestructionShowsCountAndNoWeight() {
        BatchRecordEntry e = approved(BatchAction.DESTRUCTION, 3, null);
        e.setMaterial(DestructionMaterial.WHOLE_PLANTS);
        e.setDestructionMethod("Compost");

        assertNull(e.getLogWeightKg());
        assertEquals("3 whole plants destroyed, by Compost", e.getDetails());
    }


    // --- draft parsing ---

    @Test
    void saveDraft_newVariety_uppercasesCodeAndRoundsKg() {
        Task task = new Task();
        task.setBatchAction(BatchAction.CLONING);
        when(entryRepo.findByRun(run)).thenReturn(Optional.empty());
        when(entryRepo.save(any(BatchRecordEntry.class))).thenAnswer(i -> i.getArgument(0));
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("br_room", "B2");
        params.add("br_varietyId", BatchRecordService.NEW_VARIETY);
        params.add("br_newVarietyName", " Blue Dream ");
        params.add("br_newVarietyCode", "bld");
        params.add("br_plantCount", "40");
        params.add("br_weightKg", "1.23456");

        BatchRecordEntry e = service.saveDraft(task, run, params);

        assertEquals(BatchEntryStatus.DRAFT, e.getStatus());
        assertEquals("Blue Dream", e.getNewVarietyName());
        assertEquals("BLD", e.getNewVarietyCode());
        assertEquals("261008-BLD-B2", e.getProposedBatchCode());
        assertEquals(40, e.getPlantCount());
        assertEquals(1.235, e.getWeightKg(), 1e-9);
    }

    // --- submit validation ---

    @Test
    void submit_cloning_valid_setsPendingAndSubmitsRun() {
        BatchRecordEntry e = entry(BatchAction.CLONING);
        e.setStatus(BatchEntryStatus.DRAFT);
        e.setVariety(blueDream);
        e.setSource(vegBatch().getBatchCode());
        e.setPlantCount(40);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(batchRepo.findByBatchCode("261008-BLD-B1")).thenReturn(Optional.empty());

        service.submitRun(10L, List.of());

        assertEquals(BatchEntryStatus.PENDING, e.getStatus());
        assertEquals("261008-BLD-B1", e.getProposedBatchCode());
        verify(runService).submitWithResponses(10L, List.of());
    }

    @Test
    void submit_newVarietyCodeWithDigits_isRejected() {
        BatchRecordEntry e = entry(BatchAction.CLONING);
        e.setNewVarietyName("Gelato");
        e.setNewVarietyCode("G1");
        e.setSource("Mother");
        e.setPlantCount(5);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().contains("2 or 3 letters"));
        verify(runService, never()).submitWithResponses(any(), any());
    }

    @Test
    void submit_newVarietyCodeTakenByAnotherVariety_isRejected() {
        BatchRecordEntry e = entry(BatchAction.RECEIVE_SEEDS);
        e.setNewVarietyName("Blueberry");
        e.setNewVarietyCode("BLD");
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(varietyRepo.findByNameIgnoreCase("Blueberry")).thenReturn(Optional.empty());
        when(varietyRepo.findByCode("BLD")).thenReturn(Optional.of(blueDream));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().contains("already used by Blue Dream"));
    }

    @Test
    void submit_batchInOtherRoom_isRejected() {
        BatchRecordEntry e = entry(BatchAction.HARVEST);
        e.setRoom(Room.B2);
        e.setBatch(batch(BatchSource.CLONES));
        e.setPlantCount(1);
        e.setWeightKg(1.0);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().contains("isn't in room B2"));
    }

    @Test
    void submit_transferMorePlantsThanLeft_countsOtherPendingTransfers() {
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.TRANSFER_TO_FLOWER);
        e.setBatch(b);
        e.setPlantCount(15);
        BatchRecordEntry otherPending = entry(BatchAction.TRANSFER_TO_FLOWER);
        otherPending.setId(101L);
        otherPending.setPlantCount(30);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 40, null)));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.PENDING)).thenReturn(List.of(e, otherPending));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().contains("Only 10 plants"));
    }

    @Test
    void submit_destroyMoreStemsThanOnHand_isRejected() {
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.DESTRUCTION);
        e.setBatch(b);
        e.setMaterial(DestructionMaterial.FAN_LEAVES_AND_STEMS);
        e.setWeightKg(2.5);
        e.setDestructionMethod("Grind and mix with soil");
        e.setWitness("Pat Lee");
        clockedIn("Pat", "Lee");
        BatchRecordEntry debuck = approved(BatchAction.DEBUCK_DESTEM, null, 2.0);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED)).thenReturn(List.of(debuck));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.PENDING)).thenReturn(List.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().contains("Only 2.000 kg of fan leaves and stems"));
    }

    @Test
    void submit_destructionWithoutWitness_isRejected() {
        BatchRecordEntry e = entry(BatchAction.DESTRUCTION);
        e.setBatch(batch(BatchSource.CLONES));
        e.setMaterial(DestructionMaterial.TRIM);
        e.setWeightKg(0.5);
        e.setDestructionMethod("Compost");
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertEquals("Choose a witness.", ex.getMessage());
    }

    @Test
    void submit_wholePlantsNeedACountNotAWeight() {
        BatchRecordEntry e = entry(BatchAction.DESTRUCTION);
        e.setBatch(batch(BatchSource.CLONES));
        e.setMaterial(DestructionMaterial.WHOLE_PLANTS);
        e.setDestructionMethod("Compost");
        e.setWitness("Pat Lee");
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertEquals("Enter the number of plants destroyed.", ex.getMessage());
    }

    @Test
    void submit_witnessMustBeSomeoneElseOnTheClock() {
        BatchRecordEntry e = entry(BatchAction.DESTRUCTION);
        e.setBatch(batch(BatchSource.CLONES));
        e.setMaterial(DestructionMaterial.TRIM);
        e.setWeightKg(0.5);
        e.setDestructionMethod("Compost");
        e.setWitness("Pat Lee");
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        clockedIn("Jo", "Park");

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertEquals("The witness must be someone else who is clocked in right now.", ex.getMessage());
    }

    @Test
    void witnessOptions_areEveryoneClockedInExceptTheTechnician() {
        clockedIn("Pat", "Lee");
        TimeEntry own = new TimeEntry();
        own.setUser(tech);
        List<TimeEntry> active = new ArrayList<>(timeEntryRepo.findAllActive());
        active.add(own);
        when(timeEntryRepo.findAllActive()).thenReturn(active);
        clockedIn("Jo", "Park");

        assertEquals(List.of("Jo Park", "Pat Lee"), service.witnessOptions(tech));
    }

    @Test
    void submit_destroyMoreDryFlowerThanWeighed_isRejected() {
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.DESTRUCTION);
        e.setBatch(b);
        e.setMaterial(DestructionMaterial.DRY_FLOWER);
        e.setWeightKg(2.0);
        e.setDestructionMethod("Grind and mix with soil");
        e.setWitness("Pat Lee");
        clockedIn("Pat", "Lee");
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.DRY_WEIGHT, null, 1.5)));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.PENDING)).thenReturn(List.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertTrue(ex.getMessage().contains("Only 1.500 kg of dry flower"));
    }

    @Test
    void totals_dryFlowerDestroyedIsTrackedOnItsOwn() {
        BatchRecordEntry dryDestroyed = approved(BatchAction.DESTRUCTION, null, 0.5);
        dryDestroyed.setMaterial(DestructionMaterial.DRY_FLOWER);
        BatchRecordEntry stems = approved(BatchAction.DESTRUCTION, null, 1.0);
        stems.setMaterial(DestructionMaterial.STEMS);

        BatchRecordEntry trimmed = approved(BatchAction.TRIMMING, null, null);
        trimmed.setFlowerTrimmedKg(2.0);
        BatchTotals t = BatchTotals.of(List.of(trimmed, dryDestroyed, stems));

        assertEquals(0.5, t.getDryFlowerDestroyedKg(), 1e-9);
        assertEquals(1.0, t.getWasteDestroyedKg(), 1e-9);
        assertEquals(1.5, t.getDestroyedKg(), 1e-9);
        assertEquals(1.5, t.getOnHandDryFlowerKg(), 1e-9);
    }

    @Test
    void submit_debuckNoLongerNeedsAPlantCount() {
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.DEBUCK_DESTEM);
        e.setBatch(b);
        e.setWeightKg(1.5);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        service.submitRun(10L, List.of());

        assertEquals(BatchEntryStatus.PENDING, e.getStatus());
    }

    @Test
    void transferToVeg_picksABatchFromAnyRoom_andMovesItOnApproval() {
        Batch b = batch(BatchSource.CLONES);           // in B1
        BatchRecordEntry e = entry(BatchAction.TRANSFER_TO_VEG);
        e.setRoom(Room.B3);
        e.setBatch(b);
        e.setPlantCount(20);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 40, null)));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.PENDING)).thenReturn(List.of(e));

        service.submitRun(10L, List.of());
        assertEquals(BatchEntryStatus.PENDING, e.getStatus());

        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));
        service.approveRun(10L, manager, "ok");

        assertEquals(Room.B3, b.getRoom());
        verify(batchRepo).save(b);
    }

    @Test
    void transferToFlower_cantGoToTheVegRoom() {
        BatchRecordEntry e = entry(BatchAction.TRANSFER_TO_FLOWER);
        e.setRoom(Room.B3);
        e.setBatch(batch(BatchSource.CLONES));
        e.setPlantCount(5);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        BatchRecordException ex = assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()));
        assertEquals("B3 isn't a flowering room option.", ex.getMessage());
    }

    @Test
    void rooms_b3IsOnlyOfferedOnTransferToVegAndDestruction() {
        assertEquals(List.of(Room.B1, Room.B2, Room.B3), Room.forAction(BatchAction.TRANSFER_TO_VEG));
        assertEquals(List.of(Room.B1, Room.B2, Room.B3), Room.forAction(BatchAction.DESTRUCTION));
        assertEquals(List.of(Room.B1, Room.B2), Room.forAction(BatchAction.TRANSFER_TO_FLOWER));
        assertEquals(List.of(Room.B1, Room.B2), Room.forAction(BatchAction.HARVEST));
    }

    @Test
    void totals_vegIsOptionalAndComesBeforeFlowering() {
        BatchTotals propagating = BatchTotals.of(List.of(approved(BatchAction.CLONING, 40, null)));
        assertEquals("Propagation", propagating.getStage());

        BatchRecordEntry veg = approved(BatchAction.TRANSFER_TO_VEG, 40, null);
        veg.setRoom(Room.B3);
        BatchTotals inVeg = BatchTotals.of(List.of(approved(BatchAction.CLONING, 40, null), veg));
        assertEquals("Vegetative", inVeg.getStage());
        assertEquals(40, inVeg.getPlantsToVeg());
        assertEquals(java.util.Map.of(Room.B3, 40), inVeg.getVegByRoom());

        BatchTotals flowering = BatchTotals.of(List.of(approved(BatchAction.CLONING, 40, null), veg,
                approved(BatchAction.TRANSFER_TO_FLOWER, 40, null)));
        assertEquals("Flowering", flowering.getStage());
    }

    @Test
    void submit_cloning_sourceBatchIsOptional() {
        BatchRecordEntry e = cloningFrom(null, blueDream);
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));

        service.submitRun(10L, List.of());

        assertEquals(BatchEntryStatus.PENDING, e.getStatus());
    }

    @Test
    void submit_cloning_sourceMustBeInVegNotYetClonedAndSameVariety() {
        Batch src = vegBatch();
        when(runRepo.findById(10L)).thenReturn(Optional.of(run));

        // Not in veg: a batch that's only been started.
        Batch notInVeg = batch(BatchSource.CLONES);
        when(batchRepo.findByBatchCode(notInVeg.getBatchCode())).thenReturn(Optional.of(notInVeg));
        when(entryRepo.findByBatchAndStatus(notInVeg, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 40, null)));
        BatchRecordEntry e = cloningFrom(notInVeg.getBatchCode(), blueDream);
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        assertTrue(assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()))
                .getMessage().contains("isn't in veg"));

        // Already cloned from by another pending task.
        BatchRecordEntry other = cloningFrom(src.getBatchCode(), blueDream);
        other.setId(77L);
        when(entryRepo.findByActionAndStatusIn(eq(BatchAction.CLONING), any())).thenReturn(List.of(other));
        e = cloningFrom(src.getBatchCode(), blueDream);
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        assertEquals("Batch 261001-BLD-B1 has already been cloned from.",
                assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of())).getMessage());

        // Different variety from the source.
        when(entryRepo.findByActionAndStatusIn(eq(BatchAction.CLONING), any())).thenReturn(List.of());
        Variety gelato = new Variety("Gelato", "GEL");
        gelato.setId(6L);
        e = cloningFrom(src.getBatchCode(), gelato);
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(e));
        assertTrue(assertThrows(BatchRecordException.class, () -> service.submitRun(10L, List.of()))
                .getMessage().contains("same variety as the source batch (Blue Dream)"));
    }

    @Test
    void cloneSources_listBatchesInVegThatHaventBeenClonedFrom() {
        Batch src = vegBatch();
        Batch used = vegBatch();
        used.setId(61L);
        used.setBatchCode("261002-BLD-B1");
        BatchRecordEntry veg = approved(BatchAction.TRANSFER_TO_VEG, 10, null);
        when(entryRepo.findByBatchAndStatus(used, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 10, null), veg));
        Batch started = batch(BatchSource.CLONES);
        when(entryRepo.findByBatchAndStatus(started, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 40, null)));
        when(batchRepo.findAllByOrderByStartDateDescIdDesc()).thenReturn(List.of(used, src, started));
        BatchRecordEntry clonedFromUsed = cloningFrom(used.getBatchCode(), blueDream);
        clonedFromUsed.setId(88L);
        when(entryRepo.findByActionAndStatusIn(eq(BatchAction.CLONING), any())).thenReturn(List.of(clonedFromUsed));

        assertEquals(List.of(src), service.cloneSourceBatches(null));
        // The entry that used it can still see its own choice while it's being edited.
        assertEquals(List.of(used, src), service.cloneSourceBatches(88L));
    }

    private BatchRecordEntry cloningFrom(String source, Variety variety) {
        BatchRecordEntry e = entry(BatchAction.CLONING);
        e.setVariety(variety);
        e.setSource(source);
        e.setPlantCount(10);
        return e;
    }

    // --- approval ---

    @Test
    void approve_firstCloningEntry_createsBatch() {
        BatchRecordEntry e = entry(BatchAction.CLONING);
        e.setVariety(blueDream);
        e.setPlantCount(40);
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));
        when(batchRepo.findByBatchCode("261008-BLD-B1")).thenReturn(Optional.empty());
        when(batchRepo.save(any(Batch.class))).thenAnswer(i -> i.getArgument(0));

        service.approveRun(10L, manager, "ok");

        // The code keeps the destination room; the batch sits in B3 while in propagation.
        verify(batchRepo).save(argThat(b -> b.getBatchCode().equals("261008-BLD-B1")
                && b.getSource() == BatchSource.CLONES && b.getRoom() == Room.B3));
        assertEquals(BatchEntryStatus.APPROVED, e.getStatus());
        assertNotNull(e.getBatch());
        verify(runService).authorizeByManager(10L, manager, "ok");
    }

    @Test
    void startup_movesBatchesStillInPropagationToB3_only() {
        Batch propagating = batch(BatchSource.CLONES);               // in B1, nothing transferred yet
        Batch flowering = batch(BatchSource.SEEDS);
        flowering.setId(51L);
        when(batchRepo.findAllByOrderByStartDateDescIdDesc()).thenReturn(List.of(propagating, flowering));
        when(entryRepo.findByBatchAndStatus(propagating, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.CLONING, 20, null)));
        when(entryRepo.findByBatchAndStatus(flowering, BatchEntryStatus.APPROVED))
                .thenReturn(List.of(approved(BatchAction.RECEIVE_SEEDS, 20, null), approved(BatchAction.TRANSFER_TO_FLOWER, 20, null)));

        service.movePropagatingBatchesToPropagationRoom();

        assertEquals(Room.B3, propagating.getRoom());
        assertEquals(Room.B1, flowering.getRoom());
        verify(batchRepo).save(propagating);
        verify(batchRepo, never()).save(flowering);
    }

    @Test
    void approve_laterCloningSameDay_joinsExistingBatch() {
        Batch existing = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.CLONING);
        e.setVariety(blueDream);
        e.setPlantCount(12);
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));
        when(batchRepo.findByBatchCode("261008-BLD-B1")).thenReturn(Optional.of(existing));

        service.approveRun(10L, manager, "ok");

        verify(batchRepo, never()).save(any());
        assertSame(existing, e.getBatch());
    }

    @Test
    void approve_seedsWhereCloneBatchHasSameNumber_isBlocked() {
        BatchRecordEntry e = entry(BatchAction.RECEIVE_SEEDS);
        e.setVariety(blueDream);
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));
        when(batchRepo.findByBatchCode("261008-BLD-B1")).thenReturn(Optional.of(batch(BatchSource.CLONES)));

        assertThrows(BatchRecordException.class, () -> service.approveRun(10L, manager, "ok"));
        verify(runService, never()).authorizeByManager(any(), any(), any());
    }

    @Test
    void approve_newVariety_isCreatedOnApproval() {
        BatchRecordEntry e = entry(BatchAction.CLONING);
        e.setNewVarietyName("Gelato");
        e.setNewVarietyCode("GEL");
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));
        when(varietyRepo.findByNameIgnoreCase("Gelato")).thenReturn(Optional.empty());
        when(varietyRepo.findByCode("GEL")).thenReturn(Optional.empty());
        when(varietyRepo.save(any(Variety.class))).thenAnswer(i -> i.getArgument(0));
        when(batchRepo.findByBatchCode("261008-GEL-B1")).thenReturn(Optional.empty());
        when(batchRepo.save(any(Batch.class))).thenAnswer(i -> i.getArgument(0));

        service.approveRun(10L, manager, "ok");

        verify(varietyRepo).save(argThat(v -> v.getName().equals("Gelato") && v.getCode().equals("GEL")));
        assertEquals("261008-GEL-B1", e.getBatch().getBatchCode());
    }

    @Test
    void approve_destructionNoLongerCovered_isBlocked() {
        Batch b = batch(BatchSource.CLONES);
        BatchRecordEntry e = entry(BatchAction.DESTRUCTION);
        e.setBatch(b);
        e.setMaterial(DestructionMaterial.FAN_LEAVES);
        e.setWeightKg(1.0);
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));
        when(entryRepo.findByBatchAndStatus(b, BatchEntryStatus.APPROVED)).thenReturn(new ArrayList<>());

        assertThrows(BatchRecordException.class, () -> service.approveRun(10L, manager, "ok"));
        assertEquals(BatchEntryStatus.PENDING, e.getStatus());
        verify(runService, never()).authorizeByManager(any(), any(), any());
    }

    @Test
    void approve_runWithoutBatchEntry_justApprovesRun() {
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.empty());

        service.approveRun(10L, manager, "ok");

        verify(runService).authorizeByManager(10L, manager, "ok");
    }

    @Test
    void reject_voidsEntry() {
        BatchRecordEntry e = entry(BatchAction.HARVEST);
        when(entryRepo.findByRunId(10L)).thenReturn(Optional.of(e));

        service.rejectRun(10L, manager, "redo");

        assertEquals(BatchEntryStatus.REJECTED, e.getStatus());
        verify(runService).rejectByManager(eq(10L), eq(manager), eq("redo"));
    }

    // --- existing batches (opening balance) ---

    private static Batch opening(OpeningStage stage, Room room, int plants, Double wetKg) {
        Batch b = new Batch();
        b.setBatchCode("260821-LPP-B1");
        b.setRoom(room);
        b.setSource(BatchSource.CLONES);
        b.setStartDate(LocalDate.of(2026, 8, 21));
        b.setOpeningStage(stage);
        b.setOpeningPlants(plants);
        b.setOpeningWetKg(wetKg);
        return b;
    }

    @Test
    void totals_openingBalanceSetsTheCurrentCountsForEachStage() {
        BatchTotals harvested = BatchTotals.of(opening(OpeningStage.HARVESTED, Room.B1, 510, 725.5), List.of());
        assertEquals(510, harvested.getClonesCut());
        assertEquals(510, harvested.getPlantsTransferred());
        assertEquals(510, harvested.getPlantsHarvested());
        assertEquals(0, harvested.getLivePlants());
        assertEquals(725.5, harvested.getWetKg(), 1e-9);
        assertEquals("Harvested", harvested.getStage());

        BatchTotals flowering = BatchTotals.of(opening(OpeningStage.FLOWERING, Room.B2, 510, null), List.of());
        assertEquals(510, flowering.getLivePlants());
        assertEquals(510, flowering.getTransferredByRoom().get(Room.B2));
        assertEquals("Flowering", flowering.getStage());

        BatchTotals veg = BatchTotals.of(opening(OpeningStage.VEGETATIVE, Room.B3, 520, null), List.of());
        assertEquals(520, veg.getLivePlants());
        assertTrue(veg.isInVeg());                      // can be cloned from

        BatchTotals prop = BatchTotals.of(opening(OpeningStage.PROPAGATION, Room.B3, 780, null), List.of());
        assertEquals(780, prop.getClonesCut());
        assertEquals("Propagation", prop.getStage());
    }

    @Test
    void totals_tasksAfterTheOpeningBalanceAddToIt() {
        BatchRecordEntry debuck = approved(BatchAction.DEBUCK_DESTEM, null, 40.0);
        BatchRecordEntry trim = approved(BatchAction.TRIMMING, null, null);
        trim.setTrimKg(20.0);
        trim.setFlowerTrimmedKg(100.0);
        BatchTotals t = BatchTotals.of(opening(OpeningStage.HARVESTED, Room.B1, 510, 725.5), List.of(debuck, trim));
        assertEquals(725.5 - 40 - 20 - 100, t.getLossKg(), 1e-9);
        assertEquals("Dried", t.getStage());
    }

    @Test
    void addExistingBatch_createsBatchAndVarietyWithTheOpeningBalance() {
        when(batchRepo.findByBatchCode("260821-LPP-B1")).thenReturn(Optional.empty());
        when(varietyRepo.findByCode("LPP")).thenReturn(Optional.empty());
        when(varietyRepo.findByNameIgnoreCase("Lemon Pepper Punch")).thenReturn(Optional.empty());
        when(varietyRepo.save(any(Variety.class))).thenAnswer(i -> i.getArgument(0));
        when(batchRepo.save(any(Batch.class))).thenAnswer(i -> i.getArgument(0));

        Batch b = service.addExistingBatch(" 260821-lpp-b1 ", "Lemon Pepper Punch", BatchSource.CLONES, Room.B1,
                OpeningStage.HARVESTED, 510, 725.5);

        assertEquals("260821-LPP-B1", b.getBatchCode());
        assertEquals(LocalDate.of(2026, 8, 21), b.getStartDate());
        assertEquals("Lemon Pepper Punch", b.getVariety().getName());
        assertEquals("LPP", b.getVariety().getCode());
        assertEquals(Room.B1, b.getRoom());
        assertEquals(OpeningStage.HARVESTED, b.getOpeningStage());
        assertEquals(510, b.getOpeningPlants());
        assertEquals(725.5, b.getOpeningWetKg(), 1e-9);
        verify(entryRepo, never()).save(any());   // no past entries
    }

    @Test
    void deleteBatch_removesTheBatchAndAllItsEntries() {
        Batch b = new Batch();
        b.setBatchCode("261112-LPP-B2");
        List<BatchRecordEntry> entries = List.of(new BatchRecordEntry(), new BatchRecordEntry());
        when(batchRepo.findById(7L)).thenReturn(Optional.of(b));
        when(entryRepo.findByBatch(b)).thenReturn(entries);

        assertEquals("261112-LPP-B2", service.deleteBatch(7L));
        verify(entryRepo).deleteAll(entries);
        verify(batchRepo).delete(b);
    }

    @Test
    void deleteBatch_unknownIdIsRefused() {
        when(batchRepo.findById(9L)).thenReturn(Optional.empty());
        assertThrows(BatchRecordException.class, () -> service.deleteBatch(9L));
        verify(batchRepo, never()).delete(any());
    }

    @Test
    void addExistingBatch_rejectsWrongRoomForStageDuplicatesAndMissingWeight() {
        Variety lpp = new Variety("Lemon Pepper Punch", "LPP");
        lenient().when(varietyRepo.findByCode("LPP")).thenReturn(Optional.of(lpp));
        lenient().when(varietyRepo.findByNameIgnoreCase(any())).thenReturn(Optional.of(lpp));
        lenient().when(batchRepo.findByBatchCode(any())).thenReturn(Optional.empty());

        BatchRecordException veg = assertThrows(BatchRecordException.class, () -> service.addExistingBatch(
                "261015-LPP-B1", "Lemon Pepper Punch", BatchSource.CLONES, Room.B1, OpeningStage.VEGETATIVE, 520, null));
        assertTrue(veg.getMessage().contains("B3"), veg.getMessage());

        BatchRecordException noWeight = assertThrows(BatchRecordException.class, () -> service.addExistingBatch(
                "260821-LPP-B1", "Lemon Pepper Punch", BatchSource.CLONES, Room.B1, OpeningStage.HARVESTED, 510, null));
        assertEquals("Enter the total wet weight harvested in kg.", noWeight.getMessage());

        BatchRecordException badDate = assertThrows(BatchRecordException.class, () -> service.addExistingBatch(
                "261345-LPP-B1", "Lemon Pepper Punch", BatchSource.CLONES, Room.B1, OpeningStage.FLOWERING, 510, null));
        assertTrue(badDate.getMessage().contains("date"), badDate.getMessage());

        BatchRecordException otherName = assertThrows(BatchRecordException.class, () -> service.addExistingBatch(
                "260918-LPP-B2", "Lemon Haze", BatchSource.CLONES, Room.B2, OpeningStage.FLOWERING, 510, null));
        assertTrue(otherName.getMessage().contains("already belongs to Lemon Pepper Punch"), otherName.getMessage());

        when(batchRepo.findByBatchCode("260918-LPP-B2")).thenReturn(Optional.of(new Batch()));
        BatchRecordException dup = assertThrows(BatchRecordException.class, () -> service.addExistingBatch(
                "260918-LPP-B2", "Lemon Pepper Punch", BatchSource.CLONES, Room.B2, OpeningStage.FLOWERING, 510, null));
        assertEquals("Batch 260918-LPP-B2 already exists.", dup.getMessage());
        verify(batchRepo, never()).save(any());
    }
}
