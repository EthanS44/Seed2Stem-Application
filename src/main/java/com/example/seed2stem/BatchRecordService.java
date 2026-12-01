package com.example.seed2stem;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

/**
 * Batch records: turns the batch fields of a task run into a BatchRecordEntry,
 * validates it on submit, and applies it to a batch when a manager approves the
 * run. Form fields are named br_* so they never collide with checklist answers.
 */
@Service
public class BatchRecordService {

    static final String NEW_VARIETY = "__new";
    private static final DateTimeFormatter CODE_DATE = DateTimeFormatter.ofPattern("yyMMdd");
    private static final Pattern VARIETY_CODE = Pattern.compile("^[A-Z]{2,3}$");
    private static final double EPS = 0.0005;

    private final BatchRepository batchRepo;
    private final BatchRecordEntryRepository entryRepo;
    private final VarietyRepository varietyRepo;
    private final ChecklistRunRepository runRepo;
    private final ChecklistRunService runService;
    private final TimeEntryRepository timeEntryRepo;

    public BatchRecordService(BatchRepository batchRepo,
                              BatchRecordEntryRepository entryRepo,
                              VarietyRepository varietyRepo,
                              ChecklistRunRepository runRepo,
                              ChecklistRunService runService,
                              TimeEntryRepository timeEntryRepo) {
        this.batchRepo = batchRepo;
        this.entryRepo = entryRepo;
        this.varietyRepo = varietyRepo;
        this.runRepo = runRepo;
        this.runService = runService;
        this.timeEntryRepo = timeEntryRepo;
    }

    /** YYMMDD-VVV-Room, e.g. 261008-ABC-B1. */
    public static String buildBatchCode(LocalDate date, String varietyCode, Room room) {
        return date.format(CODE_DATE) + "-" + varietyCode + "-" + room.name();
    }

    // ---------------------------------------------------------------- queries

    public List<Batch> allBatches() {
        return batchRepo.findAllByOrderByStartDateDescIdDesc();
    }

    public Optional<Batch> findBatch(Long id) {
        return batchRepo.findById(id);
    }

    public Optional<BatchRecordEntry> entryForRun(Long runId) {
        return entryRepo.findByRunId(runId);
    }

