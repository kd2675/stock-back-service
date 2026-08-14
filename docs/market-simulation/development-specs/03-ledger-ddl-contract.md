# Ledger And DDL Contract

## 기준

stock 운영 MySQL business DDL의 canonical source는 `stock-back-service/src/main/resources/db/ddl/stock_all.sql`이다. batch의 `stock_h2.sql`은 테스트용 복제본이며, 공유 컬럼·CHECK·인덱스 계약을 MySQL 정의와 맞춰야 한다.

기존 운영 DB의 V5 독립 전환은 `stock_auto_participant_v5_fresh_start_alter.sql`로 수행한다. 이미 fresh-start를 적용한 운영 DB에서 DB 정책 리비전 개념만 제거할 때는 `stock_auto_participant_v5_code_model_alter.sql`을 이어서 적용한다. 두 파일 모두 주문 수량·체결·보유·현금 금액을 재작성하지 않는다.

## 핵심 원장

- `stock_account`, `stock_account_cash_flow`: 현금과 입출금 감사.
- `stock_holding`: 보유수량, 매도 예약수량, 평균단가.
- `stock_order`: 주문과 생성 당시의 자동행동 metadata 스냅샷.
- `stock_execution`: 체결 원장. 한 체결은 BUY·SELL 계좌 양쪽을 연결한다.
- `stock_price`, `stock_price_tick`: 최신 가격과 시계열.
- `stock_order_book_instrument`, `stock_order_book_market_config`: 주문장 종목과 시장 상태.
- `stock_auto_market_config`: 자동장 종목별 수량·TTL·압력 설정.
- `stock_auto_participant`: 내부 자동 실행자. 실행자 1개는 실제 회계 계좌 1개와 대응한다.
- `stock_auto_profile_population_contract`: 150,000 실제 투자자·계좌 수와 한국은행 가계·비영리단체 거주자 발행주식·출자지분 자산 1/100 계약.
- `stock_auto_profile_cohort`: 27개 프로필별 실제 인구·계좌·파티션·목표 AUM 계약.
- `stock_auto_participant_profile_config`: V5 프로필별 설정.
- `stock_auto_participant_v5_daily_state`: 거래일별 계정 행동, 이벤트 순번, 제출·체결·취소 누계.
- `stock_auto_participant_v5_order_schedule`: 계정별 다음 의사결정 시각과 lease.
- `stock_auto_participant_v5_runtime_failure`: worker transaction 밖에 보존하는 장중 실패 감사.
- `stock_auto_participant_v5_calibration_snapshot`: 완료장 모델·계정 identity·전체 시장·자동참여자 범위 대사.
- `stock_auto_participant_v5_calibration_symbol_snapshot`: 완료장 종목별 주식수·거래량·거래대금 대사.
- `stock_scaled_market_contract`: 1/100 구조, 실제 실행계정 수, 자동 주문수 목표.
- `stock_corporate_action`, `stock_corporate_action_entitlement`: 기업행사와 권리·청약 원장.
- `portfolio_snapshot`: 거래일별 자산·보유·랭킹 스냅샷.

## V5 스키마 불변식

- `stock_auto_participant_profile_config.behavior_model_version`은 V5만 허용한다.
- 프로필 운영값 쓰기 API는 행동모델 버전을 입력받지 않으며 새 행의 V5 표식은 엔티티 코드가 기록한다.
- V5 실행값은 `AutoParticipantV5ModelParameters.codeDefined()`의 불변 코드값이며 정책 JSON·활성화 일정 테이블을 두지 않는다.
- V5 일일 상태와 주문 스케줄은 새로 빈 상태에서 시작한다.
- 폐기된 계좌별 `represented_participant_count`와 `population_weight` 컬럼은 존재하지 않는다. 계좌 한 개는 한 사람이다.
- `stock_auto_profile_population_contract.execution_account_count`와 실행계좌 코호트 합계는 실제 활성 자동 실행계좌 수와 같아야 한다.
- 인구 배율은 관심 이벤트·주문·체결 수량 어느 쪽에도 곱하지 않는다.
- `target_auto_submitted_order_count`는 양수인 완료장 관찰값이며 계좌 수를 주문 강제로 환산하는 배율이 아니다.
- 과거 `stock_order.auto_behavior_model_version` 값은 감사 이력이라 변경하지 않는다. 라이브 reader는 V5 주문만 읽는다.
- V5 주문의 기존 `auto_policy_version` 값과 일일 상태·intent·캘리브레이션의 `model_version`은 숫자 모델 표식 `5`로 정규화한다. DB 정책 개정이나 활성화 순번으로 사용하지 않는다.
- 제출수량·체결수량·취소잔량은 음수가 될 수 없고 체결·취소 누계는 제출수량을 초과할 수 없다.
- AUTO 총 체결 참여량은 BUY 체결수량과 SELL 체결수량의 합으로 저장한다.
- 시장 거래량은 BUY 합계, SELL 합계, `(BUY + SELL) / 2`가 서로 같아야 한다.
- 캘리브레이션의 제출수량·총 체결 참여량·제출 주문수 50%~200% band 상태는 원시 숫자와 함께 저장한다.
- 같은 close run 재집계와 같은 일자·계약·모델의 정정 close run은 이전 header/symbol basis를 한 트랜잭션에서 교체한다.

