# Auto Market V5

## 역할

자동장은 `ORDER_BOOK` 시장에 실제 자동 참여자 계정을 투입한다. 자동 참여자도 일반 사용자와 같은 계좌·현금·보유·주문·체결 원장을 사용하며, V5는 이전 모델의 정책·상태·예약을 승계하지 않는 독립 모델이다.

현재 운영 계약은 다음과 같다.

- 실행 참여자 150명은 DB의 실제 계좌 150개다.
- 계좌, 주문, 제출수량, 체결수량은 모두 1:1로 기록한다.
- 대표인구 배율이나 숨은 코호트 주문을 사용하지 않는다.
- 각 계좌의 현금·보유·총자산은 그 참여자 본인에게 직접 배정된 실제 자산이다. 다른 참여자의 자산을 합산하거나 대표하지 않는다.
- 참여자 수를 늘릴 때는 필요한 수만큼 실제 참여자와 계좌를 추가한다.
- 시장 거래량은 체결 BUY 합계이며, 동일하게 SELL 합계 및 `(BUY + SELL) / 2`와 같다.

## 주요 코드와 원장

- `stock-batch-service/src/main/java/stock/batch/service/automarket/biz/AutoMarketService.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/v5/AutoParticipantV5Kernel.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/v5/profile/V5ProfileDefinitionCatalog.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/v5/profile/V5ProfileAlgorithmCatalog.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/v5/profile/V5ThoughtEngine.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/v5/cancellation/V5CancellationPlanner.java`
- `stock-batch-service/src/main/java/stock/batch/service/marketclose/biz/AutoParticipantV5CalibrationSnapshotService.java`
- `stock-back-service/src/main/java/stock/back/service/market/biz/AutoParticipantV5OperationsService.java`
- `stock-back-service/src/main/java/stock/back/service/market/biz/AutoParticipantV5CalibrationService.java`
- `stock_auto_participant_v5_daily_state`
- `stock_auto_participant_v5_order_schedule`
- `stock_auto_participant_v5_runtime_failure`
- `stock_auto_participant_v5_calibration_snapshot`
- `stock_auto_participant_v5_calibration_symbol_snapshot`

## 독립 시작 절차

1. back, batch, front 프로세스와 시뮬레이션 시계를 정지한다.
2. 열린 주문, 활성 intent, 현금·보유 예약이 모두 0인지 확인한다. 실행 재시도는 종결된 V3/V4 원본 주문에 연결된 잔여만 허용한다.
3. `stock_auto_participant_v5_fresh_start_alter.sql`을 적용한다.
4. 구 정책 테이블이 제거됐고 V5 상태·예약·실패·캘리브레이션 원장이 비어 있는지 대사한다.
5. batch PRE_OPEN을 실행한다. 정책 생성·선택·활성화 없이 코드 고정 V5 값으로 150개 일일 상태·스케줄을 준비한다.
6. 150개 일일 상태·스케줄과 프로필 큐 정합성을 확인한다.
7. 첫 완료장의 V5 캘리브레이션으로 코드 모델의 운영 결과를 확인한다.

과거 주문의 모델 식별자는 불변 감사 스냅샷으로 남을 수 있지만, V5 실행 reader와 취소 worker는 V5 주문만 처리한다.
전환이 허용한 종결 V3/V4 실행 재시도 행은 폐기되며 그 원본 주문은 감사 원장에 그대로 보존된다.

## 27개 프로필 계약

`AutoParticipantProfileType`의 27개 값은 `V5ProfileDefinitionCatalog`에서 서로 다른 알고리즘 ID를 갖고 `V5ProfileAlgorithmCatalog`의 명시적 분기로 실행된다. 하나의 공통 점수식에 프로필 이름만 바꾸는 구조는 허용하지 않는다.

| 프로필 | 주 행동 |
| --- | --- |
| `NEWS_REACTIVE` | 최신 보고서와 주의 신호에 반응 |
| `MOMENTUM_FOLLOWER` | 단기·중기 추세가 일치할 때 추종 |
| `CONTRARIAN` | 군중·추세 극단에서 반대 판단 |
| `LOSS_AVERSE` | 손실 확정을 늦추고 이익 구간을 보수적으로 정리 |
| `OVERCONFIDENT` | 자신감과 주의가 높을 때 강한 확신 주문 |
| `HERD_FOLLOWER` | 군중과 단기 추세가 합치될 때 추종 |
| `PASSIVE_LIMIT_TRADER` | 자산배분 범위 밖에서 post-only 리밸런싱 |
| `NOISE_TRADER` | 결정적 시드 기반의 무작위 방향·행동 |
| `VALUE_ANCHOR` | 20거래일 가격 괴리의 회귀 판단 |
| `SCALPER` | 초단기 신호와 빠른 포지션 종료 |
| `DAY_TRADER` | 장중 판단과 마감 전 포지션 종료 |
| `SWING_TRADER` | 며칠 단위 추세·낙폭 판단 |
| `LONG_TERM_HOLDER` | 장기 보유와 저빈도 리밸런싱 |
| `PAYDAY_ACCUMULATOR` | 정기 입금 전용 예산 안에서 매수 |
| `DIVIDEND_REINVESTOR` | 배당 원천별 전용 예산 안에서 재투자 |
| `LIMIT_DOWN_TRAPPED` | 하한가·탈출 재시도 중심 |
| `AVERAGE_DOWN_BUYER` | 횟수·기간·집중도 제한 안에서 물타기 |
| `STOP_LOSS_TRADER` | 낙폭과 종료 재시도에 따른 손절 |
| `FOMO_BUYER` | 상승 군중 신호에 대한 추격 매수 |
| `PANIC_SELLER` | 공포·낙폭 신호에 대한 매도 |
| `DIP_BUYER` | 하락 뒤 반전 신호에서 저점 매수 |
| `PROFIT_LOCKER` | 이익 임계값에서 분할 이익 실현 |
| `LIQUIDITY_AVOIDANT` | 스프레드·깊이 악화 시 주문 회피 |
| `CASH_DEFENSIVE` | 현금 버퍼를 우선하는 자산배분 |
| `WHALE` | 시장 깊이 안에서 큰 주문을 분할 |
| `SMALL_DIVERSIFIER` | 저비중·미보유 종목 중심 분산 |
| `OBSERVER` | 드문 강한 신호에만 소량 반응 |

