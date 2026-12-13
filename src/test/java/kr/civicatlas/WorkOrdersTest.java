package kr.civicatlas;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:dispatch", "atlas.samples=false"})
@AutoConfigureMockMvc
class WorkOrdersTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcClient db;

  String path;
  long id;

  @BeforeEach
  void create() throws Exception {
    mvc.perform(
            post("/api/reports")
                .with(csrf())
                .contentType("application/json")
                .content("{\"description\":\"거치대 파손\",\"lat\":37.568,\"lon\":126.978}"))
        .andExpect(status().isCreated());
    id = db.sql("SELECT max(id) FROM reports").query(Long.class).single();
    path = "/api/reports/" + id;
  }

  private MockHttpServletRequestBuilder change(String endpoint, String body) {
    return patch(path + endpoint).with(csrf()).contentType("application/json").content(body);
  }

  private String dispatch(int version, String team) {
    return """
    {"version":%d,"assignee":"%s","dueOn":"2026-11-10","urgent":true,"note":"구역 인계"}
    """
        .formatted(version, team);
  }

  @Test
  void privateReportResponsesAndLocalBrowserBoundary() throws Exception {
    mvc.perform(get("/api/reports"))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().string("X-Frame-Options", "DENY"));
    mvc.perform(change("/dispatch", dispatch(0, "야간조")).header("Sec-Fetch-Site", "cross-site"))
        .andExpect(status().isForbidden());
    mvc.perform(get(path + "/work-history")).andExpect(jsonPath("$.length()").value(0));
  }

  @Test
  void emptyModeAndLegacyRows() throws Exception {
    assertEquals(
        0,
        db.sql("SELECT count(*) FROM reports WHERE sample_key IS NOT NULL")
            .query(Integer.class)
            .single());
    db.sql("UPDATE reports SET stage='진행', category='기타' WHERE id=?").param(id).update();
    mvc.perform(change("/stage", "{\"stage\":\"완료\"}")).andExpect(status().isNoContent());
    mvc.perform(change("/dispatch", dispatch(1, "기동반"))).andExpect(status().isConflict());
  }

  @Test
  void dispatchAndCompletionAreVersionedAndAuditable() throws Exception {
    mvc.perform(change("/dispatch", dispatch(0, "야간조"))).andExpect(status().isNoContent());
    mvc.perform(change("/dispatch", dispatch(0, "기동반"))).andExpect(status().isConflict());
    mvc.perform(get("/api/reports"))
        .andExpect(jsonPath("$[0].workVersion").value(1))
        .andExpect(jsonPath("$[0].assignee").value("야간조"))
        .andExpect(jsonPath("$[0].dueOn").value("2026-11-10"))
        .andExpect(jsonPath("$[0].urgent").value(true));
    mvc.perform(change("", "{\"category\":\"기타\"}")).andExpect(status().isNoContent());
    mvc.perform(change("/stage", "{\"stage\":\"진행\"}")).andExpect(status().isConflict());
    mvc.perform(change("/stage", "{\"stage\":\"진행\",\"version\":1}"))
        .andExpect(status().isNoContent());
    mvc.perform(change("/dispatch", dispatch(2, "시설팀"))).andExpect(status().isNoContent());
    mvc.perform(change("/stage", "{\"stage\":\"완료\",\"version\":2}"))
        .andExpect(status().isConflict());
    mvc.perform(change("/stage", "{\"stage\":\"완료\",\"version\":3,\"note\":\"거치대 교체\"}"))
        .andExpect(status().isNoContent());
    mvc.perform(get(path + "/work-history"))
        .andExpect(jsonPath("$.length()").value(4))
        .andExpect(jsonPath("$[0].revision").value(4))
        .andExpect(jsonPath("$[0].action").value("조치 완료"))
        .andExpect(jsonPath("$[0].note").value("거치대 교체"))
        .andExpect(jsonPath("$[0].assignee").value("시설팀"))
        .andExpect(jsonPath("$[3].assignee").value("야간조"));
  }

  @Test
  void invalidOrMissingWorkDoesNotWriteEvents() throws Exception {
    mvc.perform(change("/dispatch", "{}")).andExpect(status().isBadRequest());
    mvc.perform(change("/dispatch", dispatch(0, "조").replace("구역 인계", "  ")))
        .andExpect(status().isBadRequest());
    mvc.perform(change("/dispatch", dispatch(0, "가".repeat(61))))
        .andExpect(status().isBadRequest());
    mvc.perform(change("/dispatch", dispatch(0, "조").replace("2026-11-10", "2026-02-30")))
        .andExpect(status().isBadRequest());
    mvc.perform(get(path + "/work-history")).andExpect(jsonPath("$.length()").value(0));
    mvc.perform(get("/api/reports/99999999/work-history")).andExpect(status().isNotFound());
    mvc.perform(change("/dispatch", "{\"version\":0,\"note\":\"현장 확인\",\"urgent\":false}"))
        .andExpect(status().isNoContent());
  }

  @Test
  void simultaneousChangesHaveOneWinnerAndOneEvent() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CyclicBarrier gate = new CyclicBarrier(2);
      Callable<Integer> update =
          () -> {
            gate.await(3, TimeUnit.SECONDS);
            return mvc.perform(change("/dispatch", dispatch(0, "1조")))
                .andReturn()
                .getResponse()
                .getStatus();
          };
      Future<Integer> a = pool.submit(update);
      Future<Integer> b = pool.submit(update);
      assertEquals(
          List.of(204, 409),
          List.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS)).stream()
              .sorted()
              .toList());
      mvc.perform(get(path + "/work-history")).andExpect(jsonPath("$.length()").value(1));
    } finally {
      pool.shutdownNow();
    }
  }
}