    /**
     * Batches created before propagation moved to B3 still sit in their destination room.
     * Move the ones still in propagation (nothing transferred yet) to B3 at startup.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void movePropagatingBatchesToPropagationRoom() {
        for (Batch b : batchRepo.findAllByOrderByStartDateDescIdDesc()) {
            if (b.getRoom() == Room.PROPAGATION) continue;
            String stage = totalsFor(b).getStage();
            if (stage.equals("Propagation") || stage.equals("Started")) {
                b.setRoom(Room.PROPAGATION);
                batchRepo.save(b);
            }
        }
    }

    private static final Pattern BATCH_CODE = Pattern.compile("^(\\d{6})-([A-Z]{2,3})-(B\\d)$");

    /**
     * Adds a batch that already existed when Seed2Stem went live, with its current stage,
     * plant count and (once harvested) wet weight as an opening balance. No past entries
     * are made. Developers only. Returns the new batch.
     */
    @Transactional
    public Batch addExistingBatch(String batchCode, String varietyName, BatchSource source, Room room,
                                  OpeningStage stage, Integer plants, Double wetKg) {
        String code = batchCode == null ? "" : batchCode.trim().toUpperCase();
        var m = BATCH_CODE.matcher(code);
        require(m.matches(), "Batch number must look like 260821-LPP-B1 (date, variety code, room).");
        LocalDate start;
        try {
            start = LocalDate.parse(m.group(1), CODE_DATE);
        } catch (java.time.format.DateTimeParseException ex) {
            throw new BatchRecordException("The batch number doesn't start with a real date (YYMMDD).");
        }
        Room codeRoom = parseEnum(Room.class, m.group(3));
        require(codeRoom != null, "The batch number ends in a room that doesn't exist.");
        require(batchRepo.findByBatchCode(code).isEmpty(), "Batch " + code + " already exists.");

        String name = varietyName == null ? "" : varietyName.trim();
        require(!name.isEmpty(), "Enter the variety name.");
        String varietyCode = m.group(2);
        Variety byCode = varietyRepo.findByCode(varietyCode).orElse(null);
        Variety byName = varietyRepo.findByNameIgnoreCase(name).orElse(null);
        if (byCode != null) {
            require(byCode.getName().equalsIgnoreCase(name),
                    "Variety code " + varietyCode + " already belongs to " + byCode.getName() + ".");
        } else {
            require(byName == null, byName == null ? "" : byName.getName() + " already has the code " + byName.getCode()
                    + ", not " + varietyCode + ".");
        }

        require(source != null, "Choose whether the batch started from clones or seeds.");
        require(stage != null, "Choose the batch's current stage.");
        require(room != null, "Choose the room the batch is in now.");
        require(stage.isInFloweringRoom() ? room.isFlowering() : room == Room.PROPAGATION,
                stage.isInFloweringRoom() ? "A " + stage.getDisplayName().toLowerCase() + " batch is in a flowering room (B1 or B2)."
                        : "A batch in " + stage.getDisplayName().toLowerCase() + " is in " + Room.PROPAGATION.getDisplayName() + ".");
        require(positive(plants), "Enter the number of plants.");
        if (stage == OpeningStage.HARVESTED) {
            require(positive(wetKg), "Enter the total wet weight harvested in kg.");
        }

        Variety variety = byCode != null ? byCode : varietyRepo.save(new Variety(name, varietyCode));
        Batch b = new Batch();
        b.setBatchCode(code);
        b.setVariety(variety);
        b.setRoom(room);
        b.setSource(source);
        b.setStartDate(start);
        b.setCreatedAt(LocalDateTime.now());
        b.setOpeningStage(stage);
        b.setOpeningPlants(plants);
        b.setOpeningWetKg(stage == OpeningStage.HARVESTED ? BatchTotals.round3(wetKg) : null);
        return batchRepo.save(b);
    }

    public BatchTotals totalsFor(Batch batch) {
        return BatchTotals.of(batch, entryRepo.findByBatchAndStatus(batch, BatchEntryStatus.APPROVED));
    }

    /** Entries of any status on a batch: what a delete would remove along with it. */
    public long entryCountFor(Batch batch) {
        return entryRepo.countByBatch(batch);
    }

    /**
     * Developers: deletes a batch and every batch-record entry on it (drafts, pending,
     * approved, rejected). The task runs themselves stay in task history. Returns the code.
     */
    @Transactional
    public String deleteBatch(Long id) {
        Batch batch = batchRepo.findById(id)
                .orElseThrow(() -> new BatchRecordException("Batch not found."));
        entryRepo.deleteAll(entryRepo.findByBatch(batch));
        batchRepo.delete(batch);
        return batch.getBatchCode();
    }

