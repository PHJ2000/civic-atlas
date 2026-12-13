"use strict";

const el = (id) => document.getElementById(id);
const text = (tag, value, cls = "") => {
  const n = document.createElement(tag);
  n.textContent = String(value ?? "");
  n.className = cls;
  return n;
};
function button(value, handler, cls = "pin") {
  const b = text("button", value, cls);
  b.type = "button";
  b.onclick = handler;
  return b;
}
const kst = (value) =>
  value
    ? new Date(value).toLocaleString("ko-KR", {
        timeZone: "Asia/Seoul",
        dateStyle: "medium",
        timeStyle: "short",
      })
    : "미기록";
let noticeTimer;
function notice(message) {
  clearTimeout(noticeTimer);
  el("notice").textContent = message;
  if (message)
    noticeTimer = setTimeout(() => {
      el("notice").textContent = "";
    }, 5400);
}
let state = null,
  canWrite = false;
let area = "",
  queryDelay = null,
  boardPage = 1,
  summary = null,
  filtersNow = null,
  requestNumber = 0;
let facilities = [],
  selected,
  position,
  picking = false,
  submission = null;
const stationName = (id) => facilities.find((f) => f.id === id)?.name || id || "미연결";
const bounds = L.latLngBounds([37.561, 126.969], [37.576, 126.99]);
const canvas = L.latLngBounds([37.554, 126.961], [37.583, 126.998]);
const map = L.map("map", {
  minZoom: 13,
  maxZoom: 18,
  zoomSnap: 0.25,
  maxBounds: canvas,
  attributionControl: false,
  scrollWheelZoom: false,
  zoomControl: false,
});
L.control.zoom({ zoomInTitle: "확대", zoomOutTitle: "축소" }).addTo(map);
L.imageOverlay("/streets/seoul.svg", canvas, { alt: "", interactive: false }).addTo(map);
L.rectangle(bounds, {
  weight: 1.6,
  fill: false,
  color: "#6b86bc",
  dashArray: "5 6",
  interactive: false,
}).addTo(map);
function fit() {
  map.invalidateSize();
  map.fitBounds(bounds, { padding: [10, 15], animate: false });
}
fit();
const labels = L.layerGroup().addTo(map);
const markers = L.layerGroup().addTo(map);
const stations = L.layerGroup().addTo(map);
const byId = new Map();
let facilityPin;
function addLabels() {
  labels.clearLayers();
  const wide = map.getZoom() >= 14.55;
  for (const [lat, lon, name, park, detail] of [
    [37.5754, 126.9768, "광화문", false, false],
    [37.5717, 126.9768, "광화문광장", true, false],
    [37.566, 126.97455, "덕수궁", true, false],
    [37.56665, 126.9781, "서울시청", false, false],
    [37.5703, 126.983, "종각역", false, false],
    [37.5711, 126.9882, "탑골공원", true, true],
    [37.5644, 126.9846, "명동", false, false],
    [37.5692, 126.9869, "청계천", false, true],
    [37.57425, 126.98393, "인사동", false, true],
    [37.5622, 126.9742, "남대문시장", false, true],
    [37.57075, 126.9707, "서울역사박물관", false, true],
  ]) {
    if (detail && !wide) continue;
    const label = text("span", name);
    L.marker([lat, lon], {
      icon: L.divIcon({ html: label, className: "mapLabel" + (park ? " park" : ""), iconSize: [100, 18] }),
      zIndexOffset: -1300,
      interactive: false,
      keyboard: false,
    }).addTo(labels);
  }
}
addLabels();
map.on("zoomend", addLabels);
function pick(on) {
  picking = on;
  el("map").classList.toggle("picking", picking);
  el("new").textContent = picking ? "위치 선택 취소" : "＋ 민원 접수";
  el("new").setAttribute("aria-pressed", String(on));
  notice(picking ? "점선 안에서 현장을 누르거나 지도 중심에 접수하세요." : "");
  if (picking) {
    el("map").scrollIntoView({ block: "nearest" });
    el("map").focus({ preventScroll: true });
  }
}
function paintStations() {
  stations.clearLayers();
  if (!el("showStations").checked) return;
  for (const f of facilities.filter((f) => f.active)) {
    L.circleMarker([f.lat, f.lon], {
      radius: 5,
      color: "#fff",
      weight: 1.5,
      fill: true,
      fillColor: "#36475f",
      fillOpacity: 0.84,
    })
      .bindTooltip(document.createTextNode(f.name))
      .on("click", () => {
        if (picking) intakeAt(L.latLng(f.lat, f.lon));
        else {
          el("history").value = f.id;
          el("history").dispatchEvent(new Event("change"));
        }
      })
      .addTo(stations);
  }
}
el("showStations").onchange = paintStations;
function params() {
  const p = new URLSearchParams({ mode: el("filter").value });
  for (const [key, value] of Object.entries({
    q: el("query").value.trim(),
    facility: el("history").value,
    zone: area,
    since: el("since").value,
    until: el("until").value,
  }))
    if (value) p.set(key, value);
  return p;
}
function valid() {
  const from = el("since"),
    to = el("until");
  return from.validity.valid && to.validity.valid && (!from.value || !to.value || from.value <= to.value);
}
function titleFor(p) {
  return [
    el("filter").selectedOptions[0].textContent,
    el("history").selectedOptions[0]?.textContent,
    p.get("q") && "검색어 ‘" + p.get("q") + "’",
    area && "지도에서 선택한 구역",
    p.get("since") && p.get("since") + "부터",
    p.get("until") && p.get("until") + "까지",
  ]
    .filter(Boolean)
    .join(" · ");
}
function expired() {
  const message = el("expired");
  message.hidden = false;
  const dialog = document.querySelector("dialog[open]");
  if (dialog && !dialog.querySelector(".expired")) {
    const copy = message.cloneNode(true);
    copy.removeAttribute("id");
    copy.classList.add("expired");
    dialog.prepend(copy);
  }
}
$(document).ajaxError((_, xhr) => {
  if (xhr.status === 401 || xhr.status === 403) expired();
});
function write(url, method, data) {
  return $.ajax({
    url,
    method,
    headers: { [state.header]: state.token },
    contentType: "application/json",
    data: JSON.stringify(data),
  });
}
function clearFilters() {
  for (const name of ["query", "history", "since", "until"]) el(name).value = "";
  area = "";
  selected = undefined;
  el("filter").value = "all";
  boardPage = 1;
  if (facilityPin) map.removeLayer(facilityPin);
}
function jump(id) {
  const card = el("report-" + id);
  if (card) {
    selected = id;
    for (const item of document.querySelectorAll("#list article"))
      item.classList.toggle("active", item === card);
    for (const pin of byId.values()) pin.getElement()?.classList.remove("selected");
    byId.get(id)?.getElement()?.classList.add("selected");
    card.scrollIntoView({ block: "nearest" });
    const r = summary.cards.find((r) => r.id === id);
    map.panTo([r.lat, r.lon], { animate: false });
    return;
  }
  clearFilters();
  el("query").value = "#" + id;
  load(1).then((ok) => {
    if (ok && el("report-" + id)) {
      jump(id);
      el("report-" + id)
        .querySelector(".pin")
        .focus();
    }
  });
}
function selectPin(pin) {
  if (pin.id != null) return jump(pin.id);
  if (!pin.zone) return;
  area = pin.zone;
  map.setView([pin.lat, pin.lon], Math.max(16, map.getZoom()), { animate: false });
  load(1);
}
function pinChoices(group) {
  const choices = el("pinChoices");
  choices.replaceChildren();
  el("pinInfo").textContent =
    group.count.toLocaleString("ko-KR") +
    "건 · 같은 화면에 겹치는 위치입니다. 지점을 고르거나 지도를 확대하세요.";
  for (const pin of group.pins) {
    const report = summary.cards.find((c) => c.id === pin.id);
    const label =
      pin.id != null
        ? "#" + pin.id + (report ? " · " + report.description : " 위치 보기")
        : "구역 " + pin.count + "건 · " + pin.lat.toFixed(5) + ", " + pin.lon.toFixed(5);
    const control = button(
      label,
      () => {
        el("pinGroup").close();
        selectPin(pin);
      },
      "quiet pickPin " + pin.tone,
    );
    choices.append(control);
  }
  const zoom = el("zoomArea");
  zoom.hidden = map.getZoom() >= map.getMaxZoom();
  zoom.onclick = () => {
    el("pinGroup").close();
    map.setView([group.lat, group.lon], Math.min(map.getMaxZoom(), map.getZoom() + 1.5), { animate: false });
  };
  el("pinGroup").showModal();
}
function drawPins(data) {
  markers.clearLayers();
  byId.clear();
  const groups = WorkQueue.cluster(data.pins, (p) => map.latLngToLayerPoint([p.lat, p.lon]));
  for (const grp of groups) {
    const pin = grp.pins[0],
      many = grp.pins.length > 1,
      numbered = many || pin.id == null;
    const info = numbered ? "이 위치의 신고 " + grp.count + "건" : "접수 " + pin.id + "번";
    const icon = L.divIcon({
      className: "mapPoint " + grp.tone + (grp.pins.some((p) => p.id === selected) ? " selected" : ""),
      html: numbered ? String(grp.count) : "",
      iconSize: [grp.size, grp.size],
    });
    const marker = L.marker([grp.lat, grp.lon], {
      icon,
      keyboard: false,
      riseOnHover: true,
      title: info,
      interactive: many || pin.id != null || !!pin.zone,
    }).addTo(markers);
    marker.getElement()?.setAttribute("aria-hidden", "true");
    for (const p of grp.pins) if (p.id != null) byId.set(p.id, marker);
    marker.on("click", () => {
      if (picking) return;
      if (many) pinChoices(grp);
      else selectPin(pin);
    });
  }
}
map.on("zoomend resize", () => {
  if (summary) drawPins(summary);
});
const stageName = (r) =>
  r.category
    ? (r.stage === "완료" ? "완료" : r.stage === "진행" ? "조치 중" : "확정") + " · " + r.category
    : "검토 대기";
