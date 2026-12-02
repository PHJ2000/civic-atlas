'use strict';
const bounds = L.latLngBounds([37.561,126.969],[37.576,126.990]);
const map = L.map('map', {minZoom:14,maxZoom:19,maxBounds:bounds.pad(.5)}).setView([37.568,126.979],15);
const tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
  attribution:'&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>'
}).addTo(map);
L.rectangle(bounds,{weight:1,fill:false,color:'#718e7b',dashArray:'4 6',interactive:false}).addTo(map);
const markers = L.layerGroup().addTo(map);
let facilities = [], reports = [], picking = false, position, selected;
const notice = message => $('#notice').text(message);
tiles.once('tileerror', () => notice('배경 지도를 불러오지 못했습니다. 네트워크 연결을 확인하세요.'));
function waitingTime(receivedAt) {
  const minutes = Math.max(0, Math.floor((Date.now()-Date.parse(receivedAt))/60000));
  if (minutes < 1) return '방금 접수';
  if (minutes < 60) return '접수 후 '+minutes+'분';
  const hours = Math.floor(minutes/60);
  return hours < 24 ? '접수 후 '+hours+'시간' : '접수 후 '+Math.floor(hours/24)+'일';
}
function render() {
  const filter = $('#filter').val();
  const facilityId = $('#history').val();
  const visible = reports.filter(r => !facilityId || r.facilityId === facilityId);
  $('#total').text(visible.length);
  const closed = visible.filter(r => r.category).length;
  $('#done').text(closed);
  $('#waiting').text(visible.length - closed);
  markers.clearLayers();
  const list = $('#list').empty();
  // Imported reports predate timestamps. Show these first, in original intake order.
  if (filter === 'queue') visible.sort((a,b) => {
    if (!a.receivedAt || !b.receivedAt)
      return Number(!!a.receivedAt) - Number(!!b.receivedAt) || a.id - b.id;
    return Date.parse(a.receivedAt) - Date.parse(b.receivedAt) || a.id - b.id;
  });
  for (const r of visible) {
    if (filter === 'queue' && r.stage === '완료') continue;
    if ((filter === 'open' && r.category) || (filter === 'closed' && !r.category)) continue;
    const card = $('<article>').attr('id', 'report-' + r.id).toggleClass('active',selected === r.id).appendTo(list);
    const head = $('<div class="item-head">').appendTo(card);
    const marker = L.circleMarker([r.lat,r.lon],{radius:9,color:'#fff',weight:3,
      fillColor:r.category?'#20745f':'#c17b27',fillOpacity:1}).addTo(markers);
    function focus() {
      selected = r.id;
      $('#list article').removeClass('active');
      card.addClass('active');
      card[0].scrollIntoView({block:'nearest'});
      map.panTo(marker.getLatLng());
    }
    marker.on('click', event => { if (!picking) focus(); });
    $('<button class="pin">').text('#' + r.id + ' 위치').on('click',focus).appendTo(head);
    $('<span class="status">').addClass(r.category?'closed':'pending')
      .text(r.category?'확정 · '+r.category:'검토 대기').appendTo(head);
    if (filter === 'queue' && r.receivedAt)
      $('<span class="queue-age">').text(waitingTime(r.receivedAt)).appendTo(head);
    $('<small>').addClass('received').text(r.receivedAt ? '접수 · '+new Date(r.receivedAt).toLocaleString('ko-KR',{timeZone:'Asia/Seoul'})+' KST'
      : '이전 자료 · 접수 시각 미기록').appendTo(card);
    const facility = facilities.find(f => f.id === r.facilityId);
    if (facility) $('<button class="pin">').text(facility.name + ' · 이력').on('click', () => {
      $('#filter').val('all'); $('#history').val(facility.id).trigger('change');
    }).appendTo(card);
    $('<button class="pin">').text('시설 정정·이력').on('click',()=>openCorrection(r)).appendTo(card);
    $('<p>').text(r.description).appendTo(card);
    $('<small>').text('AI 추천 '+r.suggestion+' / '+r.evidence).appendTo(card);
    if (r.category) {
      const action = $('<div class="review">').appendTo(card);
      $('<small>').text('조치 상태 · ' + r.stage +
        (r.completedAt ? ' · ' + new Date(r.completedAt).toLocaleString('ko-KR') : '')).appendTo(action);
      if (r.stage !== '완료') {
        const next = r.stage === '접수' ? '진행' : '완료';
        $('<button>').text(next === '진행' ? '조치 시작' : '조치 완료').appendTo(action).on('click', async function(){
          this.disabled = true;
          try {
            await write('/api/reports/'+r.id+'/stage','PATCH',{stage:next});
            notice('조치 상태를 저장했습니다.');
          } catch { notice('조치 상태를 저장하지 못했습니다. 현재 상태를 확인하세요.'); }
          finally { this.disabled = false; await load(); }
        });
      }
    }
    if (!r.category) {
      const row = $('<div class="review">').appendTo(card);
      const select = $('<select aria-label="확정 분류">').appendTo(row);
      for (const label of ['도로','조명','배수','기타']) $('<option>').text(label).appendTo(select);
      select.val(r.suggestion === '미분류'?'기타':r.suggestion);
      $('<button>').text('분류 확정').appendTo(row).on('click',async function(){
        this.disabled = true;
        try {
          await write('/api/reports/'+r.id,'PATCH',{category:select.val()});
          notice('담당자 분류를 확정했습니다.');
        } catch(e) { notice(e.status===409?'다른 담당자가 먼저 확정했습니다.':'확정에 실패했습니다.'); }
        finally { this.disabled=false; await load(); }
      });
    }
  }
  if (!list.children().length) $('<p class="empty">').text('해당 상태의 민원이 없습니다.').appendTo(list);
}
function populateFacilities(choices,latlng) {
  choices.empty();
  $('<option>').val('').text('시설 미연결').appendTo(choices);
  const candidates = facilities.filter(f => f.active).map(f => ({
    facility:f, distance:map.distance(latlng,[f.lat,f.lon])
  })).filter(item => item.distance <= 150).sort((a,b) => a.distance-b.distance);
  for (const {facility,distance} of candidates)
    $('<option>').val(facility.id).text(Math.round(distance)+'m · '+facility.name).appendTo(choices);
}

