package com.example.seed2stem;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ChecklistRunRepository
        extends JpaRepository<ChecklistRun, Long> {

    List<ChecklistRun> findByStatus(ChecklistRunStatus status);
    List<ChecklistRun> findByCompletedByAndStatus(User completedBy, ChecklistRunStatus status);
    Optional<ChecklistRun> findByCompletedByAndTaskAndStatus(User completedBy, Task task, ChecklistRunStatus status);

    @Query("SELECT r FROM ChecklistRun r JOIN FETCH r.completedBy WHERE r.startTime BETWEEN :start AND :end")
    List<ChecklistRun> findByStartTimeBetween(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT r FROM ChecklistRun r JOIN FETCH r.task WHERE r.completedBy = :user AND r.startTime >= :from AND r.startTime <= :to ORDER BY r.startTime ASC")
    List<ChecklistRun> findByUserAndStartTimeBetween(@Param("user") User user, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT r FROM ChecklistRun r JOIN FETCH r.task WHERE r.completedBy = :user AND r.status IN ('APPROVED', 'PENDING') ORDER BY r.startTime DESC")
    List<ChecklistRun> findCompletedByUserOrderByStartTimeDesc(@Param("user") User user);

    /** A technician's latest submitted runs (pending, approved or rejected) for their dashboard. */
    @Query("SELECT r FROM ChecklistRun r JOIN FETCH r.task WHERE r.completedBy = :user AND r.status <> 'IN_PROGRESS' ORDER BY r.endTime DESC, r.startTime DESC")
    List<ChecklistRun> findRecentSubmittedByUser(@Param("user") User user, org.springframework.data.domain.Pageable page);

    long countByCompletedByAndStatus(User completedBy, ChecklistRunStatus status);

    /** A user's rejected runs, newest decision first, for the dashboard alert. */
    @Query("SELECT r FROM ChecklistRun r JOIN FETCH r.task WHERE r.completedBy = :user AND r.status = 'REJECTED' ORDER BY r.authorizedAt DESC")
    List<ChecklistRun> findRejectedByUser(@Param("user") User user);

    Optional<ChecklistRun> findFirstByTask(Task task);

    @Query("SELECT r FROM ChecklistRun r JOIN FETCH r.completedBy JOIN FETCH r.task WHERE r.status = :status ORDER BY r.startTime ASC")
    List<ChecklistRun> findAllByStatusWithUserAndTask(@Param("status") ChecklistRunStatus status);

    long countByCompletedBy(User user);

    long countByAuthorizedBy(User user);
}