function displayCard(r, day) {
  const node = document.createElement("article");
  node.id = "report-" + r.id;
  if (selected === r.id) node.classList.add("active");
  const head = text("div", "", "item-head");
  head.append(
    button("#" + r.id + " 위치", () => {
      jump(r.id);
      if (window.innerWidth < 931) el("map").scrollIntoView({ block: "center" });
    }),
    text(
      "span",
      stageName(r),
      "status " + (r.stage === "완료" ? "resolved" : r.category ? "closed" : "pending"),
    ),
    text("span", r.receivedAt ? kst(r.receivedAt) : "이전 자료 · 시각 미기록", "stamp"),
  );
  const facility = text("div", "", "facility");
  if (r.facilityId)
    facility.append(
      button(stationName(r.facilityId), () => {
        clearFilters();
        el("history").value = r.facilityId;
        el("history").dispatchEvent(new Event("change"));
      }),
    );
  facility.append(button(canWrite ? "시설 정정·이력" : "시설 이력", () => openCorrection(r)));
  if (r.intakeBy) facility.append(text("small", "접수 " + r.intakeBy));
  const workLine = text("div", "", "workline");
  workLine.append(text("span", r.assignee || "미배정"));
  if (r.urgent && r.stage !== "완료") workLine.append(text("b", "긴급", "red"));
  workLine.append(
    text(
      "span",
      r.completedAt ? "완료 " + kst(r.completedAt) : WorkQueue.dueLabel(r, day),
      WorkQueue.late(r, day) ? "red" : "",
    ),
    button(!canWrite || r.stage === "완료" ? "업무 이력" : "배정·기록", () => openWork(r), "pin dispatch"),
  );
  node.append(head, text("p", r.description), facility, workLine);
  if (!r.category) node.append(text("small", "추천 " + r.suggestion + " · " + r.evidence));
  if (r.category || canWrite) node.append(reviewActions(r));
  return node;
}
function reviewActions(r) {
  const row = text("div", "", "review");
  const act = async (evt, url, data) => {
    evt.currentTarget.disabled = true;
    try {
      await write("/api/reports/" + r.id + url, "PATCH", data);
      notice("저장했습니다.");
    } catch (err) {
      notice(
        err.status === 409
          ? "다른 담당자가 먼저 변경했습니다. 최신 상태를 확인하세요."
          : "저장하지 못했습니다. 계정과 연결을 확인하세요.",
      );
    } finally {
      await load();
    }
  };
  if (!r.category) {
    const choose = document.createElement("select");
    choose.setAttribute("aria-label", "#" + r.id + " 확정 분류");
    for (const label of ["도로", "조명", "배수", "기타"]) choose.add(new Option(label, label));
    choose.value = r.suggestion === "미분류" ? "기타" : r.suggestion;
    row.append(
      choose,
      button("분류 확정", (evt) => act(evt, "", { category: choose.value }), ""),
    );
  } else {
    row.append(
      button(canWrite && r.stage !== "완료" ? "분류 정정·이력" : "분류 이력", () => openEdit(r, false)),
    );
    if (canWrite) {
      if (r.stage === "접수")
        row.append(
          button("조치 시작", (evt) => act(evt, "/stage", { stage: "진행", version: r.workVersion }), ""),
        );
      else if (r.stage === "진행") row.append(button("조치 완료", () => openWork(r, true), ""));
      else row.append(button("다시 열기", () => openEdit(r, true), "quiet"));
    }
  }
  return row;
}
function present(data, p) {
  summary = data;
  filtersNow = p;
  boardPage = data.page;
  for (const [id, field] of Object.entries({
    total: "total",
    waiting: "waiting",
    unassigned: "unassigned",
    urgentCount: "urgent",
    overdue: "overdue",
    finished: "finished",
  })) {
    el(id).textContent = data.totals[field].toLocaleString("ko-KR");
    el(id).classList.toggle("zero", !data.totals[field]);
  }
  el("count").textContent = data.matching.toLocaleString("ko-KR") + "건";
  el("csv").disabled = !data.matching || data.matching > 50000;
  el("csv").title = data.matching > 50000 ? "5만 건 이하로 조회 범위를 좁히세요." : "현재 조회 결과 전체";
  el("zoneClear").hidden = !area;
  el("clear").hidden = p.size === 1 && p.get("mode") === "all";
  for (const control of document.querySelectorAll(".indicator"))
    control.setAttribute("aria-pressed", String(p.get("mode") === control.dataset.show));
  el("pager").hidden = data.pages < 2;
  el("page").textContent = data.page + " / " + data.pages;
  el("prev").disabled = data.page === 1;
  el("next").disabled = data.page >= data.pages;
  const list = el("list");
  const oldTop = list.scrollTop;
  list.replaceChildren(...data.cards.map((r) => displayCard(r, data.day)));
  if (!data.cards.length) list.append(text("p", "조건에 맞는 민원이 없습니다.", "empty"));
  list.scrollTop = oldTop;
  drawPins(data);
}
async function load(page = boardPage) {
  clearTimeout(queryDelay);
  const serial = ++requestNumber;
  const p = params();
  el("csv").disabled = true;
  const stream = el("list");
  stream.setAttribute("aria-busy", "true");
  document.querySelector("#when span").textContent =
    p.has("since") || p.has("until") ? "기간 적용 중" : "접수 기간";
  if (!valid()) {
    stream.setAttribute("aria-busy", "false");
    notice("접수 기간과 시작일, 종료일을 확인하세요.");
    return false;
  }
  try {
    const data = await $.getJSON("/api/board?" + p + "&page=" + page);
    if (serial !== requestNumber) return false;
    if (!filtersNow || p.toString() !== filtersNow.toString() || page !== boardPage) stream.scrollTop = 0;
    present(data, p);
    return true;
  } catch (error) {
    if (serial === requestNumber) notice("최신 목록을 가져오지 못했습니다. 연결과 검색 조건을 확인하세요.");
    console.error("목록 갱신 실패", error.status || error.name);
    return false;
  } finally {
    if (serial === requestNumber) stream.setAttribute("aria-busy", "false");
  }
}
el("query").oninput = () => {
  clearTimeout(queryDelay);
  requestNumber++;
  el("csv").disabled = true;
  queryDelay = setTimeout(() => load(1), 190);
};
el("query").onkeydown = (event) => {
  if (event.key === "Enter" && !event.isComposing) load(1);
};
for (const id of ["filter", "since", "until"]) el(id).onchange = () => load(1);
el("when").onclick = () => {
  const expanded = el("dates").hidden;
  el("when").setAttribute("aria-expanded", String(expanded));
  el("dates").hidden = !expanded;
};
el("clearDates").onclick = () => {
  el("since").value = el("until").value = "";
  load(1);
};
el("zoneClear").onclick = () => {
  area = "";
  fit();
  load(1);
};
el("clear").onclick = () => {
  clearFilters();
  fit();
  load(1);
};
el("resetMap").onclick = () => {
  fit();
  if (area) {
    area = "";
    load(1);
  }
};
el("prev").onclick = () => load(Math.max(1, boardPage - 1));
el("next").onclick = () => load(boardPage + 1);
for (const control of document.querySelectorAll(".indicator")) {
  control.onclick = () => {
    el("filter").value = control.dataset.show;
    load(1);
  };
}
el("reload").onclick = async () => {
  if (await load()) notice("최신 내역을 불러왔습니다.");
};
el("history").onchange = () => {
  if (facilityPin) map.removeLayer(facilityPin);
  area = "";
  const f = facilities.find((f) => f.id === el("history").value);
  if (f) {
    facilityPin = L.circleMarker([f.lat, f.lon], {
      radius: 15,
      color: "#284590",
      fill: false,
      interactive: false,
    }).addTo(map);
    map.setView([f.lat, f.lon], 16, { animate: false });
  } else fit();
  load(1);
};
el("csv").onclick = async () => {
  const a = el("csv");
  if (!filtersNow || filtersNow.toString() !== params().toString()) return;
  a.disabled = true;
  try {
    const response = await fetch("/api/export.csv?" + filtersNow);
    if (response.status === 401 || response.status === 403) expired();
    if (!response.ok) throw Error();
    const link = document.createElement("a");
    link.href = URL.createObjectURL(await response.blob());
    link.download = "민원-" + summary.day + ".csv";
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 30000);
  } catch {
    notice("목록을 받을 수 없습니다. 범위와 연결을 확인하세요.");
  } finally {
    a.disabled = !summary?.matching;
  }
};
el("new").onclick = () => {
  if (canWrite) pick(!picking);
};
window.addEventListener("keydown", (e) => {
  if (e.key === "Escape" && picking) pick(false);
});
function populateFacilities(choices, latlng) {
  choices.empty();
  $("<option>").val("").text("시설 미연결").appendTo(choices);
  const candidates = facilities
    .filter((f) => f.active)
    .map((f) => ({
      facility: f,
      distance: map.distance(latlng, [f.lat, f.lon]),
    }))
    .filter((item) => item.distance <= 150)
    .sort((a, b) => a.distance - b.distance);
  for (const { facility, distance } of candidates)
    $("<option>")
      .val(facility.id)
      .text(Math.round(distance) + "m · " + facility.name)
      .appendTo(choices);
}