let correcting;
const stationName = id => facilities.find(f => f.id === id)?.name || id || '미연결';
async function openCorrection(report) {
  correcting = report;
  $('#correctionTitle').text('#'+ report.id +' 시설 연결 정정');
  $('#currentStation').text('현재 · '+stationName(report.facilityId));
  populateFacilities($('#replacement'),L.latLng(report.lat,report.lon));
  if (report.facilityId && !$('#replacement option').toArray().some(o => o.value === report.facilityId))
    $('<option>').val(report.facilityId).text(stationName(report.facilityId)+' · 기존 연결').appendTo('#replacement');
  $('#replacement').val(report.facilityId || '');
  $('#reason').val('');
  $('#correctionError').text('');
  const log = $('#changeLog').empty();
  $('#correction')[0].showModal();
  try {
    const changes = await $.getJSON('/api/reports/'+report.id+'/facility-changes');
    if (correcting !== report) return;
    if (!changes.length) log.text('아직 정정 기록이 없습니다.');
    for (const c of changes) {
      $('<p>').text(stationName(c.previousId)+' → '+stationName(c.nextId)+' · '+c.reason+' · '+
        new Date(c.changedAt).toLocaleString('ko-KR')).appendTo(log);
    }
  } catch { if (correcting === report) log.text('이력을 불러오지 못했습니다.'); }
}
$('#closeCorrection').on('click',()=>$('#correction')[0].close());
$('#correctionForm').on('submit',async function(e){
  e.preventDefault();
  const report=correcting;
  const facilityId=$('#replacement').val() || null;
  if (facilityId===report.facilityId) return $('#correctionError').text('현재와 다른 시설을 선택하세요.');
  const save=$('#saveCorrection').prop('disabled',true);
  try {
    await write('/api/reports/'+report.id+'/facility','PATCH',{facilityId,version:report.linkVersion,reason:$('#reason').val()});
    $('#correction')[0].close(); await load(); notice('시설 연결과 정정 기록을 저장했습니다.');
  } catch(e) {
    if(e.status===409){ $('#correction')[0].close(); await load(); notice('다른 담당자가 먼저 정정했습니다. 현재 연결을 확인하세요.'); }
    else $('#correctionError').text('저장하지 못했습니다. 대상 시설과 사유를 확인하세요.');
  } finally {save.prop('disabled',false);}
});
async function load(){
  try { reports=await $.getJSON('/api/reports'); render(); }
  catch { notice('접수 내역을 불러오지 못했습니다. 새로고침해 주세요.'); }
}
function write(url,method,data){ return $.ajax({url,method,contentType:'application/json',data:JSON.stringify(data)}); }
$('#filter').on('change',render);
let facilityPin;
$('#history').on('change', function(){
  if (facilityPin) map.removeLayer(facilityPin);
  const facility = facilities.find(f => f.id === this.value);
  if (facility) {
    facilityPin = L.circleMarker([facility.lat,facility.lon],{radius:15,color:'#3654a3',fill:false})
      .addTo(map).bindTooltip(document.createTextNode(facility.name));
    map.panTo(facilityPin.getLatLng());
    $('#filter').val('all');
  }
  render();
});
$('#new').on('click',()=>{
  picking=!picking;
  $('#map').toggleClass('picking',picking);
  $('#new').text(picking?'위치 선택 취소':'＋ 민원 접수');
  notice(picking?'지도 점선 안에서 현장 위치를 선택하세요.':'');
  if(picking) $('#map')[0].scrollIntoView({block:'nearest'});
});
async function showNearby(point) {
  const results = $('#nearby').text('주변 신고를 찾는 중입니다.');
  try {
    const candidates = await $.getJSON('/api/reports/nearby', {lat:point.lat, lon:point.lng});
    if (position !== point) return;
    results.empty();
    if (!candidates.length) results.text('주변에 접수된 신고가 없습니다.');
    for (const candidate of candidates) {
      const button = $('<button type="button" class="nearby-report">').appendTo(results);
      $('<b>').text(Math.round(candidate.distanceMeters) + 'm').appendTo(button);
      $('<span>').text(candidate.description).appendTo(button);
      button.on('click', async () => {
        $('#intake')[0].close();
        $('#history').val('').trigger('change'); $('#filter').val('all');
        await load();
        $('#report-' + candidate.id + ' .pin').trigger('click').trigger('focus');
      });
    }
  } catch {
    if (position === point) results.text('주변 조회에 실패했습니다. 새 민원은 접수할 수 있습니다.');
  }
}
map.on('click',({latlng})=>{
  if (!picking) return;
  if (!bounds.contains(latlng)) return notice('서울 도심 점선 안의 위치를 선택하세요.');
  position=latlng;
  $('#new').trigger('click');
  $('#location').text('선택 위치 · '+latlng.lat.toFixed(5)+', '+latlng.lng.toFixed(5));
  $('#formError').text('');
  $('#intake')[0].showModal();
  populateFacilities($('#facility'),latlng);
  showNearby(latlng);
});
$('#cancel').on('click',()=>$('#intake')[0].close());
$('#form').on('submit',async function(e){
  e.preventDefault();
  const submit=$(this).find('button:last').prop('disabled',true);
  try {
    await write('/api/reports','POST',{description:$('#description').val(),lat:position.lat,lon:position.lng,facilityId:$('#facility').val() || null});
    $('#history').val('').trigger('change'); this.reset(); $('#intake')[0].close(); $('#filter').val('all');
    notice('민원을 접수했습니다. AI 추천을 검토하세요.'); await load();
  } catch { $('#formError').text('접수하지 못했습니다. 내용은 공백 제외 양 끝을 정리한 뒤 3~300자여야 합니다.'); }
  finally { submit.prop('disabled',false); }
});
async function start(){
  try {
    facilities = await $.getJSON('/api/facilities');
    for (const f of facilities) $('<option>').val(f.id).text(f.name + (f.active?'':' · 현재 자료에서 제외')).appendTo('#history');
  } catch { notice('대여소 목록을 불러오지 못했습니다. 새로고침해 주세요.'); }
  await load();
}
start();
