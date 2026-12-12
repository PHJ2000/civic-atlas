<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" %>
<!doctype html>
<html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Civic Atlas · 시설 민원 관제</title>
<link rel="stylesheet" href="/webjars/leaflet/1.9.4/leaflet.css"><link rel="stylesheet" href="/desk.css"></head>
<body><header><strong><i>◈</i> Civic Atlas</strong><span>도시시설 운영실</span></header>
<main><div class="heading"><div><small>${district} &nbsp;/&nbsp; 시설 관리</small><h1>시설 민원 관제</h1></div><button id="new">＋ 민원 접수</button></div>
<div class="toolbar">
<label class="facility-filter">시설별 민원 이력 <select id="history"><option value="">전체 시설 및 미연결 신고</option></select></label>
<label>검색 <input type="search" id="query" maxlength="100" placeholder="담당·신고 내용·번호"></label>
<button class="quiet" id="reload">새로고침</button>
<button id="csv" class="quiet" disabled>목록 CSV ↓</button>
</div>
<section class="stats" aria-label="민원 통계"><div>전체 민원<b id="total">–</b></div><div>검토 대기<b id="waiting">–</b></div><div>분류 확정<b id="done">–</b></div>
<button class="indicator" data-show="unassigned">미배정<b id="unassigned">–</b></button>
<button class="indicator" data-show="overdue">기한 경과<b id="overdue">–</b></button></section>
<div class="workspace"><section class="panel"><h2>민원 분포 <small>${district}</small></h2><div id="map" role="region" aria-label="민원 위치 지도"></div><div class="legend"><span>● 검토 대기</span> <span>● 분류 확정</span><span class="red">● 긴급·기한 경과</span>
<button class="pin" id="center">지도 중심에 접수</button></div></section>
<section class="panel"><h2><span>접수 내역 <small id="count"></small></span> <select id="filter" aria-label="검토 상태"><option value="all">전체 상태</option><option value="queue">미완료 · 오래된 순</option><option value="unassigned">미완료 · 미배정</option><option value="urgent">미완료 · 긴급</option><option value="overdue">미완료 · 기한 경과</option><option value="finished">조치 완료</option><option value="open">검토 대기</option><option value="closed">분류 확정</option></select></h2><div id="list"></div></section></div>
<p id="notice" role="status"></p></main>
<dialog id="dispatch" aria-labelledby="dispatchTitle">
<form id="dispatchForm">
<h2 id="dispatchTitle">배정과 업무 이력</h2>
<p id="dispatchDescription"></p>
<fieldset id="dispatchFields">
<label>담당자 또는 담당 팀<input id="assignee" placeholder="비워 두면 미배정" maxlength="60" autocomplete="off"></label>
<div class="due-row"><label>처리 기한 · 한국 시간<input id="dueOn" type="date" min="2000-01-01" max="9999-12-31"></label>
<label><input type="checkbox" id="urgent"> 긴급</label></div>
</fieldset>
<label id="noteLabel" for="workNote">인수인계 메모</label>
<textarea id="workNote" required maxlength="400" rows="3" placeholder="현장 상황과 다음 조치를 적어 주세요."></textarea>
<p id="workError" role="alert"></p>
<div class="actions"><button class="quiet" type="button" id="closeWork">닫기</button><button id="saveWork">저장</button></div>
<h3>업무 이력</h3><div id="workHistory"></div>
</form></dialog>
<dialog id="correction" aria-labelledby="correctionTitle"><form id="correctionForm">
<h2 id="correctionTitle">시설 연결 정정</h2><p id="currentStation"></p>
<label>변경할 시설 <select id="replacement"></select></label>
<label for="reason">정정 사유</label><textarea id="reason" required maxlength="200"></textarea>
<div class="actions"><button type="button" id="closeCorrection" class="quiet">닫기</button><button id="saveCorrection">정정 저장</button></div>
<p role="alert" id="correctionError"></p><strong>변경 이력</strong><div id="changeLog"></div>
</form></dialog>
<dialog id="intake" aria-labelledby="intakeTitle"><form id="form"><h2 id="intakeTitle">시설 민원 접수</h2><p id="location"></p><section class="nearby"><strong>150m 이내 미완료 신고</strong><div id="nearby" aria-live="polite"></div></section><label for="facility">연결할 대여소 · 150m 이내</label><select id="facility"></select><label for="description">현장 내용</label><textarea id="description" required minlength="3" maxlength="300" rows="4" placeholder="예) 광장 입구의 빗물받이가 막혔어요"></textarea><div class="actions"><button type="button" class="quiet" id="cancel">취소</button><button>접수하기</button></div><p id="formError" role="alert"></p></form></dialog>
<script src="/webjars/jquery/3.7.1/jquery.min.js"></script><script src="/webjars/leaflet/1.9.4/leaflet.js"></script><script src="/queue.js"></script><script src="/desk.js"></script></body></html>
