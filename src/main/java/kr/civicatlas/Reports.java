package kr.civicatlas;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/reports")
class Reports {
  static final String SELECT_REPORT =
      """
      SELECT id, description, lat, lon, suggestion, evidence, category, stage, completed_at,
             facility_id, link_version, received_at, assignee, due_on, urgent, work_version, intake_by, reviewed_by, reviewed_at
      FROM reports
      """;

  record Report(
      long id,
      String description,
      double lat,
      double lon,
      String suggestion,
      String evidence,
      String category,
      String stage,
      OffsetDateTime completedAt,
      String facilityId,
      long linkVersion,
      OffsetDateTime receivedAt,
      String assignee,
      LocalDate dueOn,
      boolean urgent,
      long workVersion,
      String intakeBy,
      String reviewedBy,
      OffsetDateTime reviewedAt) {}

  record Intake(
      String description, Double lat, Double lon, String facilityId, UUID submissionKey) {}

  record Review(String category) {}

  private final JdbcClient db;
  private final Classifier classifier;

  Reports(JdbcClient db, Classifier classifier) {
    this.db = db;
    this.classifier = classifier;
  }

  @GetMapping
  List<Report> list() {
    return db.sql(SELECT_REPORT + " ORDER BY id DESC").query(Report.class).list();
  }

  record Prior(
      long id,
      String description,
      String category,
      String resolution,
      OffsetDateTime completedAt) {}

  @GetMapping("/{id}/similar")
  List<Prior> similar(@PathVariable long id) {
    String description =
        db.sql("SELECT description FROM reports WHERE id=?")
            .param(id)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    var score = classifier.similarityTo(description);
    record Ranked(Prior prior, double score) {}
    return db
        .sql(
            """
            SELECT r.id,r.description,r.category,h.note resolution,r.completed_at
            FROM reports r LEFT JOIN work_history h ON r.id=h.report_id AND r.work_version=h.revision
            WHERE r.stage='완료' AND r.id<>? AND r.completed_at IS NOT NULL
            ORDER BY r.completed_at DESC,r.id DESC LIMIT 500
            """)
        .param(id)
        .query(Prior.class)
        .list()
        .stream()
        .map(row -> new Ranked(row, score.applyAsDouble(row.description())))
        .filter(item -> item.score() >= 0.24)
        .sorted(Comparator.comparingDouble(Ranked::score).reversed())
        .limit(3)
        .map(Ranked::prior)
        .toList();
  }

  record Nearby(long id, String description, double distanceMeters) {}

  @GetMapping("/nearby")
  List<Nearby> nearby(@RequestParam double lat, @RequestParam double lon) {
    requireServiceArea(lat, lon);
    // At Seoul latitudes this bounding box encloses the entire 150 m circle.
    return db.sql(
            """
            SELECT id, description, distance_meters
            FROM (
                SELECT id, description, 12742000 * ASIN(SQRT(
                    POWER(SIN(RADIANS(lat - :lat) / 2), 2) +
                    COS(RADIANS(:lat)) * COS(RADIANS(lat)) *
                    POWER(SIN(RADIANS(lon - :lon) / 2), 2)
                )) AS distance_meters
                FROM reports
                WHERE stage <> '완료' AND lat BETWEEN :south AND :north AND lon BETWEEN :west AND :east
            ) nearby
            WHERE distance_meters <= 150
            ORDER BY distance_meters, id DESC
            FETCH FIRST 5 ROWS ONLY
            """)
        .param("lat", lat)
        .param("lon", lon)
        .param("south", lat - 0.002)
        .param("north", lat + 0.002)
        .param("west", lon - 0.002)
        .param("east", lon + 0.002)
        .query(Nearby.class)
        .list();
  }

  private static final String ELIGIBLE =
      """
      :id IS NULL OR EXISTS (
          SELECT 1 FROM facilities WHERE id=:id AND active AND
          12742000 * ASIN(SQRT(POWER(SIN(RADIANS(lat-:lat)/2),2) +
          COS(RADIANS(:lat))*COS(RADIANS(lat))*POWER(SIN(RADIANS(lon-:lon)/2),2))) <= 150
      )
      """;

  record Correction(String facilityId, Long version, String reason) {}

  record Change(
      String previousId,
      String nextId,
      String reason,
      OffsetDateTime changedAt,
      String changedBy) {}

  @GetMapping("/{report}/facility-changes")
  List<Change> changes(@PathVariable long report) {
    return db.sql(
            "SELECT previous_id,next_id,reason,changed_at,changed_by FROM facility_changes WHERE"
                + " report_id=? ORDER BY revision DESC")
        .param(report)
        .query(Change.class)
        .list();
  }

