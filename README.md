# Civic Atlas | 서울 도심 시설 민원 관제

지도에서 고장 위치를 지정하면 비슷한 과거 사례를 찾아 시설 유형을 추천합니다. 담당자는 원문과 추천 근거를 함께 보고 도로·조명·배수·기타 중 하나로 확정합니다. 서울광장과 청계광장 일대의 가상 민원을 사용한 단일 운영실 포트폴리오입니다.

![지도와 접수 목록, AI 추천과 담당자 분류를 함께 보여 주는 관제 화면](docs/desk.png)

## 1분 시연

Java 17 이상에서 [실행 파일](https://github.com/PHJ2000/civic-atlas/releases/download/v1.0.0/civic-atlas-1.0.0.war)을 내려받고 실행합니다.

```sh
java -jar civic-atlas-1.0.0.war
```

1. 브라우저에서 http://localhost:8080 을 열고 **민원 접수**를 누릅니다.
2. 지도 점선 안을 클릭한 뒤 “가로등이 계속 깜빡입니다”를 접수합니다.
3. 맨 위 카드에서 조명 추천과 가장 비슷한 예문을 확인합니다. 현장 판단에 따라 분류를 바꿔 확정할 수 있습니다.
4. **분류 확정** 상태로 목록을 걸러 봅니다. 같은 조건을 지도에도 적용하며, 새로고침 후에도 확정 결과가 유지됩니다.

지도 타일은 인터넷 연결이 필요합니다. 민원 본문은 로컬 서버에서 처리하며 DB는 실행 위치 아래 `data/`에 저장합니다.

## 구현에서 확인할 부분

| 기술 | 맡은 일 |
|---|---|
| Java · Spring MVC · JSP | JSP로 관제 화면을 렌더링하고, REST API에서 관할 좌표와 입력 길이를 다시 검사 |
| JavaScript · jQuery · Leaflet | 지도 클릭을 위경도로 변환하고 비동기 접수, 상태 필터, 마커와 목록 선택을 연동 |
| SQL · H2 | 추천 분류와 확정 분류를 별도로 보존. 조건부 UPDATE로 동시에 확정해도 첫 요청만 반영하고 이후 요청에 HTTP 409 반환 |
| AI 분류 | 한글 글자 2개 단위 TF-IDF와 코사인 유사도로 최근접 예문 1개를 조회. 유사도 0.22 미만이면 미분류로 검토 요청 |
| OpenStack Heat | Nova VM, Neutron 포트·보안 그룹·Floating IP를 선언하고 cloud-init으로 릴리스 체크섬 검증과 systemd 등록 |

분류기는 직접 작성한 [라벨 예문 15개](src/main/resources/examples.tsv)를 사용합니다. 데이터와 임계값은 데모용이며 현장 민원에 대한 정확도는 측정하지 않았습니다. 담당자 수정 결과는 DB에 보존합니다.

## 소스에서 실행

JDK 17 이상과 Maven 3.6.3 이상이 필요합니다.

```sh
mvn clean verify
java -jar target/civic-atlas-1.0.0.war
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