let correcting;
async function openCorrection(report) {
  correcting = report;
  $("#replacement,#reason,#saveCorrection").prop("disabled", !canWrite);
  $("#saveCorrection,#reason,label[for=reason]").prop("hidden", !canWrite);
  $("#correctionTitle").text("#" + report.id + (canWrite ? " 시설 연결 정정" : " 시설 연결 이력"));
  $("#currentStation").text("현재 · " + stationName(report.facilityId));
  populateFacilities($("#replacement"), L.latLng(report.lat, report.lon));
  if (
    report.facilityId &&
    !$("#replacement option")
      .toArray()
      .some((o) => o.value === report.facilityId)
  )
    $("<option>")
      .val(report.facilityId)
      .text(stationName(report.facilityId) + " · 기존 연결")
      .appendTo("#replacement");
  $("#replacement").val(report.facilityId || "");
  $("#reason").val("");
  $("#correctionError").text("");
  const log = $("#changeLog").empty();
  $("#correction")[0].showModal();
  try {
    const changes = await $.getJSON("/api/reports/" + report.id + "/facility-changes");
    if (correcting !== report) return;
    if (!changes.length) log.text("아직 정정 기록이 없습니다.");
    for (const c of changes) {
      $("<p>")
        .text(
          stationName(c.previousId) +
            " → " +
            stationName(c.nextId) +
            " · " +
            c.reason +
            " · " +
            kst(c.changedAt) +
            " · " +
            (c.changedBy || "계정 미기록"),
        )
        .appendTo(log);
    }
  } catch {
    if (correcting === report) log.text("이력을 불러오지 못했습니다.");
  }
}
$("#closeCorrection").on("click", () => $("#correction")[0].close());
$("#correctionForm").on("submit", async function (e) {
  e.preventDefault();
  const report = correcting;
  let stale = false;
  const facilityId = $("#replacement").val() || null;
  if (facilityId === report.facilityId) return $("#correctionError").text("현재와 다른 시설을 선택하세요.");
  const save = $("#saveCorrection").prop("disabled", true);
  try {
    await write("/api/reports/" + report.id + "/facility", "PATCH", {
      facilityId,
      version: report.linkVersion,
      reason: $("#reason").val(),
    });
    $("#correction")[0].close();
    await load();
    notice("시설 연결과 정정 기록을 저장했습니다.");
  } catch (e) {
    if (e.status === 409) {
      if (correcting === report) {
        stale = true;
        $("#correctionError").text(
          "다른 담당자가 먼저 정정했습니다. 사유를 복사한 뒤 닫고 최신 연결을 확인하세요.",
        );
      }
      await load();
    } else $("#correctionError").text("저장하지 못했습니다. 대상 시설과 사유를 확인하세요.");
  } finally {
    if (correcting === report) save.prop("disabled", stale);
  }
});
async function showNearby(point) {
  const results = $("#nearby").text("주변 신고를 찾는 중입니다.");
  try {
    const candidates = await $.getJSON("/api/reports/nearby", {
      lat: point.lat,
      lon: point.lng,
    });
    if (position !== point) return;
    results.empty();
    if (!candidates.length) results.text("주변에 접수된 신고가 없습니다.");
    for (const candidate of candidates) {
      const button = $('<button type="button" class="nearby-report">').appendTo(results);
      $("<b>")
        .text(Math.round(candidate.distanceMeters) + "m")
        .appendTo(button);
      $("<span>").text(candidate.description).appendTo(button);
      button.on("click", async () => {
        $("#intake")[0].close();
        if (position === point) jump(candidate.id);
      });
    }
  } catch {
    if (position === point) results.text("주변 조회에 실패했습니다. 새 민원은 접수할 수 있습니다.");
  }
}
function intakeAt(latlng) {
  if (!canWrite || !bounds.contains(latlng)) return notice("서울 도심 점선 안의 위치를 선택하세요.");
  position = latlng;
  submission = null;
  el("latitude").value = String(Number(latlng.lat.toFixed(7)));
  el("longitude").value = String(Number(latlng.lng.toFixed(7)));
  el("coordinate").open = false;
  if (picking) pick(false);
  $("#location").text("선택 위치 · " + latlng.lat.toFixed(5) + ", " + latlng.lng.toFixed(5));
  $("#formError").text("");
  if (!el("intake").open) el("intake").showModal();
  populateFacilities($("#facility"), latlng);
  showNearby(latlng);
}
function applyPoint() {
  const lat = Number(el("latitude").value),
    lon = Number(el("longitude").value);
  if (!Number.isFinite(lat) || !Number.isFinite(lon) || !bounds.contains([lat, lon])) {
    el("formError").textContent = "좌표가 관할 밖입니다. 범위를 확인하세요.";
    el("coordinate").open = true;
    return;
  }
  map.panTo([lat, lon], { animate: false });
  intakeAt(L.latLng(lat, lon));
  el("description").focus();
}
el("locate").onclick = applyPoint;
for (const id of ["latitude", "longitude"])
  el(id).onkeydown = (e) => {
    if (e.key === "Enter") {
      e.preventDefault();
      applyPoint();
    }
  };