    /**
     * The batch's running log: approved lines plus lines still awaiting approval,
     * including seeds/cloning entries that will join this batch number.
     */
    public List<BatchRecordEntry> logFor(Batch batch) {
        List<BatchRecordEntry> log = new ArrayList<>(entryRepo.findByBatchAndStatusInOrderByEntryDateAscRecordedAtAscIdAsc(
                batch, EnumSet.of(BatchEntryStatus.APPROVED, BatchEntryStatus.PENDING)));
        log.addAll(entryRepo.findByProposedBatchCodeAndBatchIsNullAndStatus(batch.getBatchCode(), BatchEntryStatus.PENDING));
        // Filter changes aren't tracked any more; older filter-change lines are left out.
        log.removeIf(e -> e.getAction() == BatchAction.FILTER_CHANGE);
        log.sort(Comparator.comparing(BatchRecordEntry::getEntryDate)
                .thenComparing(BatchRecordEntry::getRecordedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(BatchRecordEntry::getId));
        return log;
    }

    /** Seeds/cloning entries waiting for approval whose batch number doesn't exist yet, grouped by that number. */
    public Map<String, List<BatchRecordEntry>> pendingNewBatches() {
        Map<String, List<BatchRecordEntry>> byCode = new LinkedHashMap<>();
        for (BatchAction action : List.of(BatchAction.RECEIVE_SEEDS, BatchAction.CLONING)) {
            for (Room room : Room.values()) {
                for (BatchRecordEntry e : entryRepo.findByActionAndRoomAndStatusOrderByEntryDateDescRecordedAtDesc(
                        action, room, BatchEntryStatus.PENDING)) {
                    if (e.getBatch() != null || e.getProposedBatchCode() == null) continue;
                    if (batchRepo.findByBatchCode(e.getProposedBatchCode()).isPresent()) continue;
                    byCode.computeIfAbsent(e.getProposedBatchCode(), k -> new ArrayList<>()).add(e);
                }
            }
        }
        return byCode;
    }

    // ------------------------------------------------------------- task form

    /**
     * Model attributes for the batch section of a task form. JS data is built
     * from plain maps/lists so Thymeleaf can serialize it without Jackson.
     */
    public Map<String, Object> formModel(Task task, ChecklistRun run) {
        BatchAction action = task.getBatchAction();
        LocalDate entryDate = entryDateFor(run);

        Map<String, List<Map<String, Object>>> batchesByRoom = new LinkedHashMap<>();
        for (Room room : Room.values()) {
            List<Map<String, Object>> options = new ArrayList<>();
            for (Batch b : batchRepo.findByRoomOrderByStartDateDescIdDesc(room)) {
                BatchTotals t = totalsFor(b);
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", b.getId());
                o.put("code", b.getBatchCode());
                o.put("variety", b.getVariety().getName());
                o.put("stage", t.getStage());
                o.put("livePlants", t.getLivePlants());
                o.put("harvestable", t.getPlantsLeftToHarvest());
                o.put("room", room.name());
                o.put("transferable", Math.max(0, t.getPlantsStarted() - t.getPlantsDestroyed() - t.getPlantsTransferred()));
                o.put("vegTransferable", Math.max(0, t.getPlantsStarted() - t.getPlantsDestroyed() - t.getPlantsToVeg()));
                o.put("onHandFanStems", t.getOnHandKg(DestructionMaterial.FAN_LEAVES_AND_STEMS));
                o.put("onHandTrim", t.getOnHandKg(DestructionMaterial.TRIM));
                o.put("onHandDry", t.getOnHandKg(DestructionMaterial.DRY_FLOWER));
                o.put("wetKg", t.getWetKg());
                o.put("fanStemKg", t.getFanLeafAndStemKg());
                o.put("trimKg", t.getTrimKg());
                o.put("dryKg", t.getDryKg());
                options.add(o);
            }
            batchesByRoom.put(room.name(), options);
        }

        Map<String, String> varietyCodes = new LinkedHashMap<>();
        List<Variety> varieties = varietyRepo.findAllByOrderByNameAsc();
        for (Variety v : varieties) varietyCodes.put(String.valueOf(v.getId()), v.getCode());


        BatchRecordEntry entry = run != null ? entryRepo.findByRun(run).orElse(null) : null;
        if (entry == null) entry = new BatchRecordEntry();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("batchAction", action);
        model.put("batchEntry", entry);
        model.put("rooms", Room.forAction(action));
        model.put("witnessOptions", witnessOptions(run != null ? run.getCompletedBy() : null));
        List<Map<String, Object>> cloneSources = new ArrayList<>();
        if (action == BatchAction.CLONING) {
            for (Batch b : cloneSourceBatches(entry.getId())) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("code", b.getBatchCode());
                o.put("label", b.getBatchCode() + " — " + b.getVariety().getName() + " (in " + b.getRoom().getDisplayName() + ")");
                o.put("varietyId", b.getVariety().getId());
                cloneSources.add(o);
            }
        }
        model.put("cloneSources", cloneSources);
        model.put("varieties", varieties);
        model.put("materialOptions", DestructionMaterial.selectable());
        model.put("batchEntryDate", entryDate);
        model.put("batchCodeDate", entryDate.format(CODE_DATE));
        model.put("batchesByRoom", batchesByRoom);
        model.put("varietyCodes", varietyCodes);
        model.put("newVarietyValue", NEW_VARIETY);
        return model;
    }