## 사고·의외성·취소

- 각 알고리즘은 그 주문 문맥에 필요한 핵심 사고와 선택 사고만 요청한다.
- `V5ThoughtEngine`은 참가자 persona, 신호 salience, 피로도, 거래일, 이벤트 순번을 사용해 선택 사고를 결정한다. 모든 사고를 매 주문마다 계산하지 않는다.
- 안전 veto가 필요한 사고는 무작위 선택에서 제외하지 않는다.
- 모든 프로필은 작은 확률의 `SURPRISE` 변형을 가질 수 있다. 같은 원장 문맥은 항상 같은 결과를 재현하고, 수량·긴급도는 안전 범위 안에 묶인다.
- 매도 가능 수량이 없는 SELL 판단을 BUY로 바꾸지 않는다. 매수 현금이 없는 BUY도 SELL로 바꾸지 않고 HOLD한다.
- 취소는 목표 취소율을 맞추는 고정 비율이 아니다. 27개 프로필별 취소 정책과 주문 나이, 가격 이탈, 부분체결, post-only 여부, 실행 목적을 합쳐 결정한다.
- TTL 만료는 항상 취소하지만, TTL 이전 취소는 동일 입력에서 재현 가능한 프로필 판단이다.

## 수량·주문수·캘리브레이션

- 주문 수량은 V5 사고 결과와 실제 현금·가용 보유·예약·종목 상한·목적성 예산으로 계산한다.
- `population_weight`나 대표 계정 수를 곱하는 단계는 없다.
- 활성 1/100 계약의 자동참여자 제출수량과 총 체결 참여량은 기존 일일 목표 거래량의 50%~200% 범위로 감사한다.
- 총 체결 참여량은 AUTO 계정의 BUY와 SELL 체결수량 합이다. 시장 전체 거래량과 혼동하지 않는다.
- 자동참여자 제출 주문 수는 `target_auto_submitted_order_count`의 50%~200% 범위로 감사한다. 현재 150계정 기준 목표는 계정당 16건, 총 2,400건이다.
- 범위는 강제 자기체결 목표가 아니라 완료장 관찰 계약이다. 안전 불변식이나 실제 반대호가가 없으면 목표를 억지로 채우지 않는다.
- 장중 worker 실패, 계정 identity 불일치, 모델 metadata 불일치, 주식·역할·reference 계약 위반은 완료장 검증을 실패시킨다.
- 관리자 polling은 hot 주문·체결 원장을 재집계하지 않고 완료장 불변 캘리브레이션 스냅샷을 읽는다.

## 공통 불변식

- 자동장은 주문장 시장에서만 동작한다.
- 자동 참여자에게 초기 보유 주식을 임의 지급하지 않는다. 보유는 실제 체결 또는 명시적 운영 전환 원장으로만 생긴다.
- 주문 방향은 프로필 판단이 정하며 거래량 pace gap이 방향을 강제하지 않는다.
- LP의 양방향 호가·재고 의무와 기관 포트폴리오 주문은 각각 별도 엔진이 담당한다.
- 동일 계좌 또는 동일 자기체결 그룹 사이의 체결은 후보 조회와 잠금 후 재검증에서 차단한다.
- 한 번의 계획 안에서 이미 예약한 현금과 수량은 다음 주문의 가용량에서 차감한다.
- 자동 주문은 `stock_order`에 고정 모델 표식 5, 이벤트 순번, 사고 trace, 취소·실행 metadata를 저장한다.
- 탈퇴는 미체결·예약·전용 예산을 정리하고 보유를 `SYSTEM_CUSTODY`로 이전한 뒤 계좌를 종료한다. 과거 원장은 삭제하지 않는다.

## 관리자 API

- `GET /api/stock/v1/markets/auto-market/v5/operations`
이 API는 배포 코드의 V5 모델 식별자, 일일 상태와 완료장 검증을 조회하기만 한다.
V5 전용 설정·활성화·런타임·리비전 API는 없다. 실행값 변경은 코드 변경과 배포로만
수행하고 전체 자동장 중지는 공통 batch job runtime control을 사용한다. 프로필 운영값
저장 요청도 행동모델 버전을 받지 않는다.

## 검증

- `node scripts/verify-stock-auto-profiles.mjs`
- `node scripts/verify-stock-front-contract.mjs`
- `./gradlew :stock-batch-service:test`
- `./gradlew :stock-back-service:test`
- `cd stock-front-service && npm run lint && npm run build`
