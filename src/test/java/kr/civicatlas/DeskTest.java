package kr.civicatlas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:atlas")
@AutoConfigureMockMvc
@Transactional
class DeskTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcClient db;
  @Autowired Classifier classifier;

  @Autowired Facilities facilities;

  @Test
  void stationRefreshPreservesLinkedReportsAndRejectsDistantLinks() throws Exception {
    var station =
        facilities.list().stream().filter(Facilities.Facility::active).findFirst().orElseThrow();
    int count = facilities.list().size();
    String submission =
        "{\"description\":\"거치대 수리 요청\",\"facilityId\":\""
            + station.id()
            + "\",\"lat\":"
            + station.lat()
            + ",\"lon\":"
            + station.lon()
            + "}";
    mvc.perform(
            post("/api/reports").with(csrf()).contentType("application/json").content(submission))
        .andExpect(status().isCreated());
    facilities.run(null);
    facilities.run(null);
    assertEquals(count, facilities.list().size());
    mvc.perform(get("/api/reports")).andExpect(jsonPath("$[0].facilityId").value(station.id()));
    double distantLat = station.lat() < 37.568 ? 37.575 : 37.561;
    mvc.perform(
            post("/api/reports")
                .with(csrf())
                .contentType("application/json")
                .content(submission.replace("\"lat\":" + station.lat(), "\"lat\":" + distantLat)))
        .andExpect(status().isBadRequest());
    mvc.perform(
            post("/api/reports")
                .with(csrf())
                .contentType("application/json")
                .content(submission.replace(station.id(), "unknown")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void correctionRejectsStaleEditsAndPreservesHistory() throws Exception {
    long id = db.sql("SELECT id FROM reports WHERE sample_key=2").query(Long.class).single();
    String path = "/api/reports/" + id + "/facility";
    String edit = "{\"version\":0,\"facilityId\":\"ST-1611\",\"reason\":\"출구 번호 확인\"}";
    mvc.perform(
            patch(path)
                .with(csrf())
                .contentType("application/json")
                .content(edit.replace("ST-1611", "unknown")))
        .andExpect(status().isBadRequest());
    mvc.perform(patch(path).with(csrf()).contentType("application/json").content(edit))
        .andExpect(status().isNoContent());
    mvc.perform(patch(path).with(csrf()).contentType("application/json").content(edit))
        .andExpect(status().isConflict());
    mvc.perform(
            patch(path)
                .with(csrf())
                .contentType("application/json")
                .content("{\"version\":1,\"facilityId\":null,\"reason\":\"시설 외부로 확인\"}"))
        .andExpect(status().isNoContent());
    mvc.perform(get(path + "-changes"))
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].previousId").value("ST-1611"))
        .andExpect(jsonPath("$[1].nextId").value("ST-1611"))
        .andExpect(jsonPath("$[1].changedAt").isNotEmpty());
  }

  @Test
  void clerkCanOverrideOnlyOnce() throws Exception {
    mvc.perform(
            post("/api/reports")
                .with(csrf())
                .contentType("application/json")
                .content("{\"description\":\"가로등이 계속 깜빡입니다\",\"lat\":37.568,\"lon\":126.978}"))
        .andExpect(status().isCreated());
    long id = db.sql("SELECT MAX(id) FROM reports").query(Long.class).single();
    String path = "/api/reports/" + id;
    mvc.perform(
            patch(path)
                .with(csrf())
                .contentType("application/json")
                .content("{\"category\":\"기타\"}"))
        .andExpect(status().isNoContent());
    mvc.perform(
            patch(path)
                .with(csrf())
                .contentType("application/json")
                .content("{\"category\":\"도로\"}"))
        .andExpect(status().isConflict());
    mvc.perform(get("/api/reports"))
        .andExpect(jsonPath("$[0].category").value("기타"))
        .andExpect(jsonPath("$[0].suggestion").value("조명"));
  }

  @Test
  void rejectsCoordinatesOutsideServiceArea() throws Exception {
    mvc.perform(
            post("/api/reports")
                .with(csrf())
                .contentType("application/json")
                .content("{\"description\":\"도로 파손\",\"lat\":0,\"lon\":0}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void nearbyUsesCircularDistanceAndSortsClosestFirst() throws Exception {
    for (double offset : new double[] {0, 0.0016, 0.0018}) {
      db.sql(
              "INSERT INTO reports(description,lat,lon,suggestion,evidence) VALUES ('현장"
                  + " 확인',37.574,?,'미분류','검토')")
          .param(126.980 + offset)
          .update();
    }
    mvc.perform(get("/api/reports/nearby?lat=37.574&lon=126.980"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].distanceMeters").value(0.0))
        .andExpect(jsonPath("$[1].distanceMeters").value(org.hamcrest.Matchers.closeTo(141, 1)));
    mvc.perform(get("/api/reports/nearby?lat=0&lon=0")).andExpect(status().isBadRequest());
  }

  @Test
  void completedWorkIsRetainedButExcludedFromNearbyCandidates() throws Exception {
    long id = db.sql("SELECT id FROM reports WHERE sample_key=2").query(Long.class).single();
    String path = "/api/reports/" + id + "/stage";
    String nearby = "/api/reports/nearby?lat=37.5699&lon=126.9778";
    mvc.perform(
            patch(path).with(csrf()).contentType("application/json").content("{\"stage\":\"진행\"}"))
        .andExpect(status().isConflict());
    db.sql("UPDATE reports SET category='조명' WHERE id=?").param(id).update();
    for (String next : new String[] {"진행", "완료"}) {
      mvc.perform(get(nearby)).andExpect(jsonPath("$[0].id").value(id));
      mvc.perform(
              patch(path)
                  .with(csrf())
                  .contentType("application/json")
                  .content("{\"stage\":\"" + next + "\"}"))
          .andExpect(status().isNoContent());
    }
    mvc.perform(get(nearby)).andExpect(jsonPath("$.length()").value(0));
    mvc.perform(
            patch(path).with(csrf()).contentType("application/json").content("{\"stage\":\"완료\"}"))
        .andExpect(status().isConflict());
    assertEquals(
        1,
        db.sql("SELECT COUNT(*) FROM reports WHERE id=? AND completed_at IS NOT NULL")
            .param(id)
            .query(Integer.class)
            .single());
  }

  @Test
  void handlesParaphrasesAndUnseenTopics() {
    assertEquals("도로", classifier.classify("인도 보도블록이 들떠 있어요").category());
    assertEquals("배수", classifier.classify("배수로에 낙엽이 가득해요").category());
    assertEquals("미분류", classifier.classify("주차 단속 요청").category());
  }
}
