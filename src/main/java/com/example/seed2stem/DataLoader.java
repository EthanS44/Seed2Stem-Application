package com.example.seed2stem;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.mindrot.jbcrypt.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DataLoader implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataLoader.class);

    private final ChecklistRepository checklistRepo;
    private final ChecklistItemRepository itemRepo;
    private final TaskRepository taskRepo;
    private final UserRepository userRepo;
    private final DataSource dataSource;

    public DataLoader(ChecklistRepository checklistRepo,
                      ChecklistItemRepository itemRepo,
                      TaskRepository taskRepo,
                      UserRepository userRepo,
                      DataSource dataSource) {
        this.checklistRepo = checklistRepo;
        this.itemRepo = itemRepo;
        this.taskRepo = taskRepo;
        this.userRepo = userRepo;
        this.dataSource = dataSource;
    }

    @Override
    @Transactional
    public void run(String... args) throws Exception {
        migrateCheckConstraints();
        dropBatchEnumCheckConstraints();
        seedAdminIfMissing();

        // Only seed tasks if none exist yet
        if (taskRepo.count() == 0) {
            createAMProductionAreaInspection();
            createPMProductionAreaInspection();
        }

        // After the count check above, so a brand-new database still gets the inspections.
        seedBatchTasks();
        archiveRetiredTasks();
        updateSeededDescriptions();
    }

    /**
     * Seeds one standard task per batch record action (Receive Seeds through
     * Destruction). Skips any action that already has a task, archived ones
     * included, so archiving a seeded task keeps it gone. The batch inputs come
     * from the action, so these checklists start with no extra questions.
     */
    static final String HARVEST_DESCRIPTION =
            "Log plants cut down and their whole-plant wet weight, before any leaves or stems come off.";
    /** What the Harvest task said while harvest was split into tops and bottoms. */
    static final String VEG_DESCRIPTION = "Log plants moved into a veg room (B3).";
    /** What the Transfer to Veg task said before its last two sentences were dropped. */
    static final String OLD_VEG_DESCRIPTION =
            "Log plants moved into a veg room (B3). Veg comes before flowering but doesn't always happen. The batch moves to the room you choose once a manager approves.";
    static final String SPLIT_HARVEST_DESCRIPTION =
            "Harvest is done in two passes: tops first, then bottoms. Choose which, then log plants cut and the wet weight, before any leaves or stems come off. Plants count as harvested once their bottoms are in.";

    private void seedBatchTasks() {
        seedBatchTask(BatchAction.RECEIVE_SEEDS, "Receive Seeds",
                "Log incoming seeds. Creates a new batch (YYMMDD-VVV-Room).");
        seedBatchTask(BatchAction.CLONING, "Cloning",
                "Log clones cut. The first entry of the day for a variety and room creates the batch; later entries that day join it.");
        seedBatchTask(BatchAction.TRANSFER_TO_VEG, "Transfer to Veg", VEG_DESCRIPTION);
        seedBatchTask(BatchAction.TRANSFER_TO_FLOWER, "Transfer to Flower",
                "Log plants moved into a flowering room. Flowering starts here: lights 12 h on, 12 h off, nutrient cycle changes, about 3 months to harvest.");
        seedBatchTask(BatchAction.HARVEST, "Harvest",
                HARVEST_DESCRIPTION);
        seedBatchTask(BatchAction.DEBUCK_DESTEM, "Debucking and Destemming",
                "Log the weight of fan leaves and stems removed, weighed together.");
        seedBatchTask(BatchAction.TRIMMING, "Trimming",
                "Log trim (sugar leaf) weight before it is declared waste, and the flower trimmed. Flower trimmed is the batch's final dried flower weight.");
        seedBatchTask(BatchAction.DESTRUCTION, "Destruction",
                "Log material destroyed, with method and witness. You can't destroy more than was recorded.");
    }

    /**
     * Tasks whose batch action is retired (Weigh Dried Flower: the dried weight now comes
     * from flower trimmed; Clean and Change Filters: filter changes aren't tracked) are
     * archived so they can't be started again. Their past runs and records stay as they are.
     */
    private void archiveRetiredTasks() {
        for (BatchAction action : BatchAction.values()) {
            if (!action.isRetired()) continue;
            for (Task t : taskRepo.findByBatchActionAndDeletedFalse(action)) {
                t.setDeleted(true);
                taskRepo.save(t);
                log.info("Archived retired task: {}", t.getTitle());
            }
        }
    }

    /**
     * Task descriptions are only seeded once, so when the wording changes, swap the old
     * seeded text for the new one, unless someone has since written their own.
     */
    private void updateSeededDescriptions() {
        // Harvest is whole plants again (it was tops then bottoms for a while).
        updateDescription(BatchAction.HARVEST, SPLIT_HARVEST_DESCRIPTION, HARVEST_DESCRIPTION);
        updateDescription(BatchAction.TRANSFER_TO_VEG, OLD_VEG_DESCRIPTION, VEG_DESCRIPTION);
    }

    private void updateDescription(BatchAction action, String oldText, String newText) {
        for (Task t : taskRepo.findByBatchActionAndDeletedFalse(action)) {
            if (oldText.equals(t.getDescription())) {
                t.setDescription(newText);
                taskRepo.save(t);
                log.info("Updated {} task description", t.getTitle());
            }
        }
    }

    private void seedBatchTask(BatchAction action, String title, String description) {
        if (taskRepo.existsByBatchAction(action)) return;

        Checklist checklist = new Checklist();
        checklist.setName(title);
        checklist.setVersion(1);

        Task task = new Task();
        task.setTitle(title);
        task.setDescription(description);
        task.setChecklist(checklist);
        task.setBatchAction(action);

        checklistRepo.save(checklist);
        taskRepo.save(task);
        log.info("Seeded batch task: {}", title);
    }

    /**
     * Creates a developer account from ADMIN_EMAIL + ADMIN_PASSWORD env vars
     * on first boot, so a brand-new instance has a way to log in.
     *
     * Idempotent: silently skips if any developer already exists OR if the
     * env vars aren't set. Safe to leave on every boot — won't duplicate
     * the admin and won't lock anyone out.
     *
     * Optional ADMIN_FIRST_NAME / ADMIN_LAST_NAME default to "Admin" / "User".
     */
    private void seedAdminIfMissing() {
        String email = System.getenv("ADMIN_EMAIL");
        String password = System.getenv("ADMIN_PASSWORD");
        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            return;
        }
        if (userRepo.countByAccountType(AccountType.DEVELOPER) > 0) {
            return;
        }

        String normalized = email.trim().toLowerCase();
        String firstName = System.getenv().getOrDefault("ADMIN_FIRST_NAME", "Admin");
        String lastName = System.getenv().getOrDefault("ADMIN_LAST_NAME", "User");

        User admin = new User(
                normalized,
                BCrypt.hashpw(password, BCrypt.gensalt()),
                firstName,
                lastName,
                AccountType.DEVELOPER);
        userRepo.save(admin);
        log.info("Seeded initial developer account: {}", normalized);
    }

    /**
     * Older databases have CHECK constraints pinning the batch enum columns to the
     * values that existed when they were created (e.g. task_batch_action_check), so
     * new values like TRANSFER_TO_VEG, B3 or DRY_FLOWER are rejected and startup
     * fails. These columns are plain varchar and the app validates them, so drop any
     * such constraint, whatever it's called. Postgres only; skipped elsewhere.
     */
    private void dropBatchEnumCheckConstraints() {
        String find = "SELECT rel.relname, con.conname, pg_get_constraintdef(con.oid) "
                + "FROM pg_constraint con JOIN pg_class rel ON rel.oid = con.conrelid "
                + "WHERE con.contype = 'c' AND rel.relname IN ('task', 'batch_record_entry', 'grow_batch')";
        String[] enumColumns = {"batch_action", "action", "room", "material", "harvest_part", "filter_work", "source", "status"};
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            List<String[]> toDrop = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery(find)) {
                while (rs.next()) {
                    String def = rs.getString(3).toLowerCase();
                    for (String col : enumColumns) {
                        if (def.matches(".*\\b" + col + "\\b.*")) {
                            toDrop.add(new String[] {rs.getString(1), rs.getString(2)});
                            break;
                        }
                    }
                }
            }
            for (String[] c : toDrop) {
                stmt.execute("ALTER TABLE " + c[0] + " DROP CONSTRAINT IF EXISTS \"" + c[1] + "\"");
                log.info("Dropped check constraint {} on {}", c[1], c[0]);
            }
        } catch (Exception e) {
            log.info("Batch enum check constraint cleanup skipped: {}", e.getMessage());
        }
    }

    private void migrateCheckConstraints() {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            // Update checklist_run status constraint
            stmt.execute("ALTER TABLE checklist_run DROP CONSTRAINT IF EXISTS checklist_run_status_check");
            stmt.execute("ALTER TABLE checklist_run ADD CONSTRAINT checklist_run_status_check " +
                    "CHECK (status IN ('IN_PROGRESS','PENDING','APPROVED','REJECTED'))");

            // Drop old checklist_item constraints (don't re-add — let Hibernate manage)
            stmt.execute("ALTER TABLE checklist_item DROP CONSTRAINT IF EXISTS checklist_item_item_type_check");
            stmt.execute("ALTER TABLE checklist_item DROP CONSTRAINT IF EXISTS checklist_item_response_type_check");


            // Set existing tasks to not user-created
            stmt.execute("ALTER TABLE task ADD COLUMN IF NOT EXISTS user_created boolean DEFAULT false");
            stmt.execute("UPDATE task SET user_created = false WHERE user_created IS NULL");
            stmt.execute("ALTER TABLE task ALTER COLUMN user_created SET NOT NULL");

            // Update registration_request status constraint
            stmt.execute("ALTER TABLE registration_request DROP CONSTRAINT IF EXISTS registration_request_status_check");
            stmt.execute("ALTER TABLE registration_request ADD CONSTRAINT registration_request_status_check " +
                    "CHECK (status IN ('PENDING','APPROVED','DENIED'))");

            // Update password_reset_request status constraint
            stmt.execute("ALTER TABLE password_reset_request DROP CONSTRAINT IF EXISTS password_reset_request_status_check");
            stmt.execute("ALTER TABLE password_reset_request ADD CONSTRAINT password_reset_request_status_check " +
                    "CHECK (status IN ('PENDING','APPROVED','DENIED'))");

            // Update account_type constraint to include DEVELOPER
            stmt.execute("ALTER TABLE users DROP CONSTRAINT IF EXISTS users_account_type_check");
            stmt.execute("ALTER TABLE users ADD CONSTRAINT users_account_type_check " +
                    "CHECK (account_type IN ('TECHNICIAN','MANAGER','ADMIN','DEVELOPER','DAVE'))");
            stmt.execute("ALTER TABLE registration_request DROP CONSTRAINT IF EXISTS registration_request_account_type_check");
            stmt.execute("ALTER TABLE registration_request ADD CONSTRAINT registration_request_account_type_check " +
                    "CHECK (account_type IS NULL OR account_type IN ('TECHNICIAN','MANAGER','ADMIN','DEVELOPER','DAVE'))");

            // Drop obsolete columns from task table
            stmt.execute("ALTER TABLE task DROP COLUMN IF EXISTS assigned_to_user_id");
            stmt.execute("ALTER TABLE task DROP COLUMN IF EXISTS completed");

        } catch (Exception e) {
            System.out.println("Check constraint migration skipped: " + e.getMessage());
        }
    }

    private ChecklistItem header(String text, int displayOrder, Checklist checklist) {
        ChecklistItem item = new ChecklistItem();
        item.setText(text);
        item.setItemType(ChecklistItemType.HEADER);
        item.setResponseType(ChecklistResponseType.NONE);
        item.setDisplayOrder(displayOrder);
        item.setChecklist(checklist);
        return item;
    }

    private ChecklistItem question(String text, ChecklistResponseType responseType,
                                   ChecklistItemCategory category,
                                   int questionOrder, int displayOrder, Checklist checklist) {
        ChecklistItem item = new ChecklistItem();
        item.setText(text);
        item.setItemType(ChecklistItemType.QUESTION);
        item.setResponseType(responseType);
        item.setCategory(category);
        item.setQuestionOrder(questionOrder);
        item.setDisplayOrder(displayOrder);
        item.setChecklist(checklist);
        return item;
    }

    private void createAMProductionAreaInspection() {

        Task task = new Task();
        task.setTitle("AM Production Area Inspection");
        task.setDescription("This task is to be performed every day first thing every morning.");

        Checklist checklist = new Checklist();
        checklist.setName("AM Production Area Inspection");
        checklist.setVersion(1);

        int displayOrder = 1;
        int questionOrder = 1;

        // ===== Room B1 =====
        checklist.addItem(header("Room B1 (Lights Off):", displayOrder++, checklist));

        checklist.addItem(question(
                "Record humidity level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.HUMIDITY,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record temperature level. (\u00b0C)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.TEMPERATURE,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir water level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.WATER_LEVEL,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir EC.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.EC,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir pH.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.PH,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Check nutrient levels of jugs at tables 1 to 5. Are all levels the same? Record nutrient levels.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.NUTRIENTS,
                questionOrder++, displayOrder++, checklist));

        // ===== Room B2 =====
        checklist.addItem(header("Room B2 (Lights On):", displayOrder++, checklist));

        checklist.addItem(question(
                "Are all lights working? If not, record which lights are defective.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.LIGHTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are all fans working and pointed in the right direction? If not, record which fans are defective.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.FANS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record humidity level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.HUMIDITY,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record temperature level. (\u00b0C)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.TEMPERATURE,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir water level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.WATER_LEVEL,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir EC.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.EC,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir pH.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.PH,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Check nutrient levels of jugs at tables 1 to 5. Are all levels the same? Record nutrient levels.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.NUTRIENTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are there any light plants? If yes, record location and number.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.PLANTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are there any missing emitters? If yes, record location and number.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.EMITTERS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Is there any pooling water? If yes, record location and estimate of size of pool.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.WATER_LEAKS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Remove any wilting leaves.",
                ChecklistResponseType.NONE, ChecklistItemCategory.WILTING_LEAVES,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Ensure tables are all in proper alignment and foot stools are located at front of tables.",
                ChecklistResponseType.NONE, ChecklistItemCategory.TABLE_ALIGNMENT,
                questionOrder++, displayOrder++, checklist));

        // ===== Room B3 =====
        checklist.addItem(header("Room B3 (Lights Off):", displayOrder++, checklist));

        checklist.addItem(question(
                "Record humidity level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.HUMIDITY,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record temperature level. (\u00b0C)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.TEMPERATURE,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir water level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.WATER_LEVEL,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir EC.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.EC,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir pH.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.PH,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Check nutrient levels of jugs at tables 1 to 5. Are all levels the same? Record nutrient levels.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.NUTRIENTS,
                questionOrder++, displayOrder++, checklist));

        task.setChecklist(checklist);

        checklistRepo.save(checklist);
        taskRepo.save(task);

        System.out.println("Seeded checklist and task: " + task.getTitle());
    }

    private void createPMProductionAreaInspection() {

        Task task = new Task();
        task.setTitle("PM Production Area Inspection");
        task.setDescription("This task is to be performed every day last thing in the evening.");

        Checklist checklist = new Checklist();
        checklist.setName("PM Production Area Inspection");
        checklist.setVersion(1);

        int displayOrder = 1;
        int questionOrder = 1;

        // ===== Room B1 =====
        checklist.addItem(header("Room B1 (Lights On):", displayOrder++, checklist));

        checklist.addItem(question(
                "Are all lights working? If not, record which lights are defective.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.LIGHTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are all fans working and pointed in the right direction? If not, record which fans are defective.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.FANS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record humidity level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.HUMIDITY,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record temperature level. (\u00b0C)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.TEMPERATURE,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir water level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.WATER_LEVEL,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir EC.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.EC,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir pH.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.PH,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Check nutrient levels of jugs at tables 1 to 5. Are all levels the same? Record nutrient levels.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.NUTRIENTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are there any light plants? If yes, record location and number.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.PLANTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are there any missing emitters? If yes, record location and number.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.EMITTERS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Is there any pooling water? If yes, record location and estimate of size of pool.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.WATER_LEAKS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Remove any wilting leaves.",
                ChecklistResponseType.NONE, ChecklistItemCategory.WILTING_LEAVES,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Ensure tables are all in proper alignment and foot stools are located at front of tables.",
                ChecklistResponseType.NONE, ChecklistItemCategory.TABLE_ALIGNMENT,
                questionOrder++, displayOrder++, checklist));

        // ===== Room B2 =====
        checklist.addItem(header("Room B2 (Lights Off):", displayOrder++, checklist));

        checklist.addItem(question(
                "Record humidity level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.HUMIDITY,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record temperature level. (\u00b0C)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.TEMPERATURE,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir water level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.WATER_LEVEL,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir EC.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.EC,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir pH.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.PH,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Check nutrient levels of jugs at tables 1 to 5. Are all levels the same? Record nutrient levels.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.NUTRIENTS,
                questionOrder++, displayOrder++, checklist));

        // ===== Room B3 =====
        checklist.addItem(header("Room B3 (Lights On):", displayOrder++, checklist));

        checklist.addItem(question(
                "Are all lights working? If not, record which lights are defective.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.LIGHTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are all fans working and pointed in the right direction? If not, record which fans are defective.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.FANS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record humidity level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.HUMIDITY,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record temperature level. (\u00b0C)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.TEMPERATURE,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir water level. (%)",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.WATER_LEVEL,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir EC.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.EC,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Record reservoir pH.",
                ChecklistResponseType.INTEGER, ChecklistItemCategory.PH,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Check nutrient levels of jugs at tables 1 to 5. Are all levels the same? Record nutrient levels.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.NUTRIENTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are there any light plants? If yes, record location and number.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.PLANTS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Are there any missing emitters? If yes, record location and number.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.EMITTERS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Is there any pooling water? If yes, record location and estimate of size of pool.",
                ChecklistResponseType.BOOLEAN_TEXT, ChecklistItemCategory.WATER_LEAKS,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Remove any wilting leaves.",
                ChecklistResponseType.NONE, ChecklistItemCategory.WILTING_LEAVES,
                questionOrder++, displayOrder++, checklist));

        checklist.addItem(question(
                "Ensure tables are all in proper alignment and foot stools are located at front of tables.",
                ChecklistResponseType.NONE, ChecklistItemCategory.TABLE_ALIGNMENT,
                questionOrder++, displayOrder++, checklist));

        task.setChecklist(checklist);

        checklistRepo.save(checklist);
        taskRepo.save(task);

        System.out.println("Seeded checklist and task: " + task.getTitle());
    }
}
