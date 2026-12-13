package kr.civicatlas;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/reports/{id}")
class WorkOrders {
  record Dispatch(Long version, String assignee, LocalDate dueOn, Boolean urgent, String note) {}

  record Action(String stage, Long version, String note) {}

  record Event(
      long revision,
      String action,
      String stage,
      String assignee,
      LocalDate dueOn,
      boolean urgent,
      String note,
      OffsetDateTime changedAt,
      String changedBy,
      OffsetDateTime priorCompletedAt) {}

  private final JdbcClient db;

  WorkOrders(JdbcClient db) {
    this.db = db;
  }

  @GetMapping("/work-history")
  List<Event> history(@PathVariable long id) {
    if (!db.sql("SELECT EXISTS(SELECT 1 FROM reports WHERE id=?)")
        .param(id)
        .query(Boolean.class)
        .single()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return db.sql(
            """
            SELECT revision, action, stage, assignee, due_on, urgent, note, changed_at, changed_by, prior_completed_at
            FROM work_history WHERE report_id=? ORDER BY revision DESC
            """)
        .param(id)
        .query(Event.class)
        .list();
  }

  @PatchMapping("/dispatch")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void dispatch(@PathVariable long id, @RequestBody Dispatch request) {
    String assignee = Objects.toString(request.assignee(), "").strip();
    String note = Objects.toString(request.note(), "").strip();
    LocalDate due = request.dueOn();
    if (request.version() == null
        || request.urgent() == null
        || assignee.length() > 60
        || assignee.chars().anyMatch(Character::isISOControl)
        || note.isBlank()
        || note.length() > 400
        || due != null && (due.getYear() < 2000 || due.getYear() > 9999))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);

    Reports.Report row = locked(id);
    if (row.workVersion() != request.version() || "완료".equals(row.stage()))
      throw new ResponseStatusException(HttpStatus.CONFLICT);

    String next = assignee.isEmpty() ? null : assignee;
    String action =
        Objects.equals(row.assignee(), next) ? "업무 기록" : next == null ? "배정 해제" : "담당 배정";
    db.sql(
            """
            UPDATE reports SET assignee=?, due_on=?, urgent=?, work_version=work_version+1
            WHERE id=?
            """)
        .params(next, due, request.urgent(), id)
        .update();
    recordEvent(db, id, action, note);
  }

  @PatchMapping("/stage")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void advance(@PathVariable long id, @RequestBody Action request) {
    String next = request.stage();
    String note = Objects.toString(request.note(), "").strip();
    if (!("진행".equals(next) || "완료".equals(next)) || note.length() > 400)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    Reports.Report row = locked(id);
    String previous = next.equals("진행") ? "접수" : "진행";
    // Older clients only know the stage. Do not let them bypass a dispatch change.
    boolean stale =
        request.version() == null
            ? db.sql(
                    """
                    SELECT EXISTS(SELECT 1 FROM work_history
                        WHERE report_id=? AND action NOT IN ('조치 시작','조치 완료'))
                    """)
                .param(id)
                .query(Boolean.class)
                .single()
            : row.workVersion() != request.version();
    if (row.category() == null || !row.stage().equals(previous) || stale)
      throw new ResponseStatusException(HttpStatus.CONFLICT);
    db.sql(
            """
            UPDATE reports SET stage=?, work_version=work_version+1,
               completed_at=CASE WHEN ?='완료' THEN CURRENT_TIMESTAMP ELSE NULL END
            WHERE id=?
            """)
        .params(next, next, id)
        .update();
    recordEvent(db, id, next.equals("진행") ? "조치 시작" : "조치 완료", note);
  }

  record Reopen(Long version, String note) {}

  @PatchMapping("/reopen")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void reopen(@PathVariable long id, @RequestBody Reopen request) {
    String note = Objects.toString(request.note(), "").strip();
    if (request.version() == null || note.isBlank() || note.length() > 400)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    var current = locked(id);
    if (!"완료".equals(current.stage()) || current.workVersion() != request.version())
      throw new ResponseStatusException(HttpStatus.CONFLICT);
    db.sql(
            "UPDATE reports SET stage='진행', completed_at=NULL, work_version=work_version+1 WHERE"
                + " id=?")
        .param(id)
        .update();
    recordEvent(db, id, "다시 열기", note);
    db.sql("UPDATE work_history SET prior_completed_at=? WHERE report_id=? AND revision=?")
        .params(current.completedAt(), id, current.workVersion() + 1)
        .update();
  }

  private Reports.Report locked(long id) {
    return db.sql(Reports.SELECT_REPORT + " WHERE id=? FOR UPDATE")
        .param(id)
        .query(Reports.Report.class)
        .optional()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  static void recordEvent(JdbcClient db, long id, String action, String note) {
    db.sql(
            """
            INSERT INTO work_history(report_id,revision,action,stage,assignee,due_on,urgent,note,changed_by)
            SELECT id,work_version,?,stage,assignee,due_on,urgent,?,? FROM reports WHERE id=?
            """)
        .params(action, note, Accounts.actor(), id)
        .update();
  }
}
