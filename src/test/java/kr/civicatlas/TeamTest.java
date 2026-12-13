package kr.civicatlas;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:team", "atlas.mode=team"})
@AutoConfigureMockMvc
class TeamTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcClient db;
  @Autowired ObjectMapper json;
  @Autowired PasswordEncoder encoder;
  static final String PASSWORD = "trial-" + UUID.randomUUID();
  static String hash;

  @BeforeEach
  void accounts() {
    if (hash == null) hash = encoder.encode(PASSWORD);
    db.sql("DELETE FROM operators").update();
    db.sql("DELETE FROM account_events").update();
    for (String account : List.of("admin", "viewer", "operator")) {
      db.sql(
              "INSERT INTO operators(login,display_name,password_hash,privilege,enabled) VALUES"
                  + " (?,?,?,?,TRUE)")
          .params(account, account, hash, account.toUpperCase(Locale.ROOT))
          .update();
    }
  }

  private MockHttpSession session(String name) throws Exception {
    var request = post("/login").param("username", name).param("password", PASSWORD).with(csrf());
    return (MockHttpSession)
        mvc.perform(request)
            .andExpect(status().isNoContent())
            .andReturn()
            .getRequest()
            .getSession();
  }

  @Test
  void explicitOperatingDataNeverBecomesADemo() {
    var env = new MockEnvironment();
    assertFalse(Atlas.settings(env).team());
    env.setProperty("atlas.data", "./data/sales");
    assertTrue(Atlas.settings(env).team());
    env.setProperty("atlas.mode", "demo");
    assertThrows(IllegalArgumentException.class, () -> Atlas.settings(env));
    env.setProperty("atlas.mode", "team");
    env.setProperty("atlas.data", "file;two");
    assertThrows(IllegalArgumentException.class, () -> Atlas.settings(env));
    env.setProperty("atlas.data", "./data/atlas.mv.db");
    assertThrows(IllegalArgumentException.class, () -> Atlas.settings(env));
    env.setProperty("server.address", "0.0.0.0");
    env.setProperty("atlas.data", "file");
    assertThrows(IllegalArgumentException.class, () -> Atlas.settings(env));
  }

  @Test
  void privateDeskAndPublicSession() throws Exception {
    mvc.perform(get("/")).andExpect(status().is3xxRedirection());
    mvc.perform(get("/api/session"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.token").isNotEmpty())
        .andExpect(jsonPath("$.team").value(true));
    for (String url :
        List.of(
            "/api/board", "/api/export.csv", "/api/reports", "/api/facilities", "/api/admin/team"))
      mvc.perform(get(url)).andExpect(status().isUnauthorized());
    mvc.perform(post("/login").param("username", "admin").param("password", PASSWORD))
        .andExpect(status().isForbidden());
    mvc.perform(post("/login").param("username", "admin").param("password", "wrong").with(csrf()))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            post("/login")
                .param("username", "viewer")
                .param("password", PASSWORD)
                .with(csrf())
                .header("Sec-Fetch-Site", "same-site"))
        .andExpect(status().isForbidden());
  }

  @Test
  void readerAndWriterPrivileges() throws Exception {
    var viewer = session("viewer");
    var staff = session("operator");
    String payload = "{\"lat\":37.568,\"lon\":126.978,\"description\":\"보도블록 파손\"}";
    mvc.perform(get("/api/board").session(viewer)).andExpect(status().isOk());
    mvc.perform(
            post("/api/reports")
                .session(viewer)
                .with(csrf())
                .contentType("application/json")
                .content(payload))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/reports").session(staff).contentType("application/json").content(payload))
        .andExpect(status().isForbidden());
    mvc.perform(
            post("/api/reports")
                .session(staff)
                .with(csrf())
                .contentType("application/json")
                .content(payload))
        .andExpect(status().isCreated());
    mvc.perform(get("/api/board").session(viewer))
        .andExpect(jsonPath("$.cards[0].intakeBy").value("operator"));
    for (var user : List.of(viewer, staff))
      mvc.perform(get("/api/admin/team").session(user)).andExpect(status().isForbidden());
  }

  String invite(MockHttpSession admin, String user) throws Exception {
    String body =
        json.writeValueAsString(
            Map.of("login", user, "privilege", "VIEWER", "displayName", "현장 확인"));
    return json.readTree(
            mvc.perform(
                    post("/api/admin/team")
                        .session(admin)
                        .with(csrf())
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsByteArray())
        .get("code")
        .asString();
  }

  int register(String username, String code) throws Exception {
    String body =
        json.writeValueAsString(Map.of("login", username, "password", PASSWORD, "code", code));
    return mvc.perform(
            post("/api/enroll").with(csrf()).contentType("application/json").content(body))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  @Test
  void issueOnceAndExpire() throws Exception {
    var admin = session("admin");
    String first = invite(admin, "river");
    String second = invite(admin, "bridge");
    assertEquals(400, register("river", second));
    db.sql(
            "UPDATE operators SET expires_at=DATEADD('MINUTE',-1,CURRENT_TIMESTAMP) WHERE"
                + " login='river'")
        .update();
    assertEquals(400, register("river", first));
    assertEquals(204, register("bridge", second));
    assertEquals(400, register("bridge", second));
    var guest = session("bridge");
    mvc.perform(get("/api/session").session(guest))
        .andExpect(jsonPath("$.privilege").value("VIEWER"));
    String contents =
        mvc.perform(get("/api/admin/team").session(admin))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    for (String secret : List.of(first, second, hash, PASSWORD, "ticketHash", "passwordHash"))
      assertFalse(contents.contains(secret));
  }

  @Test
  void concurrentEnrollmentHasOneWinner() throws Exception {
    String code = invite(session("admin"), "field");
    var pool = Executors.newFixedThreadPool(2);
    try {
      CyclicBarrier gate = new CyclicBarrier(2);
      Callable<Integer> attempt =
          () -> {
            gate.await(3, TimeUnit.SECONDS);
            return register("field", code);
          };
      Future<Integer> x = pool.submit(attempt), y = pool.submit(attempt);
      assertEquals(
          List.of(204, 400),
          List.of(x.get(6, TimeUnit.SECONDS), y.get(6, TimeUnit.SECONDS)).stream()
              .sorted()
              .toList());
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void rolesAreCheckedOnEveryRequest() throws Exception {
    var admin = session("admin");
    var prior = session("viewer");
    String command = "{\"command\":\"role\",\"privilege\":\"OPERATOR\",\"revision\":0}";
    mvc.perform(
            patch("/api/admin/team/admin")
                .session(admin)
                .with(csrf())
                .contentType("application/json")
                .content(command))
        .andExpect(status().isForbidden());
    mvc.perform(
            patch("/api/admin/team/viewer")
                .session(admin)
                .with(csrf())
                .contentType("application/json")
                .content(command))
        .andExpect(status().isNoContent());
    mvc.perform(
            patch("/api/admin/team/viewer")
                .session(admin)
                .with(csrf())
                .contentType("application/json")
                .content(command))
        .andExpect(status().isConflict());
    mvc.perform(get("/api/reports").session(prior)).andExpect(status().isUnauthorized());
    var current = session("viewer");
    mvc.perform(get("/api/session").session(current))
        .andExpect(jsonPath("$.privilege").value("OPERATOR"));
    mvc.perform(
            patch("/api/admin/team/viewer")
                .session(admin)
                .with(csrf())
                .contentType("application/json")
                .content("{\"command\":\"disable\",\"revision\":1}"))
        .andExpect(status().isNoContent());
    mvc.perform(get("/api/brief").session(current)).andExpect(status().isUnauthorized());
    mvc.perform(post("/login").param("username", "viewer").param("password", PASSWORD).with(csrf()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void changePasswordEndsAllSessions() throws Exception {
    var a = session("operator");
    var b = session("operator");
    String body =
        json.writeValueAsString(Map.of("current", PASSWORD, "password", "different-" + PASSWORD));
    mvc.perform(
            post("/api/password")
                .session(a)
                .with(csrf())
                .contentType("application/json")
                .content(body))
        .andExpect(status().isNoContent());
    mvc.perform(get("/api/session").session(b)).andExpect(status().isUnauthorized());
    mvc.perform(
            post("/login").param("username", "operator").param("password", PASSWORD).with(csrf()))
        .andExpect(status().isUnauthorized());
    mvc.perform(
            post("/login")
                .param("username", "operator")
                .param("password", "different-" + PASSWORD)
                .with(csrf()))
        .andExpect(status().isNoContent());
  }
}