    /**
     * Batches clones can be cut from: in veg right now and not already used as the
     * source of another cloning task that's awaiting approval or approved. A rejected
     * task frees its batch again. {@code ignoreEntryId} is the entry being edited.
     */
    public List<Batch> cloneSourceBatches(Long ignoreEntryId) {
        Set<String> used = usedCloneSources(ignoreEntryId, EnumSet.of(BatchEntryStatus.PENDING, BatchEntryStatus.APPROVED));
        return batchRepo.findAllByOrderByStartDateDescIdDesc().stream()
                .filter(b -> !used.contains(b.getBatchCode()))
                .filter(b -> totalsFor(b).isInVeg())
                .toList();
    }

    private Set<String> usedCloneSources(Long ignoreEntryId, Set<BatchEntryStatus> statuses) {
        return entryRepo.findByActionAndStatusIn(BatchAction.CLONING, statuses).stream()
                .filter(x -> ignoreEntryId == null || !ignoreEntryId.equals(x.getId()))
                .map(BatchRecordEntry::getSource)
                .filter(s -> s != null)
                .collect(Collectors.toSet());
    }

    /**
     * The source batch is optional. When one is chosen it must be in veg, not already
     * cloned from, and the same variety as the clones.
     */
    private void checkCloneSource(BatchRecordEntry e, Variety variety) {
        if (e.getSource() == null) return;
        Batch src = batchRepo.findByBatchCode(e.getSource()).orElse(null);
        require(src != null && totalsFor(src).isInVeg(), "Batch " + e.getSource() + " isn't in veg, so clones can't be cut from it.");
        require(!usedCloneSources(e.getId(), EnumSet.of(BatchEntryStatus.PENDING, BatchEntryStatus.APPROVED)).contains(e.getSource()),
                "Batch " + e.getSource() + " has already been cloned from.");
        require(variety != null && variety.getId().equals(src.getVariety().getId()),
                "Clones must be the same variety as the source batch (" + src.getVariety().getName() + ").");
    }

