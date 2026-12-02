package kr.civicatlas;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/reports")
class Reports {
    record Report(long id, String description, double lat, double lon, String suggestion, String evidence, String category, String stage, java.time.OffsetDateTime completedAt, String facilityId, long linkVersion, java.time.OffsetDateTime receivedAt) {}
    record Intake(String description, Double lat, Double lon, String facilityId) {}
    record Review(String category) {}
    private final JdbcClient db;
    private final Classifier classifier;

    Reports(JdbcClient db, Classifier classifier) {
        this.db = db;
        this.classifier = classifier;
    }

    @GetMapping
    List<Report> list() {
        return db.sql("SELECT id,description,lat,lon,suggestion,evidence,category,stage,completed_at,facility_id,link_version,received_at FROM reports ORDER BY id DESC")
            .query(Report.class).list();
    }

    record Nearby(long id, String description, double distanceMeters) {}

    @GetMapping("/nearby")
    List<Nearby> nearby(@RequestParam double lat, @RequestParam double lon) {
        requireServiceArea(lat, lon);
        // At Seoul latitudes this bounding box encloses the entire 150 m circle.
        return db.sql("""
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
            .param("lat", lat).param("lon", lon)
            .param("south", lat - 0.002).param("north", lat + 0.002)
            .param("west", lon - 0.002).param("east", lon + 0.002)
            .query(Nearby.class).list();
    }

    private static final String ELIGIBLE = """
            :id IS NULL OR EXISTS (
                SELECT 1 FROM facilities WHERE id=:id AND active AND
                12742000 * ASIN(SQRT(POWER(SIN(RADIANS(lat-:lat)/2),2) +
                COS(RADIANS(:lat))*COS(RADIANS(lat))*POWER(SIN(RADIANS(lon-:lon)/2),2))) <= 150
            )
            """;

    record Correction(String facilityId, Long version, String reason) {}
    record Change(String previousId, String nextId, String reason, java.time.OffsetDateTime changedAt) {}

    @GetMapping("/{report}/facility-changes")
    List<Change> changes(@PathVariable long report) {
        return db.sql("SELECT previous_id,next_id,reason,changed_at FROM facility_changes WHERE report_id=? ORDER BY revision DESC")
            .param(report).query(Change.class).list();
    }

    @PatchMapping("/{report}/facility")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @org.springframework.transaction.annotation.Transactional
    void correct(@PathVariable long report, @RequestBody Correction edit) {
        String reason = Objects.toString(edit.reason, "").strip();
        if (reason.isEmpty() || reason.length() > 200 || edit.version == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Report current = db.sql("SELECT id,description,lat,lon,suggestion,evidence,category,stage,completed_at,facility_id,link_version,received_at FROM reports WHERE id=? FOR UPDATE")
            .param(report).query(Report.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (current.linkVersion != edit.version) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if (Objects.equals(current.facilityId, edit.facilityId)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int changed = db.sql("UPDATE reports SET facility_id=:id,link_version=link_version+1 WHERE reports.id=:report AND (" + ELIGIBLE + ")")
            .param("report", report).param("id", edit.facilityId, java.sql.Types.VARCHAR)
            .param("lat", current.lat).param("lon", current.lon).update();
        if (changed != 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        db.sql("INSERT INTO facility_changes(report_id,revision,previous_id,next_id,reason) VALUES (?,?,?,?,?)")
            .params(report, current.linkVersion + 1, current.facilityId, edit.facilityId, reason).update();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    void create(@RequestBody Intake intake) {
        String text = Objects.toString(intake.description, "").strip();
        requireServiceArea(intake.lat, intake.lon);
        if (text.length() < 3 || text.length() > 300) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var prediction = classifier.classify(text);
        var insert = db.sql("""
            INSERT INTO reports(description,lat,lon,suggestion,evidence,facility_id,received_at)
            SELECT :text,:lat,:lon,:label,:evidence,:id,CURRENT_TIMESTAMP
            WHERE
            """ + ELIGIBLE).param("text", text).param("lat", intake.lat).param("lon", intake.lon)
            .param("label", prediction.category()).param("evidence", prediction.evidence())
            .param("id", intake.facilityId, java.sql.Types.VARCHAR);
        if (insert.update() != 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    private void requireServiceArea(Double lat, Double lon) {
        if (!within(lat, 37.561, 37.576) || !within(lon, 126.969, 126.990))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }

    private boolean within(Double value, double min, double max) {
        return value != null && value >= min && value <= max;
    }

    record Action(String stage) {}

    @PatchMapping("/{id}/stage")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void advance(@PathVariable long id, @RequestBody Action action) {
        String next = action.stage();
        if (!"진행".equals(next) && !"완료".equals(next)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String previous = next.equals("진행") ? "접수" : "진행";
        int changed = db.sql("""
            UPDATE reports SET stage=?, completed_at=CASE WHEN ?='완료' THEN CURRENT_TIMESTAMP ELSE NULL END
            WHERE id=? AND stage=? AND category IS NOT NULL
            """).params(next, next, id, previous).update();
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    @PatchMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@PathVariable long id, @RequestBody Review review) {
        if (review.category == null || !Set.of("도로", "조명", "배수", "기타").contains(review.category))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int changed = db.sql("UPDATE reports SET category=? WHERE id=? AND category IS NULL")
            .params(review.category, id).update();
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }
}
