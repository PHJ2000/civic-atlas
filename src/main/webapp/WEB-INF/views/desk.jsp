<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" %>
<!doctype html>
<html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Civic Atlas · 시설 민원 관제</title>
<link rel="stylesheet" href="/webjars/leaflet/1.9.4/leaflet.css"><link rel="stylesheet" href="/desk.css"></head>
<body><header><strong><i>◈</i> Civic Atlas</strong><span>도시시설 운영실</span></header>
<main><div class="heading"><div><small>${district} &nbsp;/&nbsp; 시설 관리</small><h1>시설 민원 관제</h1></div><button id="new">＋ 민원 접수</button></div>
<label class="facility-filter">시설별 민원 이력 <select id="history"><option value="">전체 시설 및 미연결 신고</option></select></label>
<section class="stats" aria-label="민원 통계"><div>전체 민원<b id="total">–</b></div><div>검토 대기<b id="waiting">–</b></div><div>분류 확정<b id="done">–</b></div></section>
<div class="workspace"><section class="panel"><h2>민원 분포 <small>${district}</small></h2><div id="map" aria-label="민원 위치 지도"></div><div class="legend"><span>● 검토 대기</span> <span>● 분류 확정</span></div></section>
<section class="panel"><h2>접수 내역 <select id="filter" aria-label="검토 상태"><option value="all">전체 상태</option><option value="queue">미완료 · 오래된 순</option><option value="open">검토 대기</option><option value="closed">분류 확정</option></select></h2><div id="list"></div></section></div>
<p id="notice" role="status"></p></main>
<dialog id="correction"><form id="correctionForm">
<h2 id="correctionTitle">시설 연결 정정</h2><p id="currentStation"></p>
<label>변경할 시설 <select id="replacement"></select></label>
<label for="reason">정정 사유</label><textarea id="reason" required maxlength="200"></textarea>
<div class="actions"><button type="button" id="closeCorrection" class="quiet">닫기</button><button id="saveCorrection">정정 저장</button></div>
<p role="alert" id="correctionError"></p><strong>변경 이력</strong><div id="changeLog"></div>
</form></dialog>
<dialog id="intake"><form id="form"><h2>시설 민원 접수</h2><p id="location"></p><section class="nearby"><strong>150m 이내 미완료 신고</strong><div id="nearby" aria-live="polite"></div></section><label for="facility">연결할 대여소 · 150m 이내</label><select id="facility"></select><label for="description">현장 내용</label><textarea id="description" required minlength="3" maxlength="300" rows="4" placeholder="예) 광장 입구의 빗물받이가 막혔어요"></textarea><div class="actions"><button type="button" class="quiet" id="cancel">취소</button><button>접수하기</button></div><p id="formError" role="alert"></p></form></dialog>
<script src="/webjars/jquery/3.7.1/jquery.min.js"></script><script src="/webjars/leaflet/1.9.4/leaflet.js"></script><script src="/desk.js"></script></body></html>
