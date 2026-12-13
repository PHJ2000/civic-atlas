"use strict";

const WorkQueue = (() => {
  function seoulDay(now = new Date()) {
    return new Intl.DateTimeFormat("sv-SE", {
      timeZone: "Asia/Seoul",
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
    }).format(now);
  }

  function late(report, day) {
    return report.stage !== "완료" && !!report.dueOn && report.dueOn < day;
  }

  function dueLabel(report, day) {
    if (!report.dueOn) return "기한 없음";
    if (late(report, day)) return "기한 경과 · " + report.dueOn;
    if (report.dueOn === day && report.stage !== "완료") return "오늘 마감";
    return "기한 " + report.dueOn;
  }

  function oldest(a, b) {
    if (!a.receivedAt || !b.receivedAt) {
      return Number(!!a.receivedAt) - Number(!!b.receivedAt) || a.id - b.id;
    }
    return Date.parse(a.receivedAt) - Date.parse(b.receivedAt) || a.id - b.id;
  }

  function filter(rows, mode, term, day) {
    const query = term.trim().normalize("NFC").toLowerCase();
    const results = rows.filter((r) => {
      if (
        query &&
        ![r.assignee, r.description, "#" + r.id, r.category].some((v) =>
          v?.normalize("NFC").toLowerCase().includes(query),
        )
      )
        return false;
      switch (mode) {
        case "open":
          return !r.category;
        case "closed":
          return !!r.category;
        case "queue":
          return r.stage !== "완료";
        case "unassigned":
          return r.stage !== "완료" && !r.assignee;
        case "overdue":
          return late(r, day);
        case "urgent":
          return r.stage !== "완료" && r.urgent;
        case "finished":
          return r.stage === "완료";
        default:
          return true;
      }
    });
    if (mode === "queue" || mode === "unassigned") results.sort(oldest);
    if (mode === "urgent" || mode === "overdue")
      results.sort(
        (a, b) => (a.dueOn || "9999-12-31").localeCompare(b.dueOn || "9999-12-31") || oldest(a, b),
      );
    return results;
  }

  function cell(value) {
    const text = String(value ?? "");
    const prefix = /^[\s\uFEFF]*[=+@\-＝＋－＠]|^[\r\n\t]/.test(text) ? "'" : "";
    return '"' + prefix + text.replaceAll('"', '""') + '"';
  }

  function csv(rows, stationName) {
    const headings = [
      "접수번호",
      "신고 내용",
      "대여소",
      "분류",
      "조치 상태",
      "담당",
      "기한",
      "긴급",
      "접수 시각(ISO)",
      "완료 시각(ISO)",
    ];
    const body = rows.map((r) => [
      r.id,
      r.description,
      stationName(r.facilityId),
      r.category || "검토 대기",
      r.stage,
      r.assignee || "미배정",
      r.dueOn,
      r.urgent ? "예" : "아니요",
      r.receivedAt,
      r.completedAt,
    ]);
    return "\uFEFF" + [headings, ...body].map((row) => row.map(cell).join(",")).join("\r\n");
  }

  // A bounded service grid is projected to this screen before grouping. Re-run
  // until moving a centroid can no longer bring two labels into contact.
  function cluster(pins, project) {
    const priority = ["done", "active", "waiting", "alert"];
    const groups = pins.map((p) => {
      const { x, y } = project(p);
      return { x, y, count: p.count, lat: p.lat, lon: p.lon, pins: [p], tone: p.tone };
    });
    const gap = pins.length > 100 ? 78 : pins.length > 30 ? 58 : 36;
    const diameter = (g) =>
      g.pins.length === 1 && g.pins[0].id != null ? 21 : Math.max(30, String(g.count).length * 8 + 17);
    let changed;
    do {
      changed = false;
      for (let i = 0; i < groups.length; i++) {
        const a = groups[i];
        for (let j = groups.length - 1; j > i; j--) {
          const b = groups[j];
          const min = Math.max(gap, (diameter(a) + diameter(b)) / 2 + 10);
          if ((b.x - a.x) ** 2 + (b.y - a.y) ** 2 >= min ** 2) continue;
          for (const k of ["x", "y", "lat", "lon"])
            a[k] = (a[k] * a.count + b[k] * b.count) / (a.count + b.count);
          a.count += b.count;
          if (priority.indexOf(b.tone) > priority.indexOf(a.tone)) a.tone = b.tone;
          a.pins.push(...b.pins);
          groups.splice(j, 1);
          changed = true;
        }
      }
    } while (changed);
    return groups.map((g) => ({ ...g, size: diameter(g) }));
  }
  return { seoulDay, late, dueLabel, filter, csv, cluster };
})();
if (typeof module !== "undefined") module.exports = WorkQueue;
