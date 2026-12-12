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
        (a, b) =>
          (a.dueOn || "9999-12-31").localeCompare(b.dueOn || "9999-12-31") ||
          oldest(a, b),
      );
    return results;
  }

  function cell(value) {
    const text = String(value ?? "");
    const prefix = /^[\s\uFEFF]*[=+@\-＝＋－＠]|^[\r\n\t]/.test(text)
      ? "'"
      : "";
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
    return (
      "\uFEFF" +
      [headings, ...body].map((row) => row.map(cell).join(",")).join("\r\n")
    );
  }

  return { seoulDay, late, dueLabel, filter, csv };
})();
if (typeof module !== "undefined") module.exports = WorkQueue;