    /**
     * Who can witness a destruction: everyone clocked in right now, except the
     * person doing the task. Names, as stored on the entry.
     */
    public List<String> witnessOptions(User technician) {
        return timeEntryRepo.findAllActive().stream()
                .map(TimeEntry::getUser)
                .filter(u -> u != null && (technician == null || !u.getId().equals(technician.getId())))
                .map(User::getName)
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    /**
     * Saves whatever batch fields were typed, leniently, as a DRAFT. Used on
     * pause and as the first step of submit so a validation error never loses
     * the technician's input.
     */
    @Transactional
    public BatchRecordEntry saveDraft(Task task, ChecklistRun run, MultiValueMap<String, String> params) {
        BatchRecordEntry e = entryRepo.findByRun(run).orElseGet(BatchRecordEntry::new);
        e.setRun(run);
        e.setAction(task.getBatchAction());
        e.setStatus(BatchEntryStatus.DRAFT);
        e.setTechnician(run.getCompletedBy());
        e.setEntryDate(entryDateFor(run));
        e.setRecordedAt(LocalDateTime.now());
        e.setRoom(parseEnum(Room.class, params.getFirst("br_room")));

        if (task.getBatchAction().isCreatesBatch()) {
            e.setBatch(null);
            String varietyId = text(params.getFirst("br_varietyId"));
            if (NEW_VARIETY.equals(varietyId)) {
                e.setVariety(null);
                e.setNewVarietyName(text(params.getFirst("br_newVarietyName")));
                String code = text(params.getFirst("br_newVarietyCode"));
                e.setNewVarietyCode(code != null ? code.toUpperCase() : null);
            } else {
                e.setVariety(parseLong(varietyId) != null ? varietyRepo.findById(parseLong(varietyId)).orElse(null) : null);
                e.setNewVarietyName(null);
                e.setNewVarietyCode(null);
            }
            e.setProposedBatchCode(proposedCode(e));
        } else {
            Long batchId = parseLong(params.getFirst("br_batchId"));
            e.setBatch(batchId != null ? batchRepo.findById(batchId).orElse(null) : null);
            e.setProposedBatchCode(null);
        }

        e.setPlantCount(parseInt(params.getFirst("br_plantCount")));
        e.setWeightKg(parseKg(params.getFirst("br_weightKg")));
        e.setFanLeafKg(parseKg(params.getFirst("br_fanLeafKg")));
        e.setStemKg(parseKg(params.getFirst("br_stemKg")));
        e.setTrimKg(parseKg(params.getFirst("br_trimKg")));
        e.setFlowerTrimmedKg(parseKg(params.getFirst("br_flowerTrimmedKg")));
        e.setSource(text(params.getFirst("br_source")));
        e.setLotNumber(text(params.getFirst("br_lotNumber")));
        e.setHarvestPart(null);   // harvest is whole plants; parts are only on older entries
        e.setMaterial(parseEnum(DestructionMaterial.class, params.getFirst("br_material")));
        e.setDestructionMethod(text(params.getFirst("br_destructionMethod")));
        e.setWitness(text(params.getFirst("br_witness")));
        // Destruction records either a plant count (whole plants) or a weight, never both.
        if (e.getAction() == BatchAction.DESTRUCTION && e.getMaterial() != null) {
            if (e.getMaterial().isCountedByPlants()) e.setWeightKg(null);
            else e.setPlantCount(null);
        }
        e.setNotes(text(params.getFirst("br_notes")));
        return entryRepo.save(e);
    }

    // ------------------------------------------------- submit / approve / reject

    /**
     * Validates the run's batch entry and submits the run, in one transaction.
     * Throws {@link BatchRecordException} (and changes nothing) when invalid.
     */
    @Transactional
    public ChecklistRun submitRun(Long runId, List<ChecklistResponse> responses) {
        ChecklistRun run = runRepo.findById(runId)
                .orElseThrow(() -> new BatchRecordException("Task run not found."));
        BatchRecordEntry entry = entryRepo.findByRun(run)
                .orElseThrow(() -> new BatchRecordException("Fill in the batch record details."));

        validateForSubmit(entry);
        entry.setStatus(BatchEntryStatus.PENDING);
        entry.setRecordedAt(LocalDateTime.now());
        entryRepo.save(entry);

        return runService.submitWithResponses(runId, responses);
    }

    /**
     * Approves the run and writes its entry to the batch record, creating or
     * joining the batch for seeds/cloning. Rolls back both if a rule fails.
     */
    @Transactional
    public ChecklistRun approveRun(Long runId, User manager, String comments) {
        entryRepo.findByRunId(runId)
                .filter(e -> e.getStatus() == BatchEntryStatus.PENDING)
                .ifPresent(this::applyApproval);
        return runService.authorizeByManager(runId, manager, comments);
    }

    @Transactional
    public ChecklistRun rejectRun(Long runId, User manager, String comments) {
        ChecklistRun run = runService.rejectByManager(runId, manager, comments);
        entryRepo.findByRunId(runId).ifPresent(e -> {
            e.setStatus(BatchEntryStatus.REJECTED);
            entryRepo.save(e);
        });
        return run;
    }

    void validateForSubmit(BatchRecordEntry e) {
        BatchAction action = e.getAction();
        require(e.getRoom() != null, "Choose a room.");

        if (action.isCreatesBatch()) {
            Variety variety = checkVariety(e);
            if (variety != null) {
                e.setVariety(variety);
                e.setNewVarietyName(null);
                e.setNewVarietyCode(null);
            }
            String code = buildBatchCode(e.getEntryDate(),
                    variety != null ? variety.getCode() : e.getNewVarietyCode(), e.getRoom());
            e.setProposedBatchCode(code);
            checkJoinable(code, action);

            if (action == BatchAction.RECEIVE_SEEDS) {
                require(positive(e.getPlantCount()), "Enter the seed count.");
                require(e.getSource() != null, "Enter the supplier or source.");
                require(e.getLotNumber() != null, "Enter the lot number.");
            } else {
                require(positive(e.getPlantCount()), "Enter the number of clones cut.");
                checkCloneSource(e, variety);
            }
            return;
        }

        Batch batch = e.getBatch();
        require(batch != null, "Choose a batch.");
        // Transfers move the batch into the chosen room; everything else happens where the batch is.
        if (!action.isTransfer()) {
            require(batch.getRoom() == e.getRoom(),
                    "Batch " + batch.getBatchCode() + " isn't in room " + e.getRoom().getDisplayName() + ".");
        }

        switch (action) {
            case TRANSFER_TO_VEG, TRANSFER_TO_FLOWER -> {
                require(Room.forAction(action).contains(e.getRoom()),
                        e.getRoom().getDisplayName() + " isn't a " + (action == BatchAction.TRANSFER_TO_VEG ? "veg" : "flowering") + " room option.");
                require(positive(e.getPlantCount()), "Enter the number of plants moved.");
            }
            case HARVEST -> {
                require(positive(e.getPlantCount()), "Enter the number of plants cut down.");
                require(positive(e.getWeightKg()), "Enter the wet weight in kg.");
            }
            case DEBUCK_DESTEM -> {
                require(nonNegative(e.getWeightKg()), "Enter the weight of fan leaves and stems in kg (0 if none).");
            }
            case TRIMMING -> {
                require(nonNegative(e.getTrimKg()), "Enter the trim weight in kg (0 if none).");
                require(nonNegative(e.getStemKg()), "Enter the stems weight in kg (0 if none).");
                require(nonNegative(e.getFlowerTrimmedKg()), "Enter the amount of flower trimmed in kg.");
            }
            case DRY_WEIGHT -> require(positive(e.getWeightKg()), "Enter the dried flower weight in kg.");
            case DESTRUCTION -> {
                require(e.getMaterial() != null, "Choose the material type.");
                if (e.getMaterial().isCountedByPlants()) {
                    require(positive(e.getPlantCount()), "Enter the number of plants destroyed.");
                } else {
                    require(positive(e.getWeightKg()), "Enter the weight destroyed in kg.");
                }
                require(e.getDestructionMethod() != null, "Enter the destruction method.");
                require(e.getWitness() != null, "Choose a witness.");
                require(witnessOptions(e.getTechnician()).contains(e.getWitness()),
                        "The witness must be someone else who is clocked in right now.");
            }
            default -> { }
        }
        checkCaps(e, true);
    }

    private void applyApproval(BatchRecordEntry e) {
        if (e.getAction().isCreatesBatch()) {
            Variety variety = e.getVariety() != null ? e.getVariety() : createVariety(e);
            String code = buildBatchCode(e.getEntryDate(), variety.getCode(), e.getRoom());
            BatchSource source = e.getAction() == BatchAction.RECEIVE_SEEDS ? BatchSource.SEEDS : BatchSource.CLONES;
            Batch batch = batchRepo.findByBatchCode(code).orElse(null);
            if (batch == null) {
                batch = new Batch();
                batch.setBatchCode(code);
                batch.setVariety(variety);
                // Propagation happens in B3; the destination room is only in the batch code.
                batch.setRoom(Room.PROPAGATION);
                batch.setSource(source);
                batch.setStartDate(e.getEntryDate());
                batch.setCreatedAt(LocalDateTime.now());
                batch = batchRepo.save(batch);
            } else if (batch.getSource() != source) {
                throw new BatchRecordException("Batch " + code + " already exists as a "
                        + batch.getSource().getDisplayName().toLowerCase() + " batch.");
            }
            if (e.getAction() == BatchAction.CLONING && e.getSource() != null
                    && usedCloneSources(e.getId(), EnumSet.of(BatchEntryStatus.APPROVED)).contains(e.getSource())) {
                throw new BatchRecordException("Batch " + e.getSource() + " has already been cloned from.");
            }
            e.setVariety(variety);
            e.setNewVarietyName(null);
            e.setNewVarietyCode(null);
            e.setProposedBatchCode(code);
            e.setBatch(batch);
        } else {
            checkCaps(e, false);
            // The plants have moved: the batch now lives in the room they went to.
            if (e.getAction().isTransfer() && e.getBatch() != null && e.getRoom() != null
                    && e.getBatch().getRoom() != e.getRoom()) {
                e.getBatch().setRoom(e.getRoom());
                batchRepo.save(e.getBatch());
            }
        }
        e.setStatus(BatchEntryStatus.APPROVED);
        entryRepo.save(e);
    }

    /**
     * Plant and material limits. On submit, other entries still awaiting
     * approval also count against the limit so two technicians can't claim the
     * same plants; on approval only approved entries count.
     */
    private void checkCaps(BatchRecordEntry e, boolean includePending) {
        Batch batch = e.getBatch();
        if (batch == null) return;
        BatchTotals approved = totalsFor(batch);
        List<BatchRecordEntry> pending = includePending
                ? entryRepo.findByBatchAndStatus(batch, BatchEntryStatus.PENDING).stream()
                        .filter(p -> !p.getId().equals(e.getId())).toList()
                : List.of();
        String code = batch.getBatchCode();
        int plants = e.getPlantCount() != null ? e.getPlantCount() : 0;

        switch (e.getAction()) {
            case TRANSFER_TO_VEG -> {
                int left = approved.getPlantsStarted() - approved.getPlantsDestroyed()
                        - approved.getPlantsToVeg() - pendingPlants(pending, BatchAction.TRANSFER_TO_VEG);
                require(plants <= left, "Only " + Math.max(0, left) + " plants in " + code + " are left to transfer to veg.");
            }
            case TRANSFER_TO_FLOWER -> {
                int left = approved.getPlantsStarted() - approved.getPlantsDestroyed()
                        - approved.getPlantsTransferred() - pendingPlants(pending, BatchAction.TRANSFER_TO_FLOWER);
                require(plants <= left, "Only " + Math.max(0, left) + " plants in " + code + " are left to transfer.");
            }
            case HARVEST -> {
                int left = approved.getPlantsLeftToHarvest() - pendingPlants(pending, BatchAction.HARVEST);
                require(plants <= left, "Only " + Math.max(0, left) + " plants in " + code
                        + " are in flower and left to harvest.");
            }
            case DESTRUCTION -> {
                DestructionMaterial m = e.getMaterial();
                if (m == DestructionMaterial.WHOLE_PLANTS) {
                    int left = approved.getLivePlants() - pending.stream()
                            .filter(p -> p.getAction() == BatchAction.DESTRUCTION && p.getMaterial() == m)
                            .mapToInt(p -> p.getPlantCount() != null ? p.getPlantCount() : 0).sum();
                    require(plants <= left, "Only " + Math.max(0, left) + " live plants are recorded in " + code + ".");
                } else {
                    double left = approved.getOnHandKg(m) - pending.stream()
                            .filter(p -> p.getAction() == BatchAction.DESTRUCTION && p.getMaterial() != null
                                    && (p.getMaterial() == m || (m.isFanLeavesOrStems() && p.getMaterial().isFanLeavesOrStems())))
                            .mapToDouble(p -> p.getWeightKg() != null ? p.getWeightKg() : 0.0).sum();
                    require(e.getWeightKg() <= left + EPS, "Only " + String.format("%.3f", Math.max(0.0, left))
                            + " kg of " + m.getDisplayName().toLowerCase() + " is on hand for " + code + ".");
                }
            }
            default -> { }
        }
    }

    private static int pendingPlants(List<BatchRecordEntry> pending, BatchAction action) {
        return pending.stream().filter(p -> p.getAction() == action)
                .mapToInt(p -> p.getPlantCount() != null ? p.getPlantCount() : 0).sum();
    }

    /** Returns the existing variety to use, or null when a valid new one will be created on approval. */
    private Variety checkVariety(BatchRecordEntry e) {
        if (e.getVariety() != null) return e.getVariety();
        String name = e.getNewVarietyName();
        String code = e.getNewVarietyCode();
        require(name != null || code != null, "Choose a variety, or add a new one.");
        require(name != null, "Enter the new variety's name.");
        require(code != null && VARIETY_CODE.matcher(code).matches(), "Variety code must be 2 or 3 letters.");

        Optional<Variety> byName = varietyRepo.findByNameIgnoreCase(name);
        if (byName.isPresent()) {
            require(byName.get().getCode().equals(code), byName.get().getName() + " already exists with code "
                    + byName.get().getCode() + ". Pick it from the list.");
            return byName.get();
        }
        varietyRepo.findByCode(code).ifPresent(v -> {
            throw new BatchRecordException("Code " + code + " is already used by " + v.getName() + ".");
        });
        return null;
    }

    private Variety createVariety(BatchRecordEntry e) {
        Variety existing = checkVariety(e);
        if (existing != null) return existing;
        return varietyRepo.save(new Variety(e.getNewVarietyName(), e.getNewVarietyCode()));
    }

    private void checkJoinable(String code, BatchAction action) {
        BatchSource source = action == BatchAction.RECEIVE_SEEDS ? BatchSource.SEEDS : BatchSource.CLONES;
        batchRepo.findByBatchCode(code).ifPresent(b -> require(b.getSource() == source,
                "Batch " + code + " already exists as a " + b.getSource().getDisplayName().toLowerCase() + " batch."));
    }

    private String proposedCode(BatchRecordEntry e) {
        String code = e.getVariety() != null ? e.getVariety().getCode() : e.getNewVarietyCode();
        if (code == null || e.getRoom() == null || !VARIETY_CODE.matcher(code).matches()) return null;
        return buildBatchCode(e.getEntryDate(), code, e.getRoom());
    }

    private static LocalDate entryDateFor(ChecklistRun run) {
        return run != null && run.getStartTime() != null ? run.getStartTime().toLocalDate() : LocalDate.now();
    }

    // ---------------------------------------------------------------- parsing

    private static void require(boolean ok, String message) {
        if (!ok) throw new BatchRecordException(message);
    }

    private static boolean positive(Integer v) { return v != null && v > 0; }
    private static boolean positive(Double v) { return v != null && v > 0; }
    private static boolean nonNegative(Double v) { return v != null && v >= 0; }

    private static String text(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private static Long parseLong(String v) {
        try { return v == null || v.isBlank() ? null : Long.valueOf(v.trim()); }
        catch (NumberFormatException e) { return null; }
    }

    private static Integer parseInt(String v) {
        try { return v == null || v.isBlank() ? null : Integer.valueOf(v.trim()); }
        catch (NumberFormatException e) { return null; }
    }

    /** kg rounded to 3 decimals, matching the B300. */
    private static Double parseKg(String v) {
        try { return v == null || v.isBlank() ? null : BatchTotals.round3(Double.parseDouble(v.trim())); }
        catch (NumberFormatException e) { return null; }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String v) {
        try { return v == null || v.isBlank() ? null : Enum.valueOf(type, v.trim()); }
        catch (IllegalArgumentException e) { return null; }
    }
}
