package kr.civicatlas;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class Board {
  private final JdbcClient db;
  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  static final int PAGE = 20, MAX_PINS = 240, BRIEF = 200, CSV = 50_000;
  private static final String GX = "FLOOR(lon*1000)", GY = "FLOOR(lat*1000)";
  static final String OPEN = "stage<>'완료'";
  static final String LATE = OPEN + " AND due_on<:today";
  private static final String DEFAULT_ORDER = " ORDER BY id DESC";
  private static final String OLDEST = " ORDER BY received_at NULLS FIRST, id";
  private static final String DUE = " ORDER BY due_on NULLS LAST, received_at NULLS FIRST, id";

  record Parameters(
      String q,
      String facility,
      String mode,
      String zone,
      LocalDate since,
      LocalDate until,
      Integer page) {}

  record Totals(
      long total,
      long waiting,
      long unassigned,
      long urgent,
      long overdue,
      long dueToday,
      long finished) {}

  record Pin(Long id, double lat, double lon, String tone, int count, String zone) {}

  record Page(
      List<Reports.Report> cards,
      List<Pin> pins,
      LocalDate day,
      Totals totals,
      int matching,
      int page,
      int pages) {}

  record BriefItem(
      long id,
      String description,
      String stage,
      String category,
      String facility,
      String assignee,
      boolean urgent,
      LocalDate dueOn,
      OffsetDateTime receivedAt,
      OffsetDateTime completedAt,
      String note,
      String changedBy,
      OffsetDateTime changedAt) {}

  record Brief(
      LocalDate day, OffsetDateTime createdAt, String login, int total, List<BriefItem> rows) {}

  Board(JdbcClient db) {
    this.db = db;
  }

  /** Only the fragments declared here are concatenated. Free text stays a bind value. */
  static class Selection {
    final Map<String, Object> args = new HashMap<>();
    final String base, where, order;
    final LocalDate today;
    final int page;

    Selection(Parameters in, LocalDate today) {
      this.today = today;
      page = in.page == null ? 1 : in.page;
      if (page < 1
          || page > 1000000
          || in.since != null && in.until != null && in.since.isAfter(in.until))
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
      StringBuilder conditions = new StringBuilder(" WHERE 1=1");
      args.put("today", today);
      String query = Normalizer.normalize(Objects.toString(in.q, "").strip(), Normalizer.Form.NFC);
      if (query.length() > 100 || query.chars().anyMatch(Character::isISOControl)) throw bad();
      if (query.matches("#[0-9]{1,18}")) {
        conditions.append(" AND id=:number");
        args.put("number", Long.parseLong(query.substring(1)));
      } else if (!query.isBlank()) {
        conditions.append(
            """
             AND (LOCATE(:q,LOWER(description))>0 OR LOCATE(:q,LOWER(assignee))>0
              OR LOCATE(:q,category)>0 OR LOCATE(:q,CAST(id AS VARCHAR))>0)
            """);
        args.put("q", query.toLowerCase(Locale.ROOT));
      }
      if (in.facility != null && !in.facility.isBlank()) {
        if (in.facility.length() > 40) throw bad();
        if ("-".equals(in.facility)) conditions.append(" AND facility_id IS NULL");
        else {
          conditions.append(" AND facility_id=:facility");
          args.put("facility", in.facility);
        }
      }
      if (in.zone != null && !in.zone.isBlank()) {
        if (!in.zone.matches("[0-9]{6},[0-9]{5}")) throw bad();
        conditions.append(" AND " + GX + "=:x AND " + GY + "=:y");
        args.put("x", Integer.valueOf(in.zone.substring(0, 6)));
        args.put("y", Integer.valueOf(in.zone.substring(7)));
      }
      if (in.since != null) {
        conditions.append(" AND received_at>=:since");
        args.put("since", seoul(in.since).toOffsetDateTime());
      }
      if (in.until != null) {
        conditions.append(" AND received_at<:until");
        args.put("until", seoul(in.until).plusDays(1).toOffsetDateTime());
      }
      base = conditions.toString();
      String mode = Objects.toString(in.mode, "all");
      String extra =
          switch (mode) {
            case "all" -> "1=1";
            case "open" -> "category IS NULL";
            case "closed" -> "category IS NOT NULL";
            case "queue" -> OPEN;
            case "unassigned" -> OPEN + " AND assignee IS NULL";
            case "urgent" -> OPEN + " AND urgent";
            case "overdue" -> LATE;
            case "today" -> OPEN + " AND due_on=:today";
            case "finished" -> "stage='완료'";
            default -> throw bad();
          };
      where = base + " AND " + extra;
      order =
          switch (mode) {
            case "queue", "unassigned" -> OLDEST;
            case "urgent", "overdue", "today" -> DUE;
            default -> DEFAULT_ORDER;
          };
    }

    private static ZonedDateTime seoul(LocalDate day) {
      if (day.getYear() < 1900 || day.getYear() > 9999) throw bad();
      return day.atStartOfDay(SEOUL);
    }

    private static ResponseStatusException bad() {
      return new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
  }

  private int count(Selection s) {
    return db.sql("SELECT COUNT(*) FROM reports" + s.where)
        .params(s.args)
        .query(Integer.class)
        .single();
  }

  private Totals totals(Selection s) {
    return db.sql(
            """
            SELECT COUNT(*) AS total, COUNT(*) FILTER(WHERE category IS NULL) waiting,
                COUNT(*) FILTER(WHERE stage<>'완료' AND assignee IS NULL) unassigned,
                COUNT(*) FILTER(WHERE stage<>'완료' AND urgent) urgent,
                COUNT(*) FILTER(WHERE stage<>'완료' AND due_on<:today) overdue,
                COUNT(*) FILTER(WHERE stage<>'완료' AND due_on=:today) due_today,
                COUNT(*) FILTER(WHERE stage='완료') finished
            FROM reports
            """
                + s.base)
        .params(s.args)
        .query(Totals.class)
        .single();
  }

  private List<Pin> pins(Selection s, int count, boolean selectedZone) {
    // A 0.001-degree grid bounds the number of markers. For a dense
    // selected cell the list still paginates through every report.
    String heat =
        "CASE WHEN stage<>'완료' AND (urgent OR due_on<:today) THEN 3 WHEN category IS NULL THEN 2"
            + " WHEN stage='완료' THEN 0 ELSE 1 END";
    boolean group = count > MAX_PINS;
    String sql =
        group
            ? "SELECT CAST(NULL AS BIGINT), AVG(lat), AVG(lon), MAX("
                + heat
                + "), COUNT(*), "
                + GX
                + ", "
                + GY
                + " FROM reports"
                + s.where
                + " GROUP BY "
                + GX
                + ", "
                + GY
                + " ORDER BY 6,7"
            : "SELECT id, lat, lon, " + heat + ", 1 FROM reports" + s.where + " ORDER BY id";
    return db.sql(sql)
        .params(s.args)
        .query(
            (rs, n) ->
                new Pin(
                    group ? null : rs.getLong(1),
                    rs.getDouble(2),
                    rs.getDouble(3),
                    switch (rs.getInt(4)) {
                      case 3 -> "alert";
                      case 2 -> "waiting";
                      case 1 -> "active";
                      default -> "done";
                    },
                    rs.getInt(5),
                    group && !selectedZone ? rs.getInt(6) + "," + rs.getInt(7) : null))
        .list();
  }

  @GetMapping("/board")
  Page board(@ModelAttribute Parameters filters) {
    var s = new Selection(filters, LocalDate.now(SEOUL));
    int n = count(s);
    int pages = Math.max(1, (n + PAGE - 1) / PAGE);
    int p = Math.min(s.page, pages);
    var list =
        db.sql(Reports.SELECT_REPORT + s.where + s.order + " LIMIT :size OFFSET :offset")
            .params(s.args)
            .param("size", PAGE)
            .param("offset", (p - 1) * PAGE)
            .query(Reports.Report.class)
            .list();
    return new Page(list, pins(s, n, s.args.containsKey("x")), s.today, totals(s), n, p, pages);
  }

  @GetMapping("/brief")
  Brief brief(@ModelAttribute Parameters filters) {
    OffsetDateTime when = OffsetDateTime.now(SEOUL);
    var s = new Selection(filters, when.toLocalDate());
    int n = count(s);
    if (n > BRIEF) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
    var items =
        db.sql(
                """
                SELECT r.id, r.description, r.stage, r.category, f.name facility, r.assignee, r.urgent, r.due_on,
                    r.received_at, r.completed_at, h.note, h.changed_by, h.changed_at
                FROM (SELECT * FROM reports
                """
                    + s.where
                    + """
                    ) r LEFT JOIN facilities f ON r.facility_id=f.id
                    LEFT JOIN work_history h ON r.id=h.report_id AND r.work_version=h.revision
                    ORDER BY CASE WHEN r.stage='완료' THEN 1 ELSE 0 END, r.urgent DESC, r.due_on NULLS LAST, r.id
                    """)
            .params(s.args)
            .query(BriefItem.class)
            .list();
    return new Brief(s.today, when, Accounts.actor(), n, items);
  }

  private static void cell(StringBuilder out, String field) {
    String text = Objects.toString(field, "");
    String trimmed = text.stripLeading();
    out.append('"');
    if (!trimmed.isEmpty() && "=+-@＝＋－＠\uFEFF".indexOf(trimmed.charAt(0)) >= 0
        || !text.isEmpty() && "\r\n\t".indexOf(text.charAt(0)) >= 0) out.append('\'');
    out.append(text.replace("\"", "\"\"")).append('"');
  }

  @GetMapping("/export.csv")
  ResponseEntity<byte[]> export(@ModelAttribute Parameters filters) {
    var s = new Selection(filters, LocalDate.now(SEOUL));
    if (count(s) > CSV) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
    StringBuilder body =
        new StringBuilder(
            "\uFEFF\"접수번호\",\"신고 내용\",\"대여소\",\"분류\",\"조치 상태\",\"담당\",\"기한\",\"긴급\",\"접수"
                + " 시각(ISO)\",\"완료 시각(ISO)\",\"접수 계정\",\"분류 계정\"\r\n");
    db.sql(
            """
            SELECT r.id, r.description, COALESCE(f.name,'미연결'), COALESCE(r.category,'검토 대기'), r.stage,
                COALESCE(r.assignee,'미배정'), r.due_on, CASE WHEN r.urgent THEN '예' ELSE '아니요' END,
                r.received_at, r.completed_at, r.intake_by,r.reviewed_by
            FROM (SELECT * FROM reports
            """
                + s.where
                + s.order
                + ") r LEFT JOIN facilities f ON r.facility_id=f.id "
                + s.order.replace("id", "r.id"))
        .params(s.args)
        .query(
            rs -> {
              while (rs.next()) {
                for (int i = 1; i <= 12; i++) {
                  String value = rs.getString(i);
                  if ((i == 9 || i == 10) && value != null)
                    value = rs.getObject(i, OffsetDateTime.class).toString();
                  cell(body, value);
                  if (i < 12) body.append(',');
                }
                body.append("\r\n");
              }
              return Boolean.TRUE;
            });
    return ResponseEntity.ok()
        .header(
            HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"civic-" + s.today + ".csv\"")
        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .body(body.toString().getBytes(StandardCharsets.UTF_8));
  }
}
