package kr.civicatlas;

import static org.springframework.http.HttpStatus.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class Accounts implements UserDetailsService {
  private final boolean team;

  public boolean isTeam() {
    return team;
  }

  private final JdbcClient db;
  private final PasswordEncoder encoder;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Set<String> ROLES = Set.of("VIEWER", "OPERATOR", "ADMIN");
  private static final String SELECT =
      "SELECT login, display_name, privilege, enabled, expires_at, revision, changed_at FROM"
          + " operators";

  record Person(
      String login,
      String displayName,
      String privilege,
      boolean enabled,
      OffsetDateTime expiresAt,
      long revision,
      OffsetDateTime changedAt) {}

  record Entry(String actor, String subject, String action, OffsetDateTime changedAt) {}

  record Invite(String login, String displayName, String privilege) {}

  record Edit(String command, String privilege, long revision) {}

  record Ticket(String login, String code, OffsetDateTime expiresAt) {}

  Accounts(JdbcClient db, PasswordEncoder encoder, @Value("${atlas.mode:demo}") String mode) {
    this.team = mode.equals("team");
    this.db = db;
    this.encoder = encoder;
  }

  static String actor() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    return auth == null
            || auth
                instanceof org.springframework.security.authentication.AnonymousAuthenticationToken
        ? "demo"
        : auth.getName();
  }

  // The random code is printed to the launching terminal only for a new
  // database or an explicitly requested local administrator recovery.
  @Transactional
  public Ticket initialize(String recover) {
    if (!team) return null;
    Ticket first = null;
    if (db.sql(
                "SELECT COUNT(*) FROM operators WHERE password_hash IS NOT NULL AND enabled AND"
                    + " privilege='ADMIN'")
            .query(Integer.class)
            .single()
        == 0) {
      if (db.sql("SELECT COUNT(*) FROM operators").query(Integer.class).single() == 0)
        db.sql(
                "INSERT INTO operators(login,display_name,privilege) VALUES ('admin','운영"
                    + " 관리자','ADMIN')")
            .update();
      Person user = person("admin", true);
      if (!"ADMIN".equals(user.privilege())) throw new IllegalStateException("관리자 복구가 필요합니다.");
      first = issue(user.login());
      event("console", user.login(), "첫 관리자 발급");
    } else if (!recover.isBlank()) {
      Person admin = person(recover, true);
      if (!"ADMIN".equals(admin.privilege()) || !admin.enabled())
        throw new IllegalArgumentException("활성 관리자 아이디를 지정하세요.");
      // Recovery leaves the existing sign-in usable until redemption.
      first = issue(recover);
      event("console", recover, "관리자 복구 요청");
    }
    return first;
  }

  private Person person(String username, boolean lock) {
    return db.sql(SELECT + " WHERE login=?" + (lock ? " FOR UPDATE" : ""))
        .param(username)
        .query(Person.class)
        .optional()
        .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
  }

  Optional<Person> active(String name) {
    return db.sql(SELECT + " WHERE login=? AND enabled AND password_hash IS NOT NULL")
        .param(name)
        .query(Person.class)
        .optional();
  }

  static final class Operator extends org.springframework.security.core.userdetails.User {
    final long revision;

    Operator(Person row, String encoded) {
      super(
          row.login(),
          encoded,
          org.springframework.security.core.authority.AuthorityUtils.createAuthorityList(
              "ROLE_" + row.privilege()));
      this.revision = row.revision();
    }
  }

  @Override
  @Transactional(readOnly = true)
  public UserDetails loadUserByUsername(String login) {
    if (team && login != null && login.length() <= 32)
      return db.sql(
              "SELECT * FROM operators WHERE login=? AND enabled AND password_hash IS NOT NULL")
          .param(login)
          .query(
              (rs, i) ->
                  new Operator(
                      new Person(
                          rs.getString("login"),
                          rs.getString("display_name"),
                          rs.getString("privilege"),
                          true,
                          null,
                          rs.getLong("revision"),
                          null),
                      rs.getString("password_hash")))
          .optional()
          .orElseThrow(() -> new UsernameNotFoundException("계정을 확인하세요."));
    throw new UsernameNotFoundException("계정을 확인하세요.");
  }

  private void event(String actor, String subject, String action) {
    db.sql("INSERT INTO account_events(actor, subject, action) VALUES (?,?,?)")
        .params(actor, subject, action)
        .update();
  }

  private static String digest(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private Ticket issue(String login) {
    byte[] bytes = new byte[21];
    RANDOM.nextBytes(bytes);
    String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    OffsetDateTime until = OffsetDateTime.now().plusMinutes(20);
    db.sql(
            "UPDATE operators SET ticket_hash=?, expires_at=?, changed_at=CURRENT_TIMESTAMP,"
                + " revision=revision+1 WHERE login=?")
        .params(digest(code), until, login)
        .update();
    return new Ticket(login, code, until);
  }

  private static void requirePassword(String password) {
    if (password == null
        || password.isBlank()
        || password.codePointCount(0, password.length()) < 12
        || password.length() > 128
        || password.chars().anyMatch(Character::isISOControl))
      throw new ResponseStatusException(BAD_REQUEST);
  }

  @Transactional
  public void enroll(String login, String code, String password) {
    requirePassword(password);
    if (!team || login == null || login.length() > 32 || code == null || code.length() != 28)
      throw new ResponseStatusException(BAD_REQUEST);
    var row =
        db.sql(
                SELECT
                    + " WHERE login=? AND ticket_hash=? AND expires_at>CURRENT_TIMESTAMP FOR"
                    + " UPDATE")
            .params(login, digest(code))
            .query(Person.class)
            .optional()
            .orElseThrow(() -> new ResponseStatusException(BAD_REQUEST));
    int changed =
        db.sql(
                """
                UPDATE operators SET password_hash=?, enabled=TRUE, ticket_hash=NULL, expires_at=NULL,
                revision=revision+1, changed_at=CURRENT_TIMESTAMP WHERE login=? AND revision=? AND ticket_hash=? AND expires_at>CURRENT_TIMESTAMP
                """)
            .params(encoder.encode(password), login, row.revision(), digest(code))
            .update();
    if (changed != 1) throw new ResponseStatusException(BAD_REQUEST);
    event(login, login, "계정 등록");
  }

  @Transactional
  public void password(String oldSecret, String password) {
    requirePassword(password);
    String name = actor();
    String hash =
        db.sql("SELECT password_hash FROM operators WHERE login=? AND enabled FOR UPDATE")
            .param(name)
            .query(String.class)
            .optional()
            .orElseThrow(() -> new ResponseStatusException(FORBIDDEN));
    if (oldSecret == null
        || oldSecret.length() > 128
        || !encoder.matches(oldSecret, hash)
        || password.equals(oldSecret)) throw new ResponseStatusException(BAD_REQUEST);
    db.sql(
            """
            UPDATE operators SET password_hash=?, ticket_hash=NULL, expires_at=NULL, revision=revision+1, changed_at=CURRENT_TIMESTAMP
            WHERE login=?
            """)
        .params(encoder.encode(password), name)
        .update();
    event(name, name, "암호 변경");
  }

  List<Person> list() {
    return db.sql(SELECT + " ORDER BY login").query(Person.class).list();
  }

  List<Entry> events() {
    return db.sql(
            "SELECT actor,subject,action,changed_at FROM account_events ORDER BY id DESC LIMIT 100")
        .query(Entry.class)
        .list();
  }

  private void lockAdmin() {
    // Serialize changes to other accounts. Two administrators cannot
    // disable each other and leave the team without an active manager.
    var admins =
        db.sql(
                "SELECT login,revision FROM operators WHERE enabled AND privilege='ADMIN' ORDER BY"
                    + " login FOR UPDATE")
            .query((r, i) -> Map.entry(r.getString(1), r.getLong(2)))
            .list();
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null
        || !(auth.getPrincipal() instanceof Operator principal)
        || admins.stream()
            .noneMatch(a -> a.getKey().equals(actor()) && a.getValue() == principal.revision))
      throw new ResponseStatusException(FORBIDDEN);
  }

  @Transactional
  public Ticket invite(Invite input) {
    String display = Objects.toString(input.displayName(), "").strip();
    if (input.login() == null
        || !input.login().matches("[a-z][a-z0-9._-]{2,31}")
        || input.login().equals("demo")
        || input.login().equals("console")
        || display.isEmpty()
        || display.length() > 40
        || display.chars().anyMatch(Character::isISOControl)
        || input.privilege() == null
        || !ROLES.contains(input.privilege())) throw new ResponseStatusException(BAD_REQUEST);
    lockAdmin();
    if (db.sql("SELECT COUNT(*) FROM operators WHERE login=?")
            .param(input.login())
            .query(Integer.class)
            .single()
        > 0) throw new ResponseStatusException(CONFLICT);
    db.sql("INSERT INTO operators(login, display_name, privilege) VALUES (?,?,?)")
        .params(input.login(), display, input.privilege())
        .update();
    event(actor(), input.login(), "초대 · " + input.privilege());
    return issue(input.login());
  }

  @Transactional
  public Optional<Ticket> change(String login, Edit edit) {
    lockAdmin();
    Person target = person(login, true);
    if (login.equals(actor())) throw new ResponseStatusException(FORBIDDEN);
    if (edit.revision() != target.revision()) throw new ResponseStatusException(CONFLICT);
    if ("disable".equals(edit.command()) || "reset".equals(edit.command())) {
      db.sql(
              """
              UPDATE operators SET enabled=FALSE, password_hash=NULL, ticket_hash=NULL,
              expires_at=NULL, revision=revision+1, changed_at=CURRENT_TIMESTAMP WHERE login=?
              """)
          .param(login)
          .update();
      boolean reset = edit.command().equals("reset");
      event(actor(), login, reset ? "등록 코드 재발급" : "계정 중지");
      return reset ? Optional.of(issue(login)) : Optional.empty();
    }
    if (!"role".equals(edit.command())
        || edit.privilege() == null
        || !ROLES.contains(edit.privilege())
        || !target.enabled()
        || edit.privilege().equals(target.privilege()))
      throw new ResponseStatusException(BAD_REQUEST);
    db.sql(
            "UPDATE operators SET privilege=?, ticket_hash=NULL, expires_at=NULL,"
                + " revision=revision+1, changed_at=CURRENT_TIMESTAMP WHERE login=?")
        .params(edit.privilege(), login)
        .update();
    event(actor(), login, "권한 변경 · " + edit.privilege());
    return Optional.empty();
  }
}
