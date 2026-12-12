const { test } = require("node:test");
const assert = require("node:assert/strict");
const queue = require("../src/main/resources/static/queue.js");
const rows = [
  {
    id: 3,
    stage: "진행",
    urgent: true,
    assignee: "시설팀",
    dueOn: "2026-12-12",
    receivedAt: "2026-12-11T01:00:00Z",
  },
  { id: 2, stage: "완료", urgent: true, dueOn: "2026-12-09" },
  {
    id: 1,
    stage: "접수",
    urgent: true,
    description: '=1,"가로등"',
    dueOn: "2026-12-10",
  },
];
test("서울 날짜 경계와 완료 건을 기한 경과에 포함하지 않는다", () => {
  const day = queue.seoulDay(new Date("2026-12-11T15:00:00Z"));
  assert.equal(day, "2026-12-12");
  assert.equal(queue.dueLabel(rows[0], day), "오늘 마감");
  assert.deepEqual(
    queue.filter(rows, "overdue", "", day).map((r) => r.id),
    [1],
  );
});
test("긴급 및 미배정, 담당자와 본문 검색은 기존 배열을 변경하지 않는다", () => {
  assert.deepEqual(
    queue.filter(rows, "urgent", "").map((r) => r.id),
    [1, 3],
  );
  assert.deepEqual(
    queue.filter(rows, "unassigned", "").map((r) => r.id),
    [1],
  );
  assert.deepEqual(
    queue.filter(rows, "queue", "시설팀").map((r) => r.id),
    [3],
  );
  assert.deepEqual(
    queue.filter(rows, "all", "가로등").map((r) => r.id),
    [1],
  );
  assert.deepEqual(
    rows.map((r) => r.id),
    [3, 2, 1],
  );
});
test("CSV는 셀 수식과 따옴표를 보호한다", () => {
  const csv = queue.csv(rows, () => "테스트");
  assert.ok(csv.startsWith("\uFEFF"));
  assert.ok(csv.includes(`"'=1,""가로등"""`));
});
