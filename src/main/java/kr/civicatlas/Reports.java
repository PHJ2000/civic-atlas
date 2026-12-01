package kr.civicatlas;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/reports")
class Reports {
    record Report(long id, String description, double lat, double lon, String suggestion, String evidence, String category) {}
    record Intake(String description, Double lat, Double lon) {}
    record Review(String category) {}
    private final JdbcClient db;
    private final Classifier classifier;

    Reports(JdbcClient db, Classifier classifier) {
        this.db = db;
        this.classifier = classifier;
    }

    @GetMapping
    List<Report> list() {
        return db.sql("SELECT id,description,lat,lon,suggestion,evidence,category FROM reports ORDER BY id DESC")
            .query(Report.class).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    void create(@RequestBody Intake intake) {
        String text = Objects.toString(intake.description, "").strip();
        if (text.length() < 3 || text.length() > 300 || !within(intake.lat, 37.561, 37.576)
                || !within(intake.lon, 126.969, 126.990)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var prediction = classifier.classify(text);
        db.sql("INSERT INTO reports(description,lat,lon,suggestion,evidence) VALUES (?,?,?,?,?)")
            .params(text, intake.lat, intake.lon, prediction.category(), prediction.evidence()).update();
    }

    private boolean within(Double value, double min, double max) {
        return value != null && value >= min && value <= max;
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
