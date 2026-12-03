package com.example.seed2stem;

import org.mindrot.jbcrypt.BCrypt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Developer admin actions on other people's accounts: clock in and out for them,
 * end their open tasks, lock, change role, set a password, and delete.
 * A developer can't use these on their own account.
 */
@Service
public class AdminService {

    static final int MIN_PASSWORD_LENGTH = 8;

    private final UserRepository userRepo;
    private final TimeEntryRepository timeEntryRepo;
    private final ChecklistRunRepository runRepo;
    private final TaskPauseRepository pauseRepo;
    private final BatchRecordEntryRepository entryRepo;
    private final TicketRepository ticketRepo;
    private final TaskRepository taskRepo;
    private final PasswordResetRequestRepository resetRepo;
    private final RegistrationRequestRepository registrationRepo;

    public AdminService(UserRepository userRepo, TimeEntryRepository timeEntryRepo,
                        ChecklistRunRepository runRepo, TaskPauseRepository pauseRepo,
                        BatchRecordEntryRepository entryRepo, TicketRepository ticketRepo,
                        TaskRepository taskRepo, PasswordResetRequestRepository resetRepo,
                        RegistrationRequestRepository registrationRepo) {
        this.userRepo = userRepo;
        this.timeEntryRepo = timeEntryRepo;
        this.runRepo = runRepo;
        this.pauseRepo = pauseRepo;
        this.entryRepo = entryRepo;
        this.ticketRepo = ticketRepo;
        this.taskRepo = taskRepo;
        this.resetRepo = resetRepo;
        this.registrationRepo = registrationRepo;
    }

    /** One line per account for the admin screen. */
    public record Person(User user, TimeEntry shift, List<ChecklistRun> openTasks) {
        public boolean isClockedIn() { return shift != null; }
    }

    @Transactional(readOnly = true)
    public List<Person> people() {
        Map<Long, TimeEntry> shifts = new HashMap<>();
        for (TimeEntry t : timeEntryRepo.findAllActive()) shifts.put(t.getUser().getId(), t);
        Map<Long, List<ChecklistRun>> open = openTasks().stream()
                .collect(Collectors.groupingBy(r -> r.getCompletedBy().getId()));
        List<Person> out = new ArrayList<>();
        for (User u : userRepo.findAllByOrderByFirstNameAscLastNameAsc()) {
            out.add(new Person(u, shifts.get(u.getId()), open.getOrDefault(u.getId(), List.of())));
        }
        return out;
    }

    /** Every task someone has started and not submitted, oldest first. */
    @Transactional(readOnly = true)
    public List<ChecklistRun> openTasks() {
        return runRepo.findAllByStatusWithUserAndTask(ChecklistRunStatus.IN_PROGRESS);
    }

    public Set<Long> pausedRunIds() {
        return new HashSet<>(pauseRepo.findRunIdsWithOpenPause());
    }

    // ------------------------------------------------------------------ clock

    @Transactional
    public TimeEntry clockIn(Long userId, User developer) {
        User user = other(userId, developer);
        if (user.isLocked()) throw new AdminException(user.getName() + "'s account is locked. Unlock it first.");
        if (timeEntryRepo.findByUserAndClockOutTimeIsNull(user).isPresent()) {
            throw new AdminException(user.getName() + " is already clocked in.");
        }
        LocalDateTime now = LocalDateTime.now();
        TimeEntry e = new TimeEntry();
        e.setUser(user);
        e.setDate(now.toLocalDate());
        e.setClockInTime(now);
        e.setNotes("Clocked in by " + developer.getName());
        return timeEntryRepo.save(e);
    }

    @Transactional
    public TimeEntry clockOut(Long userId, User developer) {
        User user = other(userId, developer);
        TimeEntry e = timeEntryRepo.findByUserAndClockOutTimeIsNull(user)
                .orElseThrow(() -> new AdminException(user.getName() + " isn't clocked in."));
        List<ChecklistRun> open = runRepo.findByCompletedByAndStatus(user, ChecklistRunStatus.IN_PROGRESS);
        if (!open.isEmpty()) {
            throw new AdminException(user.getName() + " still has open tasks ("
                    + open.stream().map(ChecklistRun::getChecklistName).collect(Collectors.joining(", "))
                    + "). End them first.");
        }
        LocalDateTime now = LocalDateTime.now();
        e.setClockOutTime(now);
        e.setTotalHours(Math.round(Duration.between(e.getClockInTime(), now).toMinutes() / 60.0 * 100.0) / 100.0);
        e.setNotes((e.getNotes() != null && !e.getNotes().isBlank() ? e.getNotes() + " | " : "")
                + "Clocked out by " + developer.getName());
        return timeEntryRepo.save(e);
    }