## 전환 fail-close 조건

V5 fresh-start ALTER는 다음 중 하나라도 만족하지 않으면 중단한다.

- 시뮬레이션 시계가 실행 중이다.
- 열린 주문이 있다.
- ACTIVE 자동 주문 intent가 있다.
- 보유 또는 현금 예약이 남아 있다.
- 실행 재시도의 원본 주문이 없거나, V3/V4 자동참여자 주문이 아니거나, 원본 주문이 종결 상태가 아니다.
- 실제 활성 참여자 계정 수가 계약의 `engine_participant_count`와 다르다.
- V5 테이블이 이미 있어 재적용 여부가 불분명하다.

ALTER는 이전 자동행동 정책 테이블을 삭제하고 V5-only CHECK를 다시 만든 뒤 빈 V5 원장을 생성한다. batch PRE_OPEN은 정책을 생성하거나 활성화하지 않고 `AutoParticipantV5ModelParameters.codeDefined()`로 날짜별 상태·스케줄만 준비한다.
종결된 V3/V4 주문에 연결된 실행 재시도 잔여는 런타임 상태로 삭제하지만 원본 `stock_order`는 수정하지 않는다.

## 공통 DB 불변식

- `stock_order.market_type`은 `VIRTUAL_PRICE`, `ORDER_BOOK`만 허용한다.
- `stock_order.order_type`은 `LIMIT`, `MARKET`만 허용한다.
- 시장 상태는 `OPEN`, `CLOSED`, `HALTED`만 허용한다.
- 보유·현금 예약은 열린 주문 잔량과 일치해야 하고 가용 자산을 초과할 수 없다.
- 동일 체결의 BUY 수량과 SELL 수량은 같다. 참여자 구성비는 양쪽 계좌 원장을 분모로 계산하고 시장 거래량은 한쪽만 센다.
- 주문장 캔들과 일봉은 양쪽 계좌 행을 두 번 세지 않는다.
- `portfolio_snapshot`의 보유량 계열은 모두 NULL이거나 모두 0 이상이며 예약매도는 보유를 초과하지 않는다.
- 자동 참여자 탈퇴는 원장을 삭제하지 않고 미체결·예약·예산을 정리한 뒤 보유를 시스템 보관 계정으로 이전한다.
- 역할 재배분은 보유 row 직접 수정을 사용하지 않고 paired 내부 주문·체결 또는 명시적 전환 원장을 사용한다.
- 기업행사 entitlement는 고정된 완료 `FULL_MARKET` close run을 기준으로 계산하며 재시도도 같은 basis를 사용한다.

## 조회와 부하 계약

- 최신 가격은 `(symbol, price_time, id)` 인덱스를 역방향 탐색한다.
- 계좌별 최신 주문·체결은 계좌 선두 인덱스로 제한하며 전체 이력을 `GROUP BY MAX`로 훑지 않는다.
- 장중 스케줄 claim은 lease와 row lock을 사용하고 동일 계정의 잔여량을 중복 예약하지 않는다.
- 관리자 polling은 hot 주문·체결 원장을 매번 집계하지 않고 완료장 불변 캘리브레이션을 읽는다.
- MySQL 동시성 검증은 운영 버전과 같은 MySQL 8.0.32에서 수행한다.

## 변경 순서

1. canonical MySQL DDL과 정방향 ALTER를 먼저 작성한다.
2. back entity·repository·readiness validator를 맞춘다.
3. batch JDBC와 H2 DDL·readiness validator를 맞춘다.
4. API DTO와 front TypeScript 계약을 맞춘다.
5. MySQL DDL contract, H2 schema, 기능·동시성 테스트를 수행한다.
6. 서버를 모두 정지하고 fail-close 대사 뒤 운영 ALTER를 적용한다.
7. 적용 후 테이블·컬럼·CHECK·row count를 다시 대사한다.

## 검증

- `./gradlew :stock-back-service:test`
- `./gradlew :stock-batch-service:test`
- `node scripts/verify-stock-initial-scope.mjs`
- `node scripts/verify-stock-auto-profiles.mjs`
- `node scripts/verify-stock-front-contract.mjs`
