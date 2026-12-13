> 1.6 이하의 구조, 평가, 배포 과정 기록입니다. 2.0의 실행과 운영은 [현재 안내서](README.md)를 따르세요.

# Civic Atlas | 서울 도심 시설 민원 관제

지도에서 고장 위치를 지정하면 비슷한 과거 사례를 찾아 시설 유형을 추천합니다. 담당자는 원문과 추천 근거를 함께 보고 도로·조명·배수·기타 중 하나로 확정합니다. 서울광장과 청계광장 일대의 가상 민원을 사용한 단일 운영실 포트폴리오입니다.

![지도와 접수 목록, AI 추천과 담당자 분류를 함께 보여 주는 관제 화면](docs/desk.png)

## 1.6.0 · 현장 배정과 인수인계

JDK 17 이상과 Maven으로 이 브랜치의 실행 파일을 만듭니다. 아래의 기존 1.5.0 릴리스와 OpenStack 설치 스크립트는 이전 배포본입니다.

```sh
mvn clean verify
node --test scripts/test_queue.cjs
java -jar target/civic-atlas-1.6.0.war
```

[운영실 열기](http://localhost:8080)에서 시설을 고르거나 신고를 검색합니다. 지도 점선 안을 누르거나 지도를 이동하고 **지도 중심에 접수**를 선택합니다.

![민원 담당 팀을 검색하고 기한이 지난 건만 골라 본 운영실](docs/dispatch.png)

1. **배정·기록**에서 담당자 또는 팀, 기한, 긴급 여부와 인수인계 메모를 저장합니다. 담당을 비워 배정을 해제하거나 메모만 추가할 수도 있습니다.
2. 상단 통계는 선택한 시설과 검색어에 해당하는 전체 내역입니다. **미배정**이나 **기한 경과**를 누르면 미완료 건으로 지도와 목록을 좁힙니다. 마감일은 서울 날짜가 바뀐 후에 경과로 표시합니다. **새로고침**으로 다른 창의 변경을 가져옵니다.
3. 분류 확정 후 조치를 시작하고 완료 내용을 남깁니다. 완료한 건은 **업무 이력**으로 다시 볼 수 있습니다. 같은 민원을 두 창에서 고치면 먼저 저장한 변경을 유지합니다.
4. **목록 CSV**는 현재 필터와 검색에 맞는 항목만 내려받습니다. 신고 원문과 담당자 정보가 포함되므로 보관과 공유에 주의하세요.

### 시연 자료 없는 장부

```sh
ATLAS_SAMPLES=false ATLAS_DATA="$PWD/data/operations" java -jar target/civic-atlas-1.6.0.war
```

새 DB를 지정하고 매번 같은 설정으로 실행합니다. 기본 시연 모드는 예시 민원 세 건을 추가합니다. 옵션을 끄면 기존 민원을 지우지 않고 추가만 건너뜁니다. 이전 버전의 민원은 담당·기한 미지정 상태에서 시작하며 과거 업무 이력을 임의로 만들지 않습니다.

이 버전은 한 운영실의 로컬 또는 SSH 터널 사용을 전제로 합니다. 담당자명은 업무용 표기이며 로그인 계정이나 본인 인증 기록이 아닙니다. 공개 인터넷에 직접 노출하지 마세요. 지도 타일은 OpenStreetMap에서 받아오며 신고 본문과 업무 메모는 로컬 서버에 저장합니다.

### API 변경

- `PATCH /api/reports/{id}/dispatch`에서 목록의 workVersion을 version으로 보내고 assignee, dueOn(YYYY-MM-DD), urgent, note를 함께 보냅니다. 담당·기한은 null로 비울 수 있고 메모는 1~400자입니다.
- `PATCH /api/reports/{id}/stage`는 stage와 version, 선택 메모 note를 받습니다. 이전 클라이언트는 배정 변경이 없는 민원에 한해 version 생략이 가능합니다. 업무 저장과 상태 전환은 같은 버전과 행 잠금을 사용합니다. 충돌 시 409를 반환합니다.
- `GET /api/reports/{id}/work-history`로 담당·기한·우선순위·메모·조치 시각을 최신 순서로 확인합니다. 시설 정정은 기존 linkVersion을 별도로 사용합니다.

## 운영 대기열과 복구 검증

접수 내역에서 **미완료 · 오래된 순**을 선택합니다. 조치가 끝난 민원은 대기열과 지도에서 빠지고 전체 이력에는 남습니다. 시설을 지정해 해당 대여소의 미완료 건만 볼 수 있습니다. 신규 접수 시각은 DB가 기록하며 화면에 한국 시간으로 표시합니다. 이전 버전의 민원과 시연용 기본 자료는 접수 시각이 없어 맨 앞에서 접수 번호순으로 정렬합니다. 대기 시간은 화면을 다시 표시하는 시점을 기준으로 계산합니다.

![기존 자료와 새 민원을 함께 처리하는 운영 대기열](docs/operations-queue.png)

[운영 대기열 시연 영상](https://github.com/PHJ2000/civic-atlas/releases/download/v1.5.0/civic-atlas-operations.webm)

### 로컬 백업과 복구

파일 DB를 사용하는 한 대의 서버용 절차입니다. 앱을 정상 종료한 뒤 해당 데이터 파일에 접근 가능한 계정으로 실행합니다. Java와 Python 3가 필요합니다. 아래 예시는 저장소 루트에서 빌드한 WAR와 기본 DB를 사용합니다.

```sh
mkdir -p backups recovery
python3 scripts/atlas_backup.py backup target/civic-atlas-1.6.0.war data/atlas.mv.db backups/atlas.zip
python3 scripts/atlas_backup.py restore backups/atlas.zip recovery/atlas.mv.db
ATLAS_DATA="$PWD/recovery/atlas" java -jar target/civic-atlas-1.6.0.war
```

백업은 WAR에 포함된 동일 버전의 H2로 DB를 열어 생성합니다. 복구는 ZIP 무결성을 검사한 뒤 새 파일에만 게시합니다. 두 명령 모두 대상이 이미 있으면 종료합니다. 복구 경로에서 앱을 열고 신고·시설 정정 이력을 확인한 뒤 사용할 DB 경로를 선택합니다. VM 장애에도 대비하려면 백업을 별도 저장소에 보관해야 합니다.

### 업그레이드 리허설

```sh
curl -fLsS https://github.com/PHJ2000/civic-atlas/releases/download/v1.4.0/civic-atlas-1.4.0.war -o /tmp/civic-atlas-1.4.0.war
mvn clean verify
python3 scripts/verify_upgrade.py /tmp/civic-atlas-1.4.0.war target/civic-atlas-1.6.0.war
```

리허설은 임시 DB에서 v1.4.0을 기동해 민원 접수·시설 정정·조치 완료를 수행합니다. 새 WAR로 업그레이드한 뒤 기존 필드와 정정 기록을 대조하고, 신규 접수 시각과 배정 이력을 확인합니다. 백업 복구 후 별도 서버를 시작해 데이터를 다시 대조합니다. 기존 DB 덮어쓰기와 손상된 백업 복구의 거절도 검사합니다. GitHub Actions에서 같은 절차를 실행합니다.

## 실제 대여소별 민원과 조치 이력

![광화문역 대여소의 새 민원과 완료 이력](docs/facility-history.png)

[브라우저 시연 영상](https://github.com/PHJ2000/civic-atlas/releases/download/v1.3.0/civic-atlas-facilities.webm) · [원본 네트워크 데이터 — CityBikes, Seoul Bike](https://api.citybik.es/v2/networks/seoul-bike) · [서울시 대여소 데이터 안내](https://data.seoul.go.kr/dataList/OA-15493/A/1/datasetView.do)

2026-12-02 수집한 서울 따릉이 대여소 중 관할 사각 영역 내 50곳의 ID·명칭·좌표를 포함합니다. 시설은 실제 데이터이며 민원과 조치 내역은 시연용입니다. 서버는 번들 스냅샷으로 시작하므로 시연 시 외부 API 키가 필요하지 않습니다.

1. 상단에서 **458. 광화문역 5번출구**를 선택해 위치를 확인합니다.
2. **민원 접수**를 누르고 해당 위치 근처를 찍습니다. 150m 이내 대여소가 가까운 순으로 표시됩니다. 신고 내용을 보고 연결할 대여소를 직접 고르거나 미연결 상태로 접수합니다.
3. 분류를 확정하고 조치를 완료합니다. 같은 대여소에 새 민원을 접수한 뒤 시설별 이력을 열면 미완료 민원과 과거 조치 시각을 함께 확인할 수 있습니다.

자료를 갱신하려면 저장소 루트에서 `python3 scripts/refresh_stations.py` 실행 후 다시 빌드합니다. 앱은 시작 시 한 트랜잭션에서 원본의 대여소 ID로 갱신합니다. 같은 스냅샷을 반복 적용해도 중복되지 않으며 빠진 시설은 신규 연결 후보에서 제외하고 이전 이력은 유지합니다.

## 잘못 연결한 시설 정정

신고 카드의 **시설 정정·이력**에서 현재 연결을 확인하고, 신고 지점 150m 이내의 다른 운영 시설 또는 미연결을 선택합니다. 사유를 입력해 저장하면 이전·새 시설, 사유, 변경 시각을 함께 기록합니다. 완료된 신고도 정정할 수 있으며 조치 완료 시각은 유지합니다.

같은 신고의 연결과 변경 기록을 한 트랜잭션으로 저장합니다. 이전 버전을 보고 수정한 요청에는 HTTP 409를 반환하고 화면에서 최신 연결을 다시 불러옵니다.

![시설 연결 정정과 변경 기록](docs/facility-correction.png)

## 이전 릴리스 1.5.0 시연

Java 17 이상에서 [실행 파일](https://github.com/PHJ2000/civic-atlas/releases/download/v1.5.0/civic-atlas-1.5.0.war)을 내려받고 실행합니다.

```sh
java -jar civic-atlas-1.5.0.war
```

1. 브라우저에서 http://localhost:8080 을 열고 **민원 접수**를 누릅니다.
2. 지도 점선 안을 클릭한 뒤 “가로등이 계속 깜빡입니다”를 접수합니다.
3. 맨 위 카드에서 조명 추천과 가장 비슷한 예문을 확인합니다. 현장 판단에 따라 분류를 바꿔 확정할 수 있습니다.
4. **분류 확정** 상태로 목록을 걸러 봅니다. 같은 조건을 지도에도 적용하며, 새로고침 후에도 확정 결과가 유지됩니다.

지도 타일은 인터넷 연결이 필요합니다. 민원 본문은 로컬 서버에서 처리하며 DB는 실행 위치 아래 `data/`에 저장합니다.

## 가까운 신고 확인

**민원 접수**를 누르고 청계광장의 주황색 마커에서 북쪽으로 약 70m 떨어진 곳을 선택합니다. 150m 이내 미완료 신고가 가까운 순으로 최대 5개 표시됩니다. 같은 가로등 고장이라면 해당 항목을 눌러 기존 접수로 이동합니다. 다른 시설이면 새 민원을 그대로 접수할 수 있습니다.

![청계광장 주변 신고까지의 거리와 원문을 표시한 접수 화면](docs/nearby.png)

서버는 좌표 인덱스와 사각 범위 조건으로 후보를 줄인 뒤 하버사인 공식으로 두 위경도 사이의 거리를 계산합니다. 반경과 정렬에는 반올림 전 거리를 사용합니다. 150m는 데모에서 가까운 신고를 살펴보기 위한 값입니다.

## 구현에서 확인할 부분

| 기술 | 맡은 일 |
|---|---|
| Java · Spring MVC · JSP | JSP로 관제 화면을 렌더링하고, REST API에서 관할 좌표와 입력 길이를 다시 검사 |
| JavaScript · jQuery · Leaflet | 지도 클릭을 위경도로 변환하고 비동기 접수, 상태 필터, 마커와 목록 선택을 연동 |
| SQL · H2 | 추천 분류와 확정 분류를 별도로 보존. 조건부 UPDATE로 동시에 확정해도 첫 요청만 반영하고 이후 요청에 HTTP 409 반환 |
| AI 분류 | 한글 글자 2개 단위 TF-IDF와 코사인 유사도로 최근접 예문 1개를 조회. 유사도 0.16 미만이면 미분류로 검토 요청 |
| OpenStack Heat | Nova VM, Neutron 포트·보안 그룹·Floating IP를 선언하고 cloud-init으로 릴리스 체크섬 검증과 systemd 등록 |

분류기는 직접 작성한 [라벨 예문 15개](src/main/resources/examples.tsv)를 사용합니다. 데이터와 임계값은 데모용이며 현장 민원에 대한 정확도는 측정하지 않았습니다. 담당자 수정 결과는 DB에 보존합니다.

## 분류 평가

학습 예문 15건 외에 개발용·최종 평가용 합성 문장을 각각 16건 작성했습니다. 두 세트 모두 도로·조명·배수·범위 밖 사례가 4건씩입니다. 범위 밖 사례의 기대 결과는 미분류입니다.

개발 세트에서 임계값 0.10 / 0.16 / 0.22 / 0.28 / 0.34 / 0.40의 정답 수는 각각 12 / 12 / 11 / 11 / 10 / 11입니다. 동점이면 더 높은 값을 선택해 0.16을 적용했습니다.

| 최종 평가 지표 | 결과 |
|---|---:|
| 미분류 포함 정답 | 11 / 16 |
| 자동 추천 중 정답 | 10 / 15 |
| 미분류 | 1 / 16 |
| 범위 밖 사례를 미분류로 처리 | 1 / 4 |

“가로등 옆 하수구가 막혔어요”는 배수로 분류했습니다. “가로등 기둥에 붙은 전단 제거 부탁드립니다”는 조명으로 오분류했습니다. 시설명과 고장 대상이 다르면 추천이 빗나갈 수 있어 담당자가 원문을 확인하고 확정합니다. 실제 민원 성능은 미측정입니다.

[평가 문장](src/test/resources/eval)과 함께 `mvn -Dtest=EvaluationTest test`로 결과와 오분류를 재현할 수 있습니다.

## 현장 조치

분류 확정 후 **조치 시작 → 조치 완료**를 누릅니다. 서버는 이전 상태를 검사하고 완료 시각을 기록합니다. 완료 건은 목록과 지도에 보존하고 주변 신고 후보에서 제외합니다. 이전 버전 DB의 신고는 접수 상태로 시작합니다.

![조치 완료 이력이 표시된 관제 화면](docs/work-orders.png)

## 소스에서 실행

JDK 17 이상과 Maven 3.6.3 이상이 필요합니다.

```sh
mvn clean verify
java -jar target/civic-atlas-1.6.0.war
```

[통합 테스트](src/test/java/kr/civicatlas/DeskTest.java)는 분류 수정 후 중복 확정 거절, 관할 밖 접수 거절, 변형 문장 분류와 미분류 처리를 검사합니다.

## OpenStack에서 실행

Heat와 Floating IP를 제공하는 프로젝트, 인터넷으로 나갈 수 있는 사설망, Ubuntu 24.04 cloud 이미지와 등록한 SSH 키가 필요합니다. 아래 환경 변수에 자신의 리소스 이름과 접속지 CIDR을 지정합니다.

```sh
openstack orchestration template validate -t infra/server.yaml \
  --parameter image="$IMAGE" --parameter flavor="$FLAVOR" \
  --parameter network="$NETWORK" --parameter external_network="$EXTERNAL_NETWORK" \
  --parameter key_name="$KEY_NAME" --parameter operator_cidr="$OPERATOR_CIDR"

openstack stack create civic-atlas -t infra/server.yaml --wait \
  --parameter image="$IMAGE" --parameter flavor="$FLAVOR" \
  --parameter network="$NETWORK" --parameter external_network="$EXTERNAL_NETWORK" \
  --parameter key_name="$KEY_NAME" --parameter operator_cidr="$OPERATOR_CIDR"

HOST=$(openstack stack output show civic-atlas ssh_host -f value -c output_value)
ssh ubuntu@"$HOST" 'cloud-init status --wait && systemctl is-active civic-atlas'
ssh -N -L 8080:127.0.0.1:8080 ubuntu@"$HOST"
```

인증은 SSH 키로 처리합니다. 터널을 연 상태에서 http://localhost:8080 으로 접속합니다. 데이터는 VM 로컬 디스크에 있으므로 스택 삭제 시 함께 사라집니다. 이 템플릿은 로컬에서 구문을 검사했으며 실제 클라우드 기동은 미검증입니다.