    // ------------------------------------------------------------------ tasks

    /**
     * Ends someone's open task by discarding it: the run, its answers, its pauses and
     * its draft batch record entry. Nothing was submitted, so nothing was approved.
     * Returns "Task name (Person)".
     */
    @Transactional
    public String endTask(Long runId) {
        ChecklistRun run = runRepo.findById(runId)
                .orElseThrow(() -> new AdminException("That task isn't open any more."));
        if (run.getStatus() != ChecklistRunStatus.IN_PROGRESS) {
            throw new AdminException("That task was already submitted, so it can't be ended here.");
        }
        String label = run.getChecklistName() + " (" + run.getCompletedBy().getName() + ")";
        pauseRepo.deleteAll(pauseRepo.findByChecklistRunOrderByStartTimeAsc(run));
        entryRepo.findByRun(run).ifPresent(entryRepo::delete);
        runRepo.delete(run);
        return label;
    }

    // --------------------------------------------------------------- accounts

    @Transactional
    public User setLocked(Long userId, boolean locked, User developer) {
        User user = other(userId, developer);
        user.setLocked(locked);
        return userRepo.save(user);
    }

    @Transactional
    public User changeRole(Long userId, AccountType role, User developer) {
        User user = other(userId, developer);
        if (role == null || role == AccountType.ADMIN) throw new AdminException("Choose Technician, Manager, Dave or Developer.");
        user.setAccountType(role);
        return userRepo.save(user);
    }

    @Transactional
    public User setPassword(Long userId, String password, User developer) {
        User user = other(userId, developer);
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new AdminException("Use at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        user.setPassword(BCrypt.hashpw(password, BCrypt.gensalt()));
        return userRepo.save(user);
    }

    /**
     * Deletes an account that has nothing on record. Anyone with shifts, tasks, batch
     * record lines or tickets keeps their account so payroll and batch records still
     * show who did the work; lock those instead. Returns the name.
     */
    @Transactional
    public String deleteUser(Long userId, User developer) {
        User user = other(userId, developer);
        List<String> records = recordsFor(user);
        if (!records.isEmpty()) {
            throw new AdminException(user.getName() + " has " + String.join(", ", records)
                    + " on record, so the account can't be deleted. Lock it instead; their records stay intact.");
        }
        resetRepo.deleteAll(resetRepo.findByEmail(user.getEmail()));
        registrationRepo.deleteAll(registrationRepo.findByEmail(user.getEmail()));
        userRepo.delete(user);
        return user.getName();
    }

    /** What would be orphaned by deleting this account, e.g. "12 shifts". Empty if nothing. */
    List<String> recordsFor(User user) {
        List<String> out = new ArrayList<>();
        count(out, timeEntryRepo.countByUser(user), "shift", "shifts");
        count(out, runRepo.countByCompletedBy(user), "task", "tasks");
        count(out, runRepo.countByAuthorizedBy(user), "task approval", "task approvals");
        count(out, entryRepo.countByTechnician(user), "batch record line", "batch record lines");
        count(out, ticketRepo.countBySubmittedBy(user), "ticket", "tickets");
        count(out, taskRepo.countByCreatedBy(user), "created task", "created tasks");
        count(out, resetRepo.countByApprovedBy(user), "password reset decision", "password reset decisions");
        return out;
    }

    private static void count(List<String> out, long n, String one, String many) {
        if (n > 0) out.add(n + " " + (n == 1 ? one : many));
    }

    private User other(Long userId, User developer) {
        User user = userRepo.findById(userId).orElseThrow(() -> new AdminException("That account no longer exists."));
        if (developer != null && user.getId().equals(developer.getId())) {
            throw new AdminException("You can't do that to your own account here.");
        }
        return user;
    }

    public static class AdminException extends RuntimeException {
        public AdminException(String message) { super(message); }
    }
}