map.on("click", ({ latlng }) => {
  if (picking) intakeAt(latlng);
});
$("#center").on("click", () => intakeAt(map.getCenter()));
$("#cancel").on("click", () => $("#intake")[0].close());
$("#form").on("submit", async function (e) {
  e.preventDefault();
  if (
    Number(el("latitude").value) !== Number(position.lat.toFixed(7)) ||
    Number(el("longitude").value) !== Number(position.lng.toFixed(7))
  ) {
    el("coordinate").open = true;
    el("formError").textContent = "변경한 좌표를 먼저 적용해 주세요.";
    return;
  }
  const submit = $(this).find("button:last").prop("disabled", true);
  try {
    const input = {
      description: $("#description").val(),
      lat: position.lat,
      lon: position.lng,
      facilityId: $("#facility").val() || null,
    };
    const source = JSON.stringify(input);
    if (submission?.source !== source) submission = { source, key: crypto.randomUUID() };
    await write("/api/reports", "POST", { ...input, submissionKey: submission.key });
    clearFilters();
    this.reset();
    $("#intake")[0].close();
    $("#filter").val("all");
    notice("접수했습니다. 유사 사례와 추천 분류를 확인하세요.");
    await load();
  } catch {
    $("#formError").text("접수하지 못했습니다. 내용은 공백 제외 양 끝을 정리한 뒤 3~300자여야 합니다.");
  } finally {
    submit.prop("disabled", false);
  }
});
let work;
async function openWork(report, finishing = false) {
  const context = { report, finishing };
  work = context;
  const readOnly = !canWrite || report.stage === "완료";
  $("#dispatchTitle").text(
    "#" + report.id + " " + (finishing ? "조치 완료" : readOnly ? "업무 이력" : "배정과 업무 기록"),
  );
  el("similar").open = false;
  el("priorCases").replaceChildren();
  $("#dispatchDescription").text(report.description);
  $("#dispatchFields").prop("disabled", readOnly || finishing);
  $("#assignee").val(report.assignee || "");
  $("#dueOn").val(report.dueOn || "");
  $("#urgent").prop("checked", report.urgent);
  $("#noteLabel")
    .text(finishing ? "완료한 조치 내용" : "인수인계 메모")
    .prop("hidden", readOnly);
  $("#workNote").val("").prop("disabled", readOnly).prop("hidden", readOnly);
  $("#saveWork")
    .prop("hidden", readOnly)
    .prop("disabled", false)
    .text(finishing ? "완료 기록 저장" : "배정·기록 저장");
  $("#workError").text("");
  const history = $("#workHistory").text("이력을 불러오는 중입니다.");
  $("#dispatch")[0].showModal();
  if (finishing) $("#workNote").trigger("focus");
  try {
    const events = await $.getJSON("/api/reports/" + report.id + "/work-history");
    if (work !== context) return;
    history.empty();
    if (!events.length) history.text("아직 등록된 업무 이력이 없습니다.");
    if ((events[0]?.revision || 0) !== report.workVersion) {
      $("#saveWork").prop("disabled", true);
      $("#workError").text("새로운 변경이 있습니다. 닫고 새로고침해 주세요.");
    }
    for (const event of events) {
      const entry = $('<div class="entry">').appendTo(history);
      $("<strong>")
        .text(event.action + " · " + (event.assignee || "미배정"))
        .appendTo(entry);
      $("<small>")
        .text(
          kst(event.changedAt) +
            " · " +
            (event.changedBy || "계정 미기록") +
            " · " +
            (event.urgent ? "긴급" : "일반") +
            " · " +
            (event.dueOn || "기한 없음"),
        )
        .appendTo(entry);
      if (event.priorCompletedAt)
        $("<small>")
          .text("이전 완료 · " + kst(event.priorCompletedAt))
          .appendTo(entry);
      if (event.note) $("<p>").text(event.note).appendTo(entry);
    }
  } catch {
    if (work === context) history.text("이력을 불러오지 못했습니다.");
  }
}
$("#closeWork").on("click", () => $("#dispatch")[0].close());
$("#dispatch").on("close", () => {
  work = null;
});
$("#dispatchForm").on("submit", async function (event) {
  event.preventDefault();
  const context = work;
  if (!canWrite || !context || context.report.stage === "완료") return;
  const { report, finishing } = context;
  const note = $("#workNote").val().trim();
  if (!note) return $("#workError").text("업무 내용을 적어 주세요.");
  const body = { note, version: report.workVersion };
  if (finishing) body.stage = "완료";
  else
    Object.assign(body, {
      assignee: $("#assignee").val().trim() || null,
      dueOn: $("#dueOn").val() || null,
      urgent: $("#urgent").is(":checked"),
    });
  $("#saveWork").prop("disabled", true);
  try {
    await write("/api/reports/" + report.id + (finishing ? "/stage" : "/dispatch"), "PATCH", body);
    if (work === context) $("#dispatch")[0].close();
    if (await load()) notice(finishing ? "조치 완료를 기록했습니다." : "배정과 업무 이력을 저장했습니다.");
  } catch (error) {
    if (error.status === 409) {
      if (work === context)
        $("#workError").text(
          "다른 변경이 먼저 반영됐습니다. 메모를 복사한 후 닫고 최신 업무를 다시 열어 주세요.",
        );
      await load();
    } else if (work === context) {
      $("#workError").text("저장하지 못했습니다. 기한과 메모, 연결 상태를 확인하세요.");
      $("#saveWork").prop("disabled", false);
    }
  }
});
let editContext;
async function openEdit(r, reopen) {
  const context = { r, reopen };
  editContext = context;
  const disabled = !canWrite || (!reopen && r.stage === "완료");
  el("changeTitle").textContent =
    "#" + r.id + " " + (reopen ? "다시 열기" : disabled ? "분류 이력" : "분류 정정");
  el("changeSummary").textContent = r.description + "\n현재 분류 · " + r.category;
  el("nextLabel").value = r.category;
  el("newLabel").hidden = disabled || reopen;
  el("changeWhy").value = "";
  el("why").hidden = el("changeWhy").disabled = disabled;
  el("changeError").textContent = "";
  const save = el("saveEdit");
  save.hidden = disabled;
  save.disabled = false;
  save.textContent = reopen ? "진행으로 돌리기" : "정정 저장";
  el("classes").textContent = "이력을 불러오는 중입니다.";
  el("change").showModal();
  try {
    const events = await $.getJSON("/api/reports/" + r.id + "/classifications");
    if (editContext !== context) return;
    const entries = el("classes");
    entries.replaceChildren();
    if (!events.length) entries.textContent = "이전 버전에서 확정된 분류입니다. 이전 담당자 기록이 없습니다.";
    for (const e of events) {
      const node = text("div", "", "entry");
      node.append(
        text("strong", (e.previousLabel || "검토 대기") + " → " + e.nextLabel),
        text("small", kst(e.changedAt) + " · " + e.changedBy),
        text("p", e.reason),
      );
      entries.append(node);
    }
  } catch {
    if (editContext === context) el("classes").textContent = "이력을 불러오지 못했습니다.";
  }
}
el("changeForm").onsubmit = async (e) => {
  e.preventDefault();
  const context = editContext;
  const { r, reopen } = context;
  const reason = el("changeWhy").value.trim(),
    category = el("nextLabel").value;
  const error = el("changeError");
  if (!canWrite || !reason || (!reopen && category === r.category)) {
    error.textContent = "변경할 내용과 사유를 확인하세요.";
    return;
  }
  el("saveEdit").disabled = true;
  try {
    await write(
      "/api/reports/" + r.id + (reopen ? "/reopen" : "/classification"),
      "PATCH",
      reopen
        ? { version: r.workVersion, note: reason }
        : { previous: r.category, category, version: r.workVersion, reason },
    );
    if (editContext === context) el("change").close();
    await load();
    notice(reopen ? "민원을 진행 상태로 돌렸습니다." : "분류를 정정했습니다.");
  } catch (e) {
    if (editContext !== context) return;
    error.textContent =
      e.status === 409
        ? "다른 담당자가 먼저 변경했습니다. 사유를 복사한 뒤 최신 목록에서 다시 시도하세요."
        : "저장하지 못했습니다. 연결과 입력값을 확인하세요.";
    el("saveEdit").disabled = e.status === 409;
  }
};
for (const close of document.querySelectorAll("[data-close]"))
  close.onclick = () => close.closest("dialog").close();
el("similar").ontoggle = async () => {
  const here = work,
    list = el("priorCases");
  if (!here || !el("similar").open) return;
  list.textContent = "비슷한 사례를 찾고 있습니다.";
  try {
    const cases = await $.getJSON("/api/reports/" + here.report.id + "/similar");
    if (work !== here) return;
    list.textContent = cases.length ? "" : "비슷한 조치 완료 사례를 찾지 못했습니다.";
    for (const row of cases) {
      const item = text("div", "", "entry");
      item.append(
        text("strong", "#" + row.id + " · " + row.category + " · " + row.description),
        text("small", "완료 " + kst(row.completedAt)),
        text("p", row.resolution || "완료 메모가 없습니다."),
      );
      list.append(item);
    }
  } catch {
    if (work === here) list.textContent = "사례를 불러오지 못했습니다.";
  }
};
