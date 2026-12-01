package kr.civicatlas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:atlas")
@AutoConfigureMockMvc
@Transactional
class DeskTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient db;
    @Autowired Classifier classifier;

    @Test void clerkCanOverrideOnlyOnce() throws Exception {
        mvc.perform(post("/api/reports").contentType("application/json")
            .content("{\"description\":\"가로등이 계속 깜빡입니다\",\"lat\":37.568,\"lon\":126.978}"))
            .andExpect(status().isCreated());
        long id = db.sql("SELECT MAX(id) FROM reports").query(Long.class).single();
        String path = "/api/reports/" + id;
        mvc.perform(patch(path).contentType("application/json").content("{\"category\":\"기타\"}"))
            .andExpect(status().isNoContent());
        mvc.perform(patch(path).contentType("application/json").content("{\"category\":\"도로\"}"))
            .andExpect(status().isConflict());
        mvc.perform(get("/api/reports")).andExpect(jsonPath("$[0].category").value("기타"))
            .andExpect(jsonPath("$[0].suggestion").value("조명"));
    }

    @Test void rejectsCoordinatesOutsideServiceArea() throws Exception {
        mvc.perform(post("/api/reports").contentType("application/json")
            .content("{\"description\":\"도로 파손\",\"lat\":0,\"lon\":0}")).andExpect(status().isBadRequest());
    }

    @Test void nearbyUsesCircularDistanceAndSortsClosestFirst() throws Exception {
        for (double offset : new double[]{0, 0.0016, 0.0018}) {
            db.sql("INSERT INTO reports(description,lat,lon,suggestion,evidence) VALUES ('현장 확인',37.574,?,'미분류','검토')")
                .param(126.980 + offset).update();
        }
        mvc.perform(get("/api/reports/nearby?lat=37.574&lon=126.980"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].distanceMeters").value(0.0))
            .andExpect(jsonPath("$[1].distanceMeters").value(org.hamcrest.Matchers.closeTo(141, 1)));
        mvc.perform(get("/api/reports/nearby?lat=0&lon=0")).andExpect(status().isBadRequest());
    }

    @Test void handlesParaphrasesAndUnseenTopics() {
        assertEquals("도로", classifier.classify("인도 보도블록이 들떠 있어요").category());
        assertEquals("배수", classifier.classify("배수로에 낙엽이 가득해요").category());
        assertEquals("미분류", classifier.classify("주차 단속 요청").category());
    }
}
