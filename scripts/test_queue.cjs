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

test("한 지점에 겹친 민원도 모두 선택할 수 있고 긴급을 우선 표시", () => {
  const points = Array.from({ length: 60 }, (_, i) => ({
    id: i + 1,
    count: 1,
    tone: i === 44 ? "alert" : "done",
    lat: 37,
    lon: 126,
  }));
  const groups = queue.cluster(points, () => ({ x: 5, y: 8 }));
  assert.equal(groups.length, 1);
  assert.equal(groups[0].tone, "alert");
  assert.equal(groups[0].pins.length, 60);
  assert.equal(groups[0].count, 60);
});

test("다양한 밀도와 확대 수준에서 표식 수량 보존과 겹침을 검사", () => {
  let seed = 341;
  const next = () => {
    seed = (1664525 * seed + 1013904223) >>> 0;
    return seed / 4294967296;
  };
  for (let set = 0; set < 520; set++) {
    const n = Math.floor(next() * 315) + 1;
    const pins = Array.from({ length: n }, (_, i) => ({
      id: null,
      lat: next(),
      lon: next(),
      count: Math.ceil(500 * next()),
      zone: String(i),
      tone: i % 3 ? "alert" : "active",
    }));
    const scale = 300 + next() * 900;
    const groups = queue.cluster(pins, (p) => ({
      x: Math.round(p.lon * scale),
      y: Math.round(p.lat * scale),
    }));
    const sum = (rows) => rows.reduce((n, t) => n + t.count, 0);
    assert.equal(sum(groups), sum(pins));
    assert.deepEqual(groups.flatMap((g) => g.pins.map((p) => p.zone)).sort(), pins.map((p) => p.zone).sort());
    for (let i = 0; i < groups.length; i++) {
      const a = groups[i];
      assert.equal(a.count, sum(a.pins));
      for (const b of groups.slice(i + 1))
        assert.ok(Math.hypot(a.x - b.x, a.y - b.y) > (a.size + b.size) / 2 + 4);
    }
  }
});
