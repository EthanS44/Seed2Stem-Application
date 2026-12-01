package com.example.seed2stem;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mindrot.jbcrypt.BCrypt;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {

    @Mock private UserRepository userRepo;
    @Mock private TimeEntryRepository timeEntryRepo;
    @Mock private ChecklistRunRepository runRepo;
    @Mock private TaskPauseRepository pauseRepo;
    @Mock private BatchRecordEntryRepository entryRepo;
    @Mock private TicketRepository ticketRepo;
    @Mock private TaskRepository taskRepo;
    @Mock private PasswordResetRequestRepository resetRepo;
    @Mock private RegistrationRequestRepository registrationRepo;
    @InjectMocks private AdminService service;

    private User dev;
    private User sam;

    @BeforeEach
    void setUp() {
        dev = user(1L, "Dana", AccountType.DEVELOPER);
        sam = user(2L, "Sam", AccountType.TECHNICIAN);
        lenient().when(userRepo.findById(1L)).thenReturn(Optional.of(dev));
        lenient().when(userRepo.findById(2L)).thenReturn(Optional.of(sam));
        lenient().when(userRepo.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        lenient().when(timeEntryRepo.save(any(TimeEntry.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static User user(Long id, String first, AccountType type) {
        User u = new User(first.toLowerCase() + "@seed2stem.test", "x", first, "Test", type);
        u.setId(id);
        return u;
    }

    @Test
    void clockIn_opensAShiftNotingWhoDidIt() {
        when(timeEntryRepo.findByUserAndClockOutTimeIsNull(sam)).thenReturn(Optional.empty());
        TimeEntry e = service.clockIn(2L, dev);
        assertEquals(sam, e.getUser());
        assertNull(e.getClockOutTime());
        assertEquals("Clocked in by Dana Test", e.getNotes());
    }

    @Test
    void clockIn_refusesWhenAlreadyInOrLocked() {
        when(timeEntryRepo.findByUserAndClockOutTimeIsNull(sam)).thenReturn(Optional.of(new TimeEntry()));
        assertThrows(AdminService.AdminException.class, () -> service.clockIn(2L, dev));
        sam.setLocked(true);
        assertThrows(AdminService.AdminException.class, () -> service.clockIn(2L, dev));
    }

    @Test
    void clockOut_closesTheShift_butNotWhileTasksAreOpen() {
        TimeEntry shift = new TimeEntry();
        shift.setUser(sam);
        shift.setClockInTime(LocalDateTime.now().minusHours(2));
        when(timeEntryRepo.findByUserAndClockOutTimeIsNull(sam)).thenReturn(Optional.of(shift));

        ChecklistRun open = new ChecklistRun();
        when(runRepo.findByCompletedByAndStatus(sam, ChecklistRunStatus.IN_PROGRESS)).thenReturn(List.of(open));
        assertThrows(AdminService.AdminException.class, () -> service.clockOut(2L, dev));
        assertNull(shift.getClockOutTime());

        when(runRepo.findByCompletedByAndStatus(sam, ChecklistRunStatus.IN_PROGRESS)).thenReturn(List.of());
        service.clockOut(2L, dev);
        assertNotNull(shift.getClockOutTime());
        assertEquals(2.0, shift.getTotalHours(), 0.02);
        assertEquals("Clocked out by Dana Test", shift.getNotes());
    }

    @Test
    void endTask_discardsTheRunWithItsPausesAndDraftEntry() {
        ChecklistRun run = new ChecklistRun();
        run.setStatus(ChecklistRunStatus.IN_PROGRESS);
        run.setCompletedBy(sam);
        List<TaskPause> pauses = List.of(new TaskPause());
        BatchRecordEntry draft = new BatchRecordEntry();
        when(runRepo.findById(5L)).thenReturn(Optional.of(run));
        when(pauseRepo.findByChecklistRunOrderByStartTimeAsc(run)).thenReturn(pauses);
        when(entryRepo.findByRun(run)).thenReturn(Optional.of(draft));

        service.endTask(5L);

        verify(pauseRepo).deleteAll(pauses);
        verify(entryRepo).delete(draft);
        verify(runRepo).delete(run);
    }

    @Test
    void endTask_leavesSubmittedTasksAlone() {
        ChecklistRun run = new ChecklistRun();
        run.setStatus(ChecklistRunStatus.PENDING);
        when(runRepo.findById(5L)).thenReturn(Optional.of(run));
        assertThrows(AdminService.AdminException.class, () -> service.endTask(5L));
        verify(runRepo, never()).delete(any());
    }

    @Test
    void accountActions_refuseYourOwnAccount() {
        assertThrows(AdminService.AdminException.class, () -> service.setLocked(1L, true, dev));
        assertThrows(AdminService.AdminException.class, () -> service.changeRole(1L, AccountType.TECHNICIAN, dev));
        assertThrows(AdminService.AdminException.class, () -> service.deleteUser(1L, dev));
        assertThrows(AdminService.AdminException.class, () -> service.clockIn(1L, dev));
        assertFalse(dev.isLocked());
    }

    @Test
    void lockRoleAndPassword_changeTheAccount() {
        assertTrue(service.setLocked(2L, true, dev).isLocked());
        assertFalse(service.setLocked(2L, false, dev).isLocked());
        assertEquals(AccountType.MANAGER, service.changeRole(2L, AccountType.MANAGER, dev).getAccountType());
        assertThrows(AdminService.AdminException.class, () -> service.changeRole(2L, AccountType.ADMIN, dev));

        assertThrows(AdminService.AdminException.class, () -> service.setPassword(2L, "short", dev));
        service.setPassword(2L, "long-enough-pw", dev);
        assertTrue(BCrypt.checkpw("long-enough-pw", sam.getPassword()));
    }

    @Test
    void deleteUser_onlyWhenNothingIsOnRecord() {
        when(timeEntryRepo.countByUser(sam)).thenReturn(3L);
        when(runRepo.countByCompletedBy(sam)).thenReturn(1L);
        AdminService.AdminException ex = assertThrows(AdminService.AdminException.class, () -> service.deleteUser(2L, dev));
        assertTrue(ex.getMessage().contains("3 shifts, 1 task"), ex.getMessage());
        verify(userRepo, never()).delete(any());

        when(timeEntryRepo.countByUser(sam)).thenReturn(0L);
        when(runRepo.countByCompletedBy(sam)).thenReturn(0L);
        assertEquals("Sam Test", service.deleteUser(2L, dev));
        verify(userRepo).delete(sam);
        verify(registrationRepo).deleteAll(any());
        verify(resetRepo).deleteAll(any());
    }
}
