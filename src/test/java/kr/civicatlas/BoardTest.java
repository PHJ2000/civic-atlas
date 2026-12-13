package kr.civicatlas;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:board", "atlas.samples=false"})
@AutoConfigureMockMvc
@Transactional
class BoardTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcClient db;
  @Autowired ObjectMapper json;

  static final String ADD =
      "INSERT INTO"
          + " reports(description,lat,lon,suggestion,evidence,received_at,assignee,due_on,urgent,stage)"
          + " VALUES (?,37.5699,126.9778,'배수','검사',?,?,?,?,?)";

  private long sample() {
    db.sql(ADD).params("다시 여는 민원", OffsetDateTime.now(), "기동 1팀", null, true, "접수").update();
    return db.sql("SELECT MAX(id) FROM reports").query(Long.class).single();
  }

  private JsonNode fetch(String url) throws Exception {
    return json.readTree(
        mvc.perform(get(url))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray());
  }

  @Test
  void empty() throws Exception {
    var data = fetch("/api/board");
    assertEquals(1, data.get("pages").asInt());
    assertEquals(0, data.get("matching").asInt());
    assertEquals(0, fetch("/api/brief").get("total").asInt());
  }

  @Test
  void coordinatesAndTotalAreStableAcrossDensePages() throws Exception {
    db.sql(
            """
            INSERT INTO reports(description,lat,lon,suggestion,evidence,urgent)
            SELECT '보도블록 '||X, 37.5699, 126.9778, '도로','유사', X=1 FROM SYSTEM_RANGE(1,501)
            """)
        .update();
    var data = fetch("/api/board?mode=unassigned&page=57");
    assertEquals(26, data.get("pages").asInt());
    assertEquals(26, data.get("page").asInt());
    assertEquals(1, data.get("cards").size());
    assertEquals(1, data.get("pins").size());
    var pin = data.get("pins").get(0);
    assertEquals(501, pin.get("count").asInt());
    assertEquals("alert", pin.get("tone").asString());
    assertEquals(
        501, fetch("/api/board?zone=" + pin.get("zone").asString()).get("matching").asInt());
    assertEquals(501, data.get("totals").get("waiting").asInt());
    assertEquals(1, fetch("/api/board?mode=urgent").get("matching").asInt());
    mvc.perform(get("/api/brief")).andExpect(status().isUnprocessableContent());
    mvc.perform(get("/api/export.csv?mode=queue&page=4"))
        .andExpect(status().isOk())
        .andExpect(
            result ->
                assertEquals(
                    502,
                    result
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8)
                        .lines()
                        .count()));
  }

  @Test
  void seoulMidnightAndLiteralSearch() throws Exception {
    var day = LocalDate.now(ZoneId.of("Asia/Seoul"));
    for (String text :
        List.of(
            "2026-05-31T14:59:59Z",
            "2026-05-31T15:00:00Z",
            "2026-06-01T14:59:59Z",
            "2026-06-01T15:00:00Z")) {
      db.sql(ADD)
          .params("=SUM(1,2)_%", OffsetDateTime.parse(text), "ABC", day, true, "진행")
          .update();
    }
    db.sql(ADD).params("일자 없는 자료", null, null, day.minusDays(1), false, "진행").update();
    db.sql(ADD).params("과거 조치 완료", null, null, day.minusDays(1), true, "완료").update();
    var results = fetch("/api/board?until=2026-06-01&since=2026-06-01&mode=today");
    assertEquals(2, results.get("matching").asInt());
    assertEquals(2, results.get("totals").get("dueToday").asInt());
    assertEquals(1, fetch("/api/board?mode=overdue").get("matching").asInt());
    assertEquals(4, fetch("/api/board?q=abc").get("matching").asInt());
    assertEquals(4, fetch("/api/board?q=_").get("matching").asInt());
    var csv =
        mvc.perform(get("/api/export.csv").param("q", "%"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertTrue(csv.startsWith("\uFEFF"));
    assertTrue(csv.contains("\"'=SUM(1,2)_%\""));
    assertEquals(5, csv.lines().count());
    assertTrue(csv.contains("T15:00Z"));
  }

  @Test
  void invalidParameters() throws Exception {
    for (String filter :
        List.of(
            "page=0",
            "mode=other",
            "since=2026-06-02&until=2026-06-01",
            "zone=99",
            "since=1600-01-01",
            "until=bad")) {
      mvc.perform(get("/api/board?" + filter)).andExpect(status().isBadRequest());
    }
  }

  @Test
  void submitOnceAndRejectDifferentPayload() throws Exception {
    String body =
        """
        {"lat":37.564,"lon":126.9778,"description":"하수구 막힘","submissionKey":"%s"}
        """
            .formatted(UUID.randomUUID());
    for (int i = 0; i < 2; i++)
      mvc.perform(post("/api/reports").with(csrf()).contentType("application/json").content(body))
          .andExpect(status().isCreated());
    mvc.perform(
            post("/api/reports")
                .with(csrf())
                .contentType("application/json")
                .content(body.replace("막힘", "뚫림")))
        .andExpect(status().isConflict());
    assertEquals(1, fetch("/api/board").get("matching").asInt());
  }

  @Test
  void correctedClassificationAndReopenPreservePreviousActions() throws Exception {
    long id = sample();
    String url = "/api/reports/" + id;
    patchJSON(url, "{\"category\":\"도로\"}", 204);
    String correct = "{\"previous\":\"도로\",\"category\":\"배수\",\"reason\":\"시설 확인\",\"version\":0}";
    patchJSON(url + "/classification", correct, 204);
    patchJSON(url + "/classification", correct, 409);
    patchJSON(url + "/stage", "{\"version\":1,\"stage\":\"진행\"}", 204);
    patchJSON(url + "/stage", "{\"version\":2,\"stage\":\"완료\",\"note\":\"현장 청소\"}", 204);
    var report = fetch("/api/brief?mode=finished");
    assertEquals("현장 청소", report.get("rows").get(0).get("note").asString());
    patchJSON(url + "/reopen", "{\"version\":2,\"note\":\"재신고\"}", 409);
    patchJSON(url + "/reopen", "{\"version\":3,\"note\":\"  \"}", 400);
    patchJSON(url + "/reopen", "{\"version\":3,\"note\":\"재신고\"}", 204);
    assertEquals(2, fetch(url + "/classifications").size());
    var latest = fetch(url + "/work-history").get(0);
    assertFalse(latest.get("priorCompletedAt").isNull());
    assertEquals("다시 열기", latest.get("action").asString());
    assertEquals(1, fetch("/api/board?mode=queue").get("matching").asInt());
  }

  @Test
  void similarCasesReturnOnlyRecentCompletedEvidence() throws Exception {
    long id = sample();
    long near = sample();
    long pending = sample();
    db.sql(
            "UPDATE reports SET"
                + " category='배수',stage='완료',completed_at=CURRENT_TIMESTAMP,work_version=1 WHERE"
                + " id=?")
        .param(near)
        .update();
    db.sql(
            """
            INSERT INTO work_history(report_id,revision,action,stage,urgent,note,changed_by)
            VALUES (?,1,'조치 완료','완료',FALSE,'현장에서 배수 확인','demo')
            """)
        .param(near)
        .update();
    var items = fetch("/api/reports/" + id + "/similar");
    assertEquals(1, items.size());
    assertEquals(near, items.get(0).get("id").asLong());
    assertEquals("현장에서 배수 확인", items.get(0).get("resolution").asString());
    assertEquals(0, fetch("/api/reports/" + near + "/similar").size());
    db.sql("UPDATE reports SET description='가나다라마바사' WHERE id=?").param(pending).update();
    assertEquals(0, fetch("/api/reports/" + pending + "/similar").size());
    db.sql(
            "INSERT INTO reports(description,lat,lon,suggestion,evidence,stage,completed_at) SELECT"
                + " '가나다라',37.5699,126.9778,'기타','시험','완료',DATEADD('DAY',1,CURRENT_TIMESTAMP) FROM"
                + " SYSTEM_RANGE(1,500)")
        .update();
    assertEquals(0, fetch("/api/reports/" + id + "/similar").size());
  }

  private void patchJSON(String url, String json, int status) throws Exception {
    mvc.perform(patch(url).with(csrf()).contentType("application/json").content(json))
        .andExpect(status().is(status));
  }
}
