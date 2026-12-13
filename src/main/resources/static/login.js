"use strict";
const element = (id) => document.getElementById(id);
const form = element("access"),
  fields = form.elements,
  enter = element("enter"),
  problem = element("error");
let state,
  registering = false;
async function prepare() {
  try {
    const res = await fetch("/api/session", { cache: "no-store" });
    if (!res.ok) throw Error();
    state = await res.json();
    if (!state.team || state.login) return location.replace("/");
    enter.disabled = false;
  } catch {
    problem.textContent = "서버에 연결할 수 없습니다. 운영실 실행 상태를 확인한 뒤 다시 불러오세요.";
  }
}
function mode(join) {
  registering = join;
  form.reset();
  problem.textContent = "";
  fields.check.disabled =
    fields.code.disabled =
    element("checkLabel").hidden =
    element("codeLabel").hidden =
      !join;
  fields.password.autocomplete = join ? "new-password" : "current-password";
  fields.password.minLength = join ? 12 : 1;
  element("signin").setAttribute("aria-pressed", String(!join));
  element("join").setAttribute("aria-pressed", String(join));
  element("pwTitle").textContent = join ? "새 암호 · 12~128자" : "암호";
  element("hint").textContent = join
    ? "관리자는 실행 창에서, 팀원은 관리자에게 받은 코드로 등록하세요. 코드는 한 번만 사용할 수 있고 발급 후 20분 동안 유효합니다."
    : "운영 계정으로 로그인하세요.";
  enter.textContent = join ? "계정 등록" : "로그인";
}
element("signin").onclick = () => mode(false);
element("join").onclick = () => mode(true);
form.onsubmit = async (event) => {
  event.preventDefault();
  if (!state || enter.disabled) return;
  if (
    registering &&
    (fields.check.value !== fields.password.value ||
      [...fields.password.value].length < 12 ||
      !fields.password.value.trim())
  ) {
    problem.textContent = "공백 외 문자가 포함된 12자 이상 암호를 두 번 똑같이 입력하세요.";
    return;
  }
  const login = fields.username.value,
    password = fields.password.value;
  problem.textContent = "";
  element("signin").disabled = element("join").disabled = enter.disabled = true;
  try {
    const headers = { [state.header]: state.token };
    if (registering) headers["Content-Type"] = "application/json";
    const response = await fetch(registering ? "/api/enroll" : "/login", {
      method: "POST",
      headers,
      body: registering
        ? JSON.stringify({ login, password, code: fields.code.value.trim() })
        : new URLSearchParams({ username: login, password }),
    });
    if (!response.ok) {
      problem.textContent =
        response.status === 429
          ? "잠시 후 다시 시도하세요. 1분 뒤에 다시 로그인할 수 있습니다."
          : response.status === 403
            ? "로그인 화면이 만료되었습니다. 페이지를 새로고침하세요."
            : registering
              ? "아이디, 코드 유효 기간, 암호 길이를 확인하세요."
              : "아이디와 암호 또는 계정 상태를 확인하세요.";
      return;
    }
    if (registering) {
      mode(false);
      fields.username.value = login;
      fields.password.focus();
      element("hint").textContent = "등록했습니다. 방금 설정한 암호로 로그인하세요.";
    } else {
      form.reset();
      location.replace("/");
    }
  } catch {
    problem.textContent = "서버 연결을 확인하고 다시 시도하세요.";
  } finally {
    element("signin").disabled = element("join").disabled = enter.disabled = false;
  }
};
prepare();
