-- In-memory demo only. Exercise realistic queue states without touching a team database.
UPDATE reports SET received_at=DATEADD('MINUTE',sample_key*30-3550,CURRENT_TIMESTAMP), intake_by='demo'
 WHERE sample_key BETWEEN 1 AND 3;

INSERT INTO reports(sample_key,description,lat,lon,suggestion,evidence,category,stage,urgent,assignee)
VALUES
 (4,'광화문광장 서쪽 보도에 턱이 생겼습니다.',37.57183,126.97604,'도로','유사 사례 · 보도블록이 들떴어요','도로','완료',FALSE,'도로 정비팀'),
 (5,'명동성당 옆 골목 보안등이 깜빡입니다.',37.56325,126.98742,'조명','유사 사례 · 보안등 불빛이 깜빡입니다','조명','진행',FALSE,'야간 점검반'),
 (6,'정동사거리 남쪽 가로등이 꺼져 있습니다.',37.56773,126.97023,'조명','유사 사례 · 가로등이 꺼져 있어요','조명','접수',FALSE,'시설 1팀'),
 (7,'종각역 앞 하수구에서 물이 역류합니다.',37.57018,126.98221,'배수','유사 사례 · 하수구에서 물이 역류합니다','배수','진행',TRUE,'배수 지원팀'),
 (8,'을지로입구역 사거리 차도에 포트홀이 생겼습니다.',37.56629,126.98366,'도로','유사 사례 · 차도에 포트홀이 생겼습니다',NULL,'접수',TRUE,'도로 정비팀');

UPDATE reports SET received_at=DATEADD('MINUTE',CASE WHEN sample_key<=5 THEN sample_key*20-3400 ELSE sample_key*20-165 END,CURRENT_TIMESTAMP),
 intake_by='demo', work_version=1,
 due_on=DATEADD('DAY',CASE sample_key WHEN 5 THEN -1 WHEN 6 THEN 2 ELSE 0 END,
 CAST(CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul' AS DATE)),
 reviewed_by=CASE WHEN category IS NOT NULL THEN 'demo' END,
 reviewed_at=CASE WHEN category IS NOT NULL THEN DATEADD('MINUTE',CASE WHEN sample_key<=5 THEN sample_key*20-3395 ELSE sample_key*20-160 END,CURRENT_TIMESTAMP) END,
 completed_at=CASE WHEN stage='완료' THEN DATEADD('MINUTE',-35,CURRENT_TIMESTAMP) END
 WHERE sample_key BETWEEN 4 AND 8;

INSERT INTO class_history(report_id,next_label,reason,changed_by,changed_at)
 SELECT id,category,'분류 확정','demo',reviewed_at FROM reports WHERE sample_key BETWEEN 4 AND 7;
INSERT INTO work_history(report_id,revision,action,stage,assignee,due_on,urgent,note,changed_by,changed_at)
 SELECT id,1,CASE stage WHEN '완료' THEN '조치 완료' WHEN '진행' THEN '조치 시작' ELSE '담당 배정' END,
 stage,assignee,due_on,urgent,
 CASE sample_key
  WHEN 4 THEN '보도 단차를 정리하고 통행 상태를 확인했습니다.'
  WHEN 5 THEN '저녁 점등 시간에 조명 동작을 다시 확인하세요.'
  WHEN 6 THEN '야간 점검 일정과 전구 재고를 확인해 주세요.'
  WHEN 7 THEN '현장에서 배수 상태를 점검 중입니다.'
  ELSE '신고 위치를 확인하고 현장 사진을 요청해 주세요.' END,
 'demo',COALESCE(completed_at, DATEADD('MINUTE',5,received_at))
 FROM reports WHERE sample_key BETWEEN 4 AND 8;
