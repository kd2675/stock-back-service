# Auto Market V5

## 역할

자동장은 `ORDER_BOOK` 시장에 실제 자동 참여자 계정을 투입한다. 자동 참여자도 일반 사용자와 같은 계좌·현금·보유·주문·체결 원장을 사용하며, V5는 이전 모델의 정책·상태·예약을 승계하지 않는 독립 모델이다.

운영 계약은 다음과 같다.

- `stock_auto_profile_population_contract`가 150,000 실제 계좌와 1/100 가계 거주자 지분자산 AUM을 소유한다.
- 운영 기준은 27개 프로필과 150,000개 실제 계좌다. 각 계좌는 현금·보유·예약·주문·체결 원장을 가진다.
- 대표 인구 배율은 사용하지 않는다. `represented_population_count`, `execution_account_count`와 실제 ACTIVE 계좌 수는 모두 150,000으로 대사한다.
- 자식 주문금액은 각 계좌의 실제 유동자산과 안전한도로 계산한다.
- 자동참여자 역할 AUM 기준은 한국은행 `2025년 자금순환(잠정)` 부표의 2025년말 금융자산 및 부채 잔액표, `가계 및 비영리단체 → 거주자 발행주식 및 출자지분` 자산(L57, 단위 십억원) 1,227.069조원이다. 1/100인 12.27069조원에서 활성 수동 개인 AUM을 차감한다.
- 이 통계는 상장주식만의 개인 보유액이 아니라 비영리단체와 출자지분을 포함한다. 따라서 코드·DB에서는 `household resident equity AUM`으로 부르며 `개인 국내 상장주식 자산`으로 확대 해석하지 않는다.
- 원천: [한국은행 2025년 자금순환(잠정)](https://www.bok.or.kr/portal/bbs/B0000501/view.do?depth=201264&menuNo=201264&nttId=10097406&programType=newsData&relate=Y)의 `부표_F.xlsx`.
- 주문·제출수량·체결수량은 실제 실행 원장 값 그대로 집계한다. 150,000명 환산 배율을 결과에 적용하지 않는다.
- 기관과 LP는 자동참여자 코호트 계약과 독립적으로 운용한다.

### 프로필 코호트와 실행계좌

`stock_auto_profile_cohort`는 프로필별 실제 인구, 계좌 수, 파티션 수, 목표 AUM, `attention_scale`을 저장한다.

- 27개 활성 프로필의 실제 인구와 계좌 합계는 각각 150,000이어야 한다.
- 실행계좌 합계는 활성 자동참여자와 활성 `AUTO_PARTICIPANT` 계좌의 1:1 identity 수와 같아야 한다.
- 실제 계좌 계약에서는 프로필별 인구와 계좌 수가 같고 `attention_scale = 1`이다.
- 계좌·참여자 identity, 코호트 계좌 수, 계약 계좌 수, AUM 대사는 PRE_OPEN 전에 fail-closed로 검증한다.
- 관리자는 개별 자동계좌를 조회·수정하지 않고 `profile-overviews`, `profile-cohorts`, `profile-population-contract`, 프로필 설정만 사용한다.

`stock_auto_profile_runtime_state`는 27개 프로필의 마지막 평가·주문 시각, 다음 강제 관심 시각과 순환 계좌 커서뿐 아니라 최근 동적 라우팅 시각·점수·이유·시장 지문·선택 횟수를 저장한다. 휴면 점검은 이 27행만 읽으며 계좌별 스케줄을 집계하지 않는다. 기한이 지난 프로필만 선택한 뒤 프로필 인덱스로 적격 계좌 한 건을 조회해 `PROFILE_EVALUATION`을 예약한다. 계좌별 스케줄은 현금·보유·주문 정합성과 실제 판단 대상을 위해 유지하며 프로필 작업이 선택되기 전 전수 조회하지 않는다.

자발적 관심 프로필은 현재 수익률·상승/하락 종목 폭·변동성·유동성·체결 공격성·감쇠된 공개 뉴스와 프로필 정책의 의미를 결합한 설명 가능한 희소 라우터가 5분 시뮬레이션 버킷마다 선택한다. 임계값을 넘은 프로필만 선택하므로 선택 수를 강제하지 않으며 조용한 구간에는 0개도 가능하다. `max-opportunity-profiles`와 프로필별 계좌 상한은 처리량 보호 장치일 뿐 주문수·체결수 목표가 아니다. 실행 재시도, 손절·보유기간·마감 같은 `PROFILE_EVALUATION`, 3일 휴면 깨우기는 라우터 선택과 무관한 필수 경로다.

자동참여자 행동 생성의 최상위 작업 단위는 프로필이고 병렬 실행 단위는 프로필 파티션이다. 다만 주문장 체결은 가격·시간 우선순위를 보장해야 하므로 종목 단위, 현금·보유·예약은 회계 정합성을 위해 계좌 단위로 잠근다. 이 하위 경계를 프로필 단위로 합치거나 하나의 프로필 판단을 모든 계좌에 복제하지 않는다.

150,000 실제 계좌 확장은 PRE_OPEN에서 준비한다. HTTP 트랜잭션은 확장 원장·원천 자산 스냅샷·계좌별 작업만 기록하고, `auto-participant-population-expansion` 배치가 원천 계좌별 1,000개 이하 청크로 `PREPARING` 계좌를 재개 가능하게 생성한다. 모든 청크가 끝나면 현금·보유수량·취득원가를 보존하고 기관·LP를 건드리지 않은 채 자산 이전, 실제 계좌 활성화, 27개 프로필 계약 갱신을 한 트랜잭션으로 완료한다.

### 운영 승인 경계

- 기본 시뮬레이션 하루는 현실 43,200초이며 정규장 12시간은 현실 약 6시간이다.
- 필수 재시도, 필수 프로필 평가, 선택 프로필 관심을 각 전용 인덱스로 조회한다. 선택되지 않은 프로필의 오래된 관심 일정은 매 실행 후보 집계에서 제외하며, 프로필·파티션별 due 실행계좌만 bounded 조회한다. worker 수·주문 빈도·체결 worker를 같은 배포에서 동시에 올리지 않는다.
- 파티션 수는 고빈도 프로필 512계좌, 중빈도 768계좌, 저빈도 1,024계좌당 1개를 기준으로 산정하고 각각 64·32·16개를 비상 상한으로 둔다.
- `:stock-back-service:mysqlScaleTest`와 `:stock-batch-service:mysqlScaleTest`는 150,000 실제 계좌의 프로필 집계, due 조회·상태·스케줄·장마감 writer 지연을 검증한다. `:stock-batch-service:mysqlPopulationScaleTest`는 1,500→150,000 실제 계좌 생성·자산 대사·재실행 안전성을 검증한다.
- H2 기능 테스트와 컴파일 성공은 운영 처리량 증명이 아니다. 운영 동급 MySQL에서 주문·체결 TPS, p95/p99, commit, lock wait, deadlock, due 지연, 장마감 완료시간을 별도로 측정한다.
- `stock.auto.market.step.duration` p99는 실행 주기보다 짧아야 하고, Hikari timeout·미복구 deadlock·submission rejection은 0이어야 한다.
- 위 지표는 인프라 승인 기준이며 주문수·체결수·역할 비율·가격 방향을 강제하는 입력이 아니다.


## 주요 코드와 원장

- `stock-batch-service/src/main/java/stock/batch/service/automarket/biz/AutoMarketService.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/biz/AutoMarketProfileActivationRouter.java`
- `stock-batch-service/src/main/java/stock/batch/service/automarket/biz/AutoMarketProfileAccountBudgetAllocator.java`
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
5. batch PRE_OPEN을 실행한다. 정책 생성·선택·활성화 없이 코드 고정 V5 값으로 계약 계좌 수만큼 일일 상태·스케줄을 준비한다.
6. 계약 계좌 수와 일일 상태·스케줄 및 프로필 큐 정합성을 확인한다.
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
- 자동참여자 제출 주문 수는 `target_auto_submitted_order_count`와 함께 관찰한다. 계좌 수 증가를 주문 수 강제로 바꾸거나 계좌당 대표인구 배율로 사용하지 않는다.
- 범위는 강제 자기체결 목표가 아니라 완료장 관찰 계약이다. 안전 불변식이나 실제 반대호가가 없으면 목표를 억지로 채우지 않는다.
- 장중 `target_daily_volume` pace는 자동참여자 주문의 생성·종목 선택·방향·긴급도·수량·admission에 사용하지 않는다. 자동참여자에게 전달되는 flow snapshot은 완료장 분석을 위한 추적값일 뿐 주문을 거절하거나 축소하지 않는다.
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
