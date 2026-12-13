"use strict";
const roles = { VIEWER: "조회", OPERATOR: "처리", ADMIN: "관리" };
let section = "board",
  token = 0;
function view(name) {
  if (!state || (name === "team" && state.privilege !== "ADMIN")) return;
  if (name === "brief" && !valid()) {
    notice("올바른 접수 기간을 선택하세요.");
    return;
  }
  if (picking) pick(false);
  section = name;
  token += 1;
  for (const id of ["board", "brief", "team"]) {
    el(id).hidden = id !== name;
    if (id === name) el(id + "Tab").setAttribute("aria-current", "page");
    else el(id + "Tab").removeAttribute("aria-current");
  }
  if (name === "brief") prepareBrief();
  if (name === "team") team();
  if (name === "board") {
    map.invalidateSize();
    load();
  }
  window.scrollTo({ top: 0 });
}
for (const b of document.querySelectorAll("[data-view]")) b.onclick = () => view(b.dataset.view);
el("briefBack").onclick = () => view("board");
el("print").onclick = () => window.print();
async function prepareBrief() {
  const serial = token,
    p = params(),
    title = titleFor(p);
  const destination = el("briefData"),
    head = el("briefSummary");
  head.replaceChildren(text("b", title));
  destination.textContent = "교대 내역을 정리하고 있습니다.";
  el("print").disabled = true;
  try {
    const result = await $.getJSON("/api/brief?" + p);
    if (serial !== token) return;
    destination.replaceChildren();
    const active = result.rows.filter((r) => r.stage !== "완료");
    head.append(
      text(
        "p",
        kst(result.createdAt) +
          " 기준 · " +
          result.login +
          " · 전체 " +
          result.total.toLocaleString("ko-KR") +
          "건",
      ),
    );
    if (!result.total) {
      destination.append(text("p", "조건에 맞는 민원이 없습니다.", "empty"));
      return;
    }
    head.append(
      text(
        "p",
        "미완료 " +
          active.length +
          "건 · 긴급 " +
          active.filter((r) => r.urgent).length +
          "건 · 기한 경과 " +
          active.filter((r) => WorkQueue.late(r, result.day)).length +
          "건 · 미배정 " +
          active.filter((r) => !r.assignee).length +
          "건",
      ),
    );
    const panel = text("section", "", "panel roomy");
    const headers = ["번호", "현장과 분류", "배정·기한", "최근 업무 기록"];
    const table = text("table", "", "summaryTable");
    const tr = table.createTHead().insertRow();
    headers.forEach((label) => tr.append(text("th", label)));
    const body = table.createTBody();
    for (const item of result.rows) {
      const line = body.insertRow();
      const cols = headers.map((key) => {
        const td = line.insertCell();
        td.dataset.key = key;
        return td;
      });
      cols[0].append(text("b", "#" + item.id), text("small", item.stage));
      if (item.urgent && item.stage !== "완료") cols[0].append(text("small", "긴급", "red"));
      cols[1].append(
        text("strong", item.description),
        text("small", (item.category || "검토 대기") + " · " + (item.facility || "미연결")),
        text("small", "접수 " + kst(item.receivedAt)),
      );
      cols[2].append(
        text("b", item.assignee || "미배정"),
        text(
          "small",
          item.completedAt ? "완료 " + kst(item.completedAt) : WorkQueue.dueLabel(item, result.day),
          WorkQueue.late(item, result.day) ? "red" : "",
        ),
      );
      cols[3].append(document.createTextNode(item.note || "업무 메모 없음"));
      if (item.changedAt)
        cols[3].append(text("small", kst(item.changedAt) + " · " + (item.changedBy || "계정 미기록")));
    }
    panel.append(table);
    destination.append(panel);
    el("print").disabled = false;
  } catch (err) {
    if (serial !== token) return;
    destination.textContent =
      err.status === 422
        ? "보고서는 200건까지 만들 수 있습니다. 민원 관제에서 시설·기간·상태를 좁히거나 목록 CSV를 이용하세요."
        : "보고서를 불러오지 못했습니다. 조회 조건을 확인하세요.";
  }
}
const teamPath = "/api/admin/team";
let teamQuery = 0;
async function team() {
  const serial = ++teamQuery;
  const root = el("users"),
    log = el("teamHistory");
  root.textContent = "구성원을 확인하고 있습니다.";
  log.replaceChildren();
  el("teamError").textContent = "";
  try {
    const result = await $.getJSON(teamPath);
    if (serial !== teamQuery || section !== "team") return;
    root.replaceChildren();
    for (const user of result.users) {
      const item = text("div", "", "member");
      const title = text("div", "");
      title.append(text("strong", user.displayName), text("small", user.login + " · " + kst(user.changedAt)));
      const expiry = user.expiresAt ? new Date(user.expiresAt).valueOf() : 0;
      item.append(
        title,
        text("span", user.enabled ? "활성" : expiry > Date.now() ? "등록 대기" : expiry ? "만료" : "중지"),
      );
      const own = user.login === state.login;
      const controls = text("div", "", "actions");
      if (own || !user.enabled) item.append(text("span", roles[user.privilege]));
      else {
        const select = document.createElement("select");
        for (const [v, label] of Object.entries(roles)) select.add(new Option(label, v));
        select.value = user.privilege;
        select.setAttribute("aria-label", user.login + " 권한");
        item.append(select);
        const save = button("권한 변경", () => confirmAction(user, "role", select.value), "small quiet");
        save.disabled = true;
        select.onchange = () => {
          save.disabled = select.value === user.privilege;
        };
        controls.append(save);
      }
      if (own) controls.append(text("small", "내 계정"));
      else {
        controls.append(button("코드 재발급", () => confirmAction(user, "reset"), "small quiet"));
        if (user.enabled || expiry)
          controls.append(button("계정 중지", () => confirmAction(user, "disable"), "small quiet"));
      }
      item.append(controls);
      root.append(item);
    }
    for (const row of result.history) {
      const item = text("div", "", "activity");
      item.append(
        text("span", "작업자 " + row.actor),
        text("span", "대상 " + row.subject),
        text("b", row.action),
        text("small", kst(row.changedAt)),
      );
      log.append(item);
    }
    if (!result.history.length) log.textContent = "계정 변경 기록이 없습니다.";
  } catch {
    if (serial === teamQuery) root.textContent = "계정 정보를 불러오지 못했습니다.";
  }
}
el("teamReload").onclick = team;
function showTicket(ticket) {
  el("ticketText").value = ticket.code;
  el("ticketTarget").textContent = "아이디 · " + ticket.login;
  el("ticketExpiry").textContent = kst(ticket.expiresAt) + "까지 유효합니다.";
  el("copy").textContent = "코드 복사";
  el("ticket").showModal();
}
el("ticket").onclose = () => {
  el("ticketText").value = "";
};
el("copy").onclick = async () => {
  try {
    await navigator.clipboard.writeText(el("ticketText").value);
    el("copy").textContent = "복사됨";
  } catch {
    el("ticketText").select();
    el("copy").textContent = "선택한 코드 복사";
  }
};
el("invite").onsubmit = async function (e) {
  e.preventDefault();
  const trigger = this.querySelector("button");
  trigger.disabled = true;
  try {
    const ticket = await write(teamPath, "POST", Object.fromEntries(new FormData(this)));
    this.reset();
    showTicket(ticket);
    await team();
  } catch (err) {
    el("teamError").textContent =
      err.status === 409
        ? "이미 등록된 아이디입니다. 기존 구성원을 확인하세요."
        : "초대하지 못했습니다. 입력한 정보와 권한을 확인하세요.";
  } finally {
    trigger.disabled = false;
  }
};
function confirmAction(user, command, privilege) {
  const op =
    command === "role"
      ? "권한을 " + roles[privilege] + "로 변경"
      : command === "reset"
        ? "기존 암호와 코드를 폐기하고 새 코드를 발급"
        : "계정을 중지하고 기존 암호와 코드를 폐기";
  el("approveBody").textContent =
    user.login + " 계정의 " + op + "합니다. 이 사용자의 기존 세션은 사용할 수 없습니다.";
  el("confirm").onclick = async () => {
    el("confirm").disabled = true;
    try {
      const data = await write(teamPath + "/" + encodeURIComponent(user.login), "PATCH", {
        command,
        privilege,
        revision: user.revision,
      });
      el("approve").close();
      if (data) showTicket(data);
      await team();
    } catch (err) {
      el("approve").close();
      el("teamError").textContent =
        err.status === 409
          ? "다른 변경이 먼저 반영됐습니다. 팀 새로고침 후 다시 시도하세요."
          : "계정 변경 권한과 상태를 확인하세요.";
    } finally {
      el("confirm").disabled = false;
    }
  };
  el("approve").showModal();
}
el("logout").onclick = async () => {
  try {
    await write("/logout", "POST", {});
    location.replace("/login.html");
  } catch {
    notice("로그아웃 상태를 확인할 수 없습니다. 새로고침하세요.");
  }
};
el("account").onclick = () => {
  el("password").reset();
  el("passError").textContent = "";
  el("pass").showModal();
};
el("pass").onclose = () => el("password").reset();
el("password").onsubmit = async function (e) {
  e.preventDefault();
  const { current, password, verify } = Object.fromEntries(new FormData(this));
  if (password !== verify || current === password || [...password].length < 12 || !password.trim()) {
    el("passError").textContent = "기존과 다른 새 암호를 두 번 똑같이 입력하세요.";
    return;
  }
  const save = this.querySelector("button:last-child");
  save.disabled = true;
  try {
    await write("/api/password", "POST", { current, password });
    this.reset();
    location.replace("/login.html");
  } catch {
    el("passError").textContent = "현재 암호와 새 암호 길이를 확인하세요.";
  } finally {
    save.disabled = false;
  }
};
async function start() {
  try {
    state = await $.getJSON("/api/session");
    if (state.team && !state.login) return location.replace("/login.html");
    canWrite = state.privilege !== "VIEWER";
    el("demo").hidden = state.team;
    el("account").hidden = el("logout").hidden = !state.team;
    el("account").textContent = state.displayName + " · " + roles[state.privilege];
    el("account").title = "암호 변경";
    el("new").hidden = el("center").hidden = !canWrite;
    el("teamTab").hidden = state.privilege !== "ADMIN";
    facilities = await $.getJSON("/api/facilities");
    for (const f of facilities)
      el("history").add(new Option(f.name + (f.active ? "" : " · 운영 중지"), f.id));
    await load(1);
    fit();
  } catch {
    el("list").textContent = "운영실을 열 수 없습니다. 서버 상태를 확인하고 페이지를 다시 열어 주세요.";
  }
}
window.addEventListener("pageshow", (e) => {
  if (e.persisted) location.reload();
});
start();
