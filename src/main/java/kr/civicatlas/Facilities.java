package kr.civicatlas;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
class Facilities implements ApplicationRunner {
    record Station(String id, String name, double lat, double lon) {}
    record Facility(String id, String name, double lat, double lon, boolean active) {}
    private final JdbcClient db;
    private final ObjectMapper mapper;

    Facilities(JdbcClient db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        try (var input = new ClassPathResource("stations.json").getInputStream()) {
            Station[] stations = mapper.readValue(input, Station[].class);
            db.sql("UPDATE facilities SET active=FALSE").update();
            for (Station s : stations) {
                db.sql("MERGE INTO facilities(id,name,lat,lon,active) KEY(id) VALUES (?,?,?,?,TRUE)")
                    .params(s.id, s.name, s.lat, s.lon).update();
            }
        }
    }

    @GetMapping("/api/facilities")
    List<Facility> list() {
        return db.sql("SELECT id,name,lat,lon,active FROM facilities ORDER BY name").query(Facility.class).list();
    }
}