  @PatchMapping("/{report}/facility")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void correct(@PathVariable long report, @RequestBody Correction edit) {
    String reason = Objects.toString(edit.reason, "").strip();
    if (reason.isEmpty() || reason.length() > 200 || edit.version == null)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    Report current =
        db.sql(SELECT_REPORT + " WHERE id=? FOR UPDATE")
            .param(report)
            .query(Report.class)
            .optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    if (current.linkVersion != edit.version) throw new ResponseStatusException(HttpStatus.CONFLICT);
    if (Objects.equals(current.facilityId, edit.facilityId))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    int changed =
        db.sql(
                "UPDATE reports SET facility_id=:id,link_version=link_version+1 WHERE"
                    + " reports.id=:report AND ("
                    + ELIGIBLE
                    + ")")
            .param("report", report)
            .param("id", edit.facilityId, java.sql.Types.VARCHAR)
            .param("lat", current.lat)
            .param("lon", current.lon)
            .update();
    if (changed != 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    db.sql(
            "INSERT INTO facility_changes(report_id,revision,previous_id,next_id,reason,changed_by)"
                + " VALUES (?,?,?,?,?,?)")
        .params(
            report,
            current.linkVersion + 1,
            current.facilityId,
            edit.facilityId,
            reason,
            Accounts.actor())
        .update();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  void create(@RequestBody Intake intake) {
    String text =
        Normalizer.normalize(Objects.toString(intake.description, "").strip(), Normalizer.Form.NFC);
    requireServiceArea(intake.lat, intake.lon);
    if (text.length() < 3 || text.length() > 300)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    var prediction = classifier.classify(text);
    var insert =
        db.sql(
                """
                INSERT INTO reports(description,lat,lon,suggestion,evidence,facility_id,received_at,intake_by,submission_key)
                SELECT :text,:lat,:lon,:label,:evidence,:id,CURRENT_TIMESTAMP,:by,:key
                WHERE
                """
                    + ELIGIBLE)
            .param("text", text)
            .param("lat", intake.lat)
            .param("lon", intake.lon)
            .param("label", prediction.category())
            .param("evidence", prediction.evidence())
            .param("by", Accounts.actor())
            .param("key", Objects.toString(intake.submissionKey, null), java.sql.Types.VARCHAR)
            .param("id", intake.facilityId, java.sql.Types.VARCHAR);
    try {
      if (insert.update() != 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    } catch (DuplicateKeyException error) {
      // Retrying the identical submission after an interrupted response must
      // not create a second report. A different payload needs a fresh key.
      var original =
          db.sql(SELECT_REPORT + " WHERE submission_key=?")
              .param(Objects.toString(intake.submissionKey, ""))
              .query(Report.class)
              .optional();
      if (original.isEmpty() || !same(original.get(), intake, text))
        throw new ResponseStatusException(HttpStatus.CONFLICT);
    }
  }

  private boolean same(Report r, Intake input, String text) {
    return r.description().equals(text)
        && Objects.equals(r.facilityId(), input.facilityId())
        && r.lat() == input.lat()
        && r.lon() == input.lon()
        && Objects.equals(r.intakeBy(), Accounts.actor());
  }

  private void requireServiceArea(Double lat, Double lon) {
    if (!within(lat, 37.561, 37.576) || !within(lon, 126.969, 126.990))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
  }

  private boolean within(Double value, double min, double max) {
    return value != null && value >= min && value <= max;
  }

  @PatchMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void review(@PathVariable long id, @RequestBody Review review) {
    if (review.category == null || !Set.of("도로", "조명", "배수", "기타").contains(review.category))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    int changed =
        db.sql(
                "UPDATE reports SET category=?,reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP WHERE"
                    + " id=? AND category IS NULL")
            .params(review.category, Accounts.actor(), id)
            .update();
    if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
    classification(id, null, review.category, "분류 확정");
  }

  private void classification(long id, String previous, String next, String note) {
    db.sql(
            "INSERT INTO class_history(report_id,previous_label,next_label,reason,changed_by)"
                + " VALUES (?,?,?,?,?)")
        .params(id, previous, next, note, Accounts.actor())
        .update();
  }

  record LabelEdit(String previous, String category, Long version, String reason) {}

  record LabelChange(
      String previousLabel,
      String nextLabel,
      String reason,
      String changedBy,
      OffsetDateTime changedAt) {}

  @GetMapping("/{id}/classifications")
  List<LabelChange> labels(@PathVariable long id) {
    return db.sql(
            """
            SELECT previous_label, next_label, reason, changed_by, changed_at
            FROM class_history WHERE report_id=? ORDER BY id DESC
            """)
        .param(id)
        .query(LabelChange.class)
        .list();
  }

  @PatchMapping("/{id}/classification")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void reclassify(@PathVariable long id, @RequestBody LabelEdit change) {
    String reason = Objects.toString(change.reason, "").strip();
    if (change.previous == null
        || change.category == null
        || change.version == null
        || change.previous.equals(change.category)
        || !Set.of("조명", "도로", "배수", "기타").contains(change.category)
        || reason.isBlank()
        || reason.length() > 400) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    int changed =
        db.sql(
                """
                UPDATE reports SET category=?, reviewed_by=?, reviewed_at=CURRENT_TIMESTAMP, work_version=work_version+1
                WHERE id=? AND stage<>'완료' AND category=? AND work_version=?
                """)
            .params(change.category, Accounts.actor(), id, change.previous, change.version)
            .update();
    if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
    classification(id, change.previous, change.category, reason);
    WorkOrders.recordEvent(db, id, "분류 정정", change.previous + " → " + change.category);
  }
}
