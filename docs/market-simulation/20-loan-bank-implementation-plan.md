## 결론

대출은행은 구현할 수 있지만, 현재 구조에 단순히 `대출 실행 → stock_account.cash_balance 증가` 방식으로 붙이면 안 됩니다.

그렇게 구현하면 다음 문제가 즉시 발생합니다.

- 대출금이 외부 입금·투자원금으로 오인됨
- 대출받은 금액만큼 수익과 랭킹이 상승함
- 이자 발생이 포트폴리오 손익에 반영되지 않음
- 연체 상태에서도 매수·유상증자 청약·계좌 탈퇴가 가능함
- 장마감 정산 중 대출금이 지급되면 스냅샷과 실제 잔액이 달라짐
- 관리자가 기준금리를 수정했을 때 기존 고정금리 대출까지 바뀔 수 있음
- 은행의 대출재원이 무한대로 생성될 수 있음

따라서 구현 순서는 다음이어야 합니다.

> 부채·순자산 회계 기반 → 은행 원장 → 기준금리 → 상품 버전 → 발행 한도 → 신청·승인 → 계약·지급 → 이자 발생 → 상환·연체 → 포트폴리오·랭킹 통합

이번 검토는 `stock-back-service`, `stock-batch-service`, `stock-front-service`의 계좌·현금·주문·기업행동·장마감·포트폴리오·랭킹·시뮬레이션 시계 경로를 기준으로 진행했으며 코드는 수정하지 않았습니다.

## 1. 현재 프로젝트에서 먼저 해결해야 할 구조적 문제

### 1.1 대출금이 투자원금으로 계산되는 문제

현재 현금흐름은 `DEPOSIT/WITHDRAW`와 `reason`만 가집니다.

[stock_all.sql](../../src/main/resources/db/ddl/stock_all.sql:255)

순입금 계산은 명시적인 회계 분류가 아니라 다음 예외 규칙입니다.

- 배당이 아닌 모든 입금은 투자원금 증가
- 유상증자 청약이 아닌 모든 출금은 투자원금 감소

[StockAccountCashFlowRepository.java](../../src/main/java/stock/back/service/database/repository/StockAccountCashFlowRepository.java:15)

따라서 대출금 500만 원을 일반 `DEPOSIT`으로 기록하면 투자원금이 500만 원 증가합니다. 반대로 대출 원금 상환을 일반 `WITHDRAW`로 기록하면 투자원금이 감소합니다. 둘 다 틀린 회계입니다.

선행 수정안은 `stock_account_cash_flow`에 다음을 추가하는 것입니다.

- `economic_category`
- `net_contribution_delta`
- `loan_id`
- `loan_ledger_id`
- `effective_business_date`
- `idempotency_key`

`net_contribution_delta`의 예시는 다음과 같습니다.

| 현금흐름 | 계좌 현금 | 투자원금 변화 |
|---|---:|---:|
| 계좌 최초 지급 | 증가 | `+금액` |
| 관리자 외부 입금 | 증가 | `+금액` |
| 관리자 외부 출금 | 감소 | `-금액` |
| 배당 | 증가 | `0` |
| 유상증자 청약 | 감소 | `0` |
| 대출 지급 | 증가 | `0` |
| 대출 원금 상환 | 감소 | `0` |
| 대출이자 납부 | 감소 | `0` |

기존의 `reason <> ...` 조건들은 모두 `SUM(net_contribution_delta)`로 교체해야 합니다. 현재 이 예외 계산은 계좌 조회뿐 아니라 장마감 스냅샷과 관리자·자동참여자 집계에도 중복되어 있습니다.

[MarketCloseRolloverWriter.java](../../../stock-batch-service/src/main/java/stock/batch/service/batch/marketclose/writer/MarketCloseRolloverWriter.java:607)

### 1.2 총자산과 순자산이 구분되지 않음

현재 실시간 포트폴리오는 다음 식을 사용합니다.

```text
totalAsset = 현금 + 예약매수현금 + 보유주식 평가액
totalProfit = totalAsset - 순입금
```

[TradingResponseMapper.java](../../src/main/java/stock/back/service/trading/biz/TradingResponseMapper.java:116)

장마감 정산도 똑같이 부채가 없는 총자산을 사용합니다.

[PortfolioSnapshotProcessor.java](../../../stock-batch-service/src/main/java/stock/batch/service/batch/settlement/processor/PortfolioSnapshotProcessor.java:21)

DB 제약도 `total_profit = total_asset - net_contribution`으로 고정되어 있습니다.

[stock_all.sql](../../src/main/resources/db/ddl/stock_all.sql:2780)

이 상태에서 500만 원 대출을 받으면 투자 성과와 관계없이 자산과 수익이 500만 원 증가합니다.

대출 도입 후 계산식은 다음으로 바꿔야 합니다.

```text
grossAsset
= 가용현금
+ 예약매수현금
+ 청약예치자산
+ 보유주식 평가액

principalLiability
= 미상환 대출원금

interestLiability
= 미지급 발생이자
+ 연체이자

totalLiability
= principalLiability + interestLiability

netAsset
= grossAsset - totalLiability

totalProfit
= netAsset - netContribution

returnRate
= totalProfit / netContribution × 100
```

호환성을 위해 기존 `total_asset`은 당분간 `grossAsset` 의미로 유지하고 다음 컬럼을 추가하는 것이 안전합니다.

- `principal_liability`
- `interest_liability`
- `total_liability`
- `net_asset`

`net_asset`은 음수가 될 수 있어야 합니다.

프론트도 현재 “추정 총자산”과 자산 차트를 `totalAsset`으로 표시합니다.

[PortfolioClient.tsx](../../../stock-front-service/app/portfolio/PortfolioClient.tsx:117)

[AssetLineChart.tsx](../../../stock-front-service/app/components/AssetLineChart.tsx:11)

대출 도입 후에는 순자산을 대표값과 차트 기준으로 사용하고, 총자산과 부채는 별도 항목으로 보여줘야 합니다.

### 1.3 은행을 주식시장 참여자로 만들면 안 됨

현재 계좌 참여자 유형은 일반·자동·기관·LP·인수기관·시스템보관 계좌입니다.

[stock_all.sql](../../src/main/resources/db/ddl/stock_all.sql:103)

대출은행은 주식 주문을 내는 시장 참여자가 아닙니다. 따라서 `BANK` 유형의 `stock_account`를 추가하는 방식은 권하지 않습니다.

은행은 별도 재무 원장으로 둬야 합니다.

```text
은행 현금
+ 대출원금 채권
+ 이자 채권
= 은행 총자산
```

대출 지급은 무한 화폐 생성이 아니라 다음 이동이어야 합니다.

| 사건 | 사용자 | 은행 | 사용자 순자산 |
|---|---|---|---:|
| 승인 제안 | 변화 없음 | 지급예정액 예약 | 변화 없음 |
| 대출 지급 X | 현금 `+X`, 원금부채 `+X` | 현금 `-X`, 원금채권 `+X` | `0` |
| 이자 발생 I | 이자부채 `+I` | 이자채권 `+I` | `-I` |
| 원리금 상환 | 현금 감소, 부채 감소 | 현금 증가, 채권 감소 | 원칙적으로 `0` |

상환 시점에 손실을 다시 인식하면 안 됩니다. 사용자의 금융비용은 이자 발생 시점에 이미 순자산에서 차감되어야 합니다.

## 2. 금리 모델

### 2.1 공통 금융금리와 관리자 기준금리

관리자가 전체 금리 기준을 정하는 방향은 적절합니다. 다만 대출 전용 설정이나 하나의 수정 가능한 값으로 만들면 안 됩니다.

대출·예금·단기자금·기관 조달비용처럼 앞으로 추가될 금융 기능이 같은 기준을 참조할 수 있도록 다음 두 원장으로 분리하는 것이 맞습니다.

```text
stock_financial_rate
    ↓ 1:N
stock_financial_rate_version
    ↓
대출상품 / 예금상품 / 연체정책 / 기관 조달정책
```

`stock_financial_rate`는 금리의 안정적인 식별자와 의미를 가집니다.

- `id`
- `rate_code`
- `rate_name`
- `rate_category`
- `description`
- `annualization_basis`
- `enabled`
- `created_at`
- `updated_at`

`stock_financial_rate_version`은 실제 금리값과 적용 이력의 불변 원장입니다.

- `id`
- `financial_rate_id`
- `version_no`
- `annual_rate_bps`
- `effective_business_date`
- `status`
- `change_reason`
- `changed_by`
- `created_at`
- `activated_at`
- `retired_at`

가능한 금리 정의 예시는 다음과 같습니다.

- `LOAN_BASE_RATE`: 일반 대출 기준금리
- `DEPOSIT_BASE_RATE`: 향후 예금 기준금리
- `OVERNIGHT_RATE`: 향후 단기 자금 기준금리
- `INSTITUTION_FUNDING_RATE`: 향후 기관 조달비용 기준
- `PENALTY_BASE_RATE`: 독립적인 연체 기준금리가 필요한 경우

반대로 다음 비율은 금융금리 원장에 넣으면 안 됩니다.

- 주식 거래 수수료율
- 거래세율
- LP 호가 스프레드
- 자동참여자 주문 확률
- 포트폴리오 목표 비중
- 대출상품별 가산금리·상한·하한

이 값들은 연 단위 금융금리가 아니며 각 도메인의 정책으로 유지해야 합니다.

금리는 `bps`를 권위값으로 두는 것이 안전합니다.

```text
525 bps = 연 5.25%
```

이렇게 하면 `5.25`, `0.0525`, `5.25%` 혼동을 없앨 수 있습니다.

정책 상태는 다음이면 충분합니다.

```text
DRAFT → SCHEDULED → ACTIVE → RETIRED
                    ↘ CANCELLED(적용 전만)
```

운영 규칙은 다음과 같습니다.

- `rate_code`는 참조가 시작된 뒤 변경 금지
- 과거 날짜 금리 수정 금지
- 적용은 기본적으로 다음 시뮬레이션 영업일
- 동일 금리 정의·동일 적용일에 버전 하나만 허용
- 적용된 금리 버전 수정·삭제 금지
- 수정은 새 버전 생성
- 필요한 기준금리 누락 시 해당 기능의 신규 견적·지급만 중단
- 기존 변동금리 계약은 마지막 적용금리를 유지하면서 운영 경고 발생
- 한 금리 버전 활성화 실패가 다른 금리와 소비 기능을 전부 롤백시키지 않도록 정의별 트랜잭션 격리
- 관리자 화면에서 참조 중인 상품·정책·계약 수를 확인한 뒤 비활성화
- 대출 상품 편집 화면에서는 공통 금리를 직접 수정하지 않고 활성 금리를 선택만 함

`stock-back-service`가 공통 금융금리 정의·버전·관리자 API의 소유자가 되고, `stock-batch-service`는 예약 버전 활성화와 시뮬레이션 날짜별 적용을 담당해야 합니다. 다른 stock 기능은 동일 원장을 직접 임의 해석하지 말고 공통 조회·계산 서비스를 사용해야 합니다.

여기서 “공통”은 우선 `stock-back-service`와 `stock-batch-service`가 공유하는 `STOCK_SERVICE` 금융 도메인 범위입니다. 향후 ZeroQ·Muse·Semo처럼 다른 서비스까지 같은 금리가 필요해지면 해당 서비스가 `STOCK_SERVICE` DB를 직접 조회하게 만들지 말고, 별도 금융정책 소유 서비스나 API·이벤트 계약으로 승격해야 합니다.

### 2.2 고정금리

고정금리는 제안이 생성될 때 다음과 같이 확정합니다.

```text
계약 고정금리
= clamp(
    제안 시점 기준금리 + 상품 스프레드,
    상품 최저금리,
    상품 최고금리
  )
```

계약이 체결된 이후 기준금리가 바뀌어도 고정금리 계약은 변경되지 않습니다.

반드시 계약에 다음을 스냅샷으로 저장해야 합니다.

- 공통 금융금리 정의 ID·코드
- 공통 금융금리 버전 ID
- 기준금리 `bps`
- 상품 스프레드
- 최저·최고금리
- 최종 적용금리
- 견적 기준일
- 견적 만료일

### 2.3 변동금리

변동금리는 계약마다 다음 값을 고정합니다.

- 공통 금융금리 정의 ID·코드
- 계약 스프레드
- 최저금리
- 최고금리
- 금리 재조정 주기
- 다음 재조정일

재조정일의 금리는 다음입니다.

```text
새 적용금리
= clamp(
    재조정일의 유효 기준금리 + 계약 스프레드,
    계약 최저금리,
    계약 최고금리
  )
```

중요한 규칙:

- 관리자가 기준금리를 바꿨다고 즉시 모든 계약금리를 변경하지 않음
- 각 계약의 `next_rate_reset_date`에만 반영
- 지난 금리 구간은 변경 금지
- 각 금리 구간에 사용한 `financial_rate_version_id`와 계산값을 `stock_user_loan_rate_period`에 보관
- 새 금리와 다음 상환 예상액을 사용자에게 표시
- 금리상승 시나리오를 신청 전에 표시
- 관리자는 기준금리 변경 전 영향을 받는 계약 수와 예상 이자 증가액을 확인

### 2.4 이자 계산 기준

현재 시뮬레이션은 실제 43,200초마다 하루가 지나며 장은 06:00~18:00입니다.

[application.yml](../../src/main/resources/application.yml:69)

[SimulationClockSnapshots.java](../../../web-common-core/src/main/java/web/common/core/simulation/SimulationClockSnapshots.java:41)

경제 날짜는 반드시 시뮬레이션 날짜를 사용해야 합니다.

- 계약일
- 이자 시작일
- 만기일
- 납부 예정일
- 금리 재조정일
- 연체일수
- 상품 신청 기간
- 제안 만료일

시스템 감사용 `created_at`만 실제 서버 시간을 사용할 수 있습니다.

초기 이자 기준은 `ACT/365`, 일 단리 방식이 가장 단순하고 검증하기 좋습니다.

```text
일 이자
= 당일 적용 원금
× 연이율
÷ 365
```

시뮬레이션 하루가 현재 실제 12시간으로 가속되더라도 이자를 실시간 배율만큼 확대하면 안 됩니다. 시뮬레이션 날짜 하루를 금융 날짜 하루로 취급해야 합니다.

금액 정밀도는 다음을 권장합니다.

- 계좌 실제 현금: `DECIMAL(19,2)`
- 미지급 발생이자: `DECIMAL(19,8)`
- 이자 계산 중간값: Java `BigDecimal`
- 현금 납부 시: `HALF_UP` 2자리
- 반올림 잔액은 이자 원장에 유지하고 최종 상환 시 정리

복리와 미납이자 원금 편입은 V1에서 제외해야 합니다. 연체이자는 별도 이자부채로 누적해야 합니다.

## 3. 상품 커스텀과 발행 모델

자유로운 JSON이나 수식 스크립트를 관리자가 입력하게 하면 검증·마이그레이션·테스트가 불가능해집니다. 상품은 정형화된 필드로 커스텀해야 합니다.

### 상품 기본 정보

- 상품 코드
- 상품명
- 설명
- 공개 여부
- 상품 버전
- 상태
- 신청 시작·종료일
- 승인 방식: `AUTO`, `MANUAL`, `HYBRID`

### 신청 자격

- 허용 참여자 유형
- 최소 계좌 유지일
- 최소 장마감 스냅샷 수
- 최소 검증 순자산
- 순자산 대비 최대 총부채 비율
- 허용 활성 대출 수
- 동일 상품 중복대출 여부
- 상호 배타 상품 그룹
- 연체·부도 이력 제한

초기 범위는 `MANUAL_PARTICIPANT`만 허용하는 것이 맞습니다.

자동참여자·기관·LP·인수기관은 이미 별도 역할과 자금 원장을 가지므로 일반 사용자 대출과 섞으면 안 됩니다.

### 금액과 발행 한도

- 최소 신청금액
- 최대 신청금액
- 신청 단위
- 계좌별 총대출 한도
- 상품 전체 발행 한도
- 일일 지급 한도
- 은행 전체 미상환 원금 한도
- 수동 승인 최대금액
- 제안 유효기간

신청만으로 은행 자금을 예약하지 않습니다.

```text
신청 → 자금 예약 없음
승인 제안 → 승인금액만 은행 자금 예약
제안 만료·거절·취소 → 예약 해제
계약 지급 → 예약금이 실제 지급금으로 전환
```

### 금리 조건

상품 버전은 공통 금융금리를 직접 소유하지 않고 참조해야 합니다.

- `rate_type`: `FIXED`, `FLOATING`
- `benchmark_financial_rate_id`
- `spread_bps`
- `floor_rate_bps`
- `cap_rate_bps`
- `reset_interval_days`
- `overdue_spread_bps`
- `overdue_cap_rate_bps`

상품별 가산금리·최저금리·최고금리·재조정 주기는 상품 버전에 남기고, 공통 기준금리값은 `stock_financial_rate_version`에서 가져옵니다.

공개된 상품 버전은 참조하는 금리 정의를 변경할 수 없습니다. 다른 기준금리로 전환하려면 새 상품 버전을 발행해야 합니다.

### 기간과 상환 방식

상품이 선택할 수 있는 필드:

- 최소·최대 대출기간
- 선택 기간 단위
- 상환 주기
- 거치기간
- 만기일시상환
- 원금균등상환
- 원리금균등상환
- 중도상환 허용 여부
- 최소 중도상환 금액
- 부분상환 허용 여부

권장 도입 순서는 다음입니다.

1. 만기일시상환
2. 원금균등상환
3. 원리금균등상환

변동금리 원리금균등상환은 금리 변경 때 미래 스케줄을 재산정해야 하므로 마지막에 도입하는 것이 안전합니다.

### 상품 상태

```text
DRAFT → SCHEDULED → OPEN → PAUSED → CLOSED → RETIRED
```

규칙:

- `DRAFT`만 직접 수정 가능
- 공개 후 변경은 새 상품 버전
- 상품 일시중지는 신규 신청만 중지
- 기존 계약의 이자·상환은 계속
- 이미 자금이 예약된 승인 제안은 원칙적으로 만료일까지 보장
- 은행 비상중지라면 지급을 보류하되 이유와 재개 정책을 명시
- 상품 종료가 기존 계약 종료를 의미해서는 안 됨

상품과 발행은 분리해야 합니다.

```text
상품: 경제 조건의 템플릿
발행: 기간·공급금액·신청한도를 가진 실제 판매 단위
```

같은 상품도 서로 다른 기간과 발행 한도로 여러 번 발행할 수 있어야 합니다.

## 4. 신청·승인·계약 흐름

### 신청 상태

```text
SUBMITTED
→ UNDER_REVIEW
→ APPROVED
→ OFFERED
→ ACCEPTED
→ PENDING_DISBURSEMENT
→ DISBURSED
```

종료 상태:

```text
REJECTED / CANCELLED / EXPIRED
```

신청 시 다음 평가값을 스냅샷으로 보관해야 합니다.

- 사용한 포트폴리오 스냅샷 날짜
- 스냅샷 데이터 품질
- 총자산
- 기존 총부채
- 순자산
- 기존 미상환 원금
- 계산된 최대 가능금액
- 신청금액
- 승인금액
- 결정 규칙 버전

신용한도는 장중 순간 현재가보다 가장 최근의 검증된 전체 장마감 순자산을 기준으로 해야 합니다. 장중 가격을 순간적으로 올려 대출한도를 확대하는 조작을 줄이기 위해서입니다.

기본 한도식은 다음 구조가 적합합니다.

```text
승인 가능금액
= min(
    상품 최대금액,
    검증 순자산 × 허용 부채비율 - 기존 총부채,
    계좌별 총대출 잔여한도,
    발행 잔여한도,
    은행 가용대출재원
  )
```

검증된 스냅샷이 없는 신규 사용자는 기본적으로 거절하는 편이 안전합니다. 신규 사용자용 소액 상품이 필요하면 순자산 기반 상품과 분리된 `STARTER` 상품으로 명시해야 합니다.

### 승인 제안

승인 제안에는 다음을 고정합니다.

- 승인금액
- 승인기간
- 적용 상품 버전
- 고정/변동금리
- 공통 금융금리 정의·버전
- 초기 적용금리
- 스프레드·상하한
- 첫 금리 재조정일
- 상환 스케줄 미리보기
- 예상 총이자
- 견적 만료일
- 은행 예약금액
- 약관·설명 버전
- 견적 해시

수락할 때 경제 조건을 다시 생성하면 안 됩니다. 승인된 제안의 스냅샷을 그대로 계약으로 전환해야 합니다.

다만 다음 강제 조건은 다시 확인합니다.

- 사용자 계좌가 여전히 활성 상태
- 연체·부도 상태가 아님
- 제안이 만료되지 않음
- 은행 예약자금이 유지됨
- 이미 동일 제안을 수락하지 않음

## 5. 대출 실행과 상환

### 대출 실행

대출 실행 트랜잭션에서 함께 처리해야 합니다.

1. 시뮬레이션 영업일과 장마감 상태 확인
2. 계좌 row lock
3. 은행 상태 row lock
4. 제안·발행·계약 row 검증
5. 은행 현금 감소
6. 사용자 현금 증가
7. 대출 원금 잔액 생성
8. 은행 대출채권 생성
9. 사용자 현금흐름 `LOAN_DISBURSEMENT` 기록
10. 대출 원장 `DISBURSEMENT` 기록
11. 승인 예약금 해제
12. 멱등 키 완료 기록

대출금은 현금이므로 지급 이후 특정 주식 주문과 정확히 연결하면 안 됩니다. 현재 주문의 `funding_budget_type`에 `LOAN`을 추가하는 것도 권하지 않습니다. 기존 자금과 대출금은 지급 후 혼합되므로 “이 주문은 대출금으로 샀다”는 정확한 회계가 아닙니다.

대신 관리자 지표에서 다음을 봐야 합니다.

- 당일 대출 지급액
- 일반 사용자 현금 증가액
- 지급 이후 전체 매수대금 변화
- 대출자·비대출자 거래회전율 차이
- 대출 확대 전후 가격충격

### 자발적 상환

상환 순서는 명시적으로 고정해야 합니다.

```text
연체이자
→ 정상 발생이자
→ 연체 원금
→ 정상 원금
```

V1에서는 별도 수수료를 두지 않는 것이 좋습니다. 중도상환수수료를 나중에 추가한다면 별도 수수료부채·수익·현금흐름을 구현해야 합니다.

상환 시:

- `cash_balance`만 사용
- 예약매수 현금 사용 금지
- 주식 보유 강제매도 금지
- 사용자의 미체결 주문 자동 취소 금지
- 전액이 부족하면 요청 자체를 거절하거나 사용자가 명시적으로 부분상환을 선택
- 원금과 이자 현금흐름을 별도 행으로 기록
- 원장 행 수정·삭제 없이 보정은 반대 방향 보정 이벤트로 처리

### 자동 납부

납부일 장후 자동 납부는 가용 현금만 사용합니다.

- 가용 현금이 충분하면 전액 납부
- 부족하면 가능한 금액만 납부
- 남은 금액은 연체 상태 전환
- 예약현금과 보유주식은 건드리지 않음
- 배당금으로 납부할 수 있게 기업 현금행동 이후 실행

## 6. 연체와 부도

권장 상태:

```text
ACTIVE
→ PAST_DUE
→ DEFAULTED
→ CLOSED
```

세부적으로 계약 전체 상태와 상환 회차 상태는 분리해야 합니다.

연체 시 다음을 제한합니다.

- 신규 대출 신청
- 신규 매수 주문
- 매수 주문 수량·가격 상향 정정
- 유상증자 청약
- 계좌 탈퇴·폐쇄
- 관리자 일반 출금

허용해야 하는 동작:

- 매도 주문
- 기존 주문 취소
- 매수 주문 축소
- 대출 상환
- 계좌 조회
- 계좌 재연결
- 현금 입금

현재 매수 주문은 세션 펜스 후 계좌를 잠그고 현금을 예약합니다.

[TradingService.java](../../src/main/java/stock/back/service/trading/biz/TradingService.java:46)

매수 정정도 예약현금을 추가할 수 있으므로 동일 제한이 필요합니다.

[TradingReservationService.java](../../src/main/java/stock/back/service/trading/biz/TradingReservationService.java:56)

유상증자 청약 역시 계좌 현금을 직접 출금합니다.

[CorporateActionSubscriptionService.java](../../src/main/java/stock/back/service/market/biz/CorporateActionSubscriptionService.java:46)

계좌 탈퇴도 현재는 미체결 주문 취소 후 즉시 분리합니다.

[AccountService.java](../../src/main/java/stock/back/service/trading/biz/AccountService.java:97)

미상환 부채가 있으면 탈퇴·폐쇄·개인정보 제거를 차단해야 합니다. 그렇지 않으면 부채가 남은 계좌를 분리하고 새 계좌를 만들어 우회할 수 있습니다.

초기 버전에서는 다음을 제외하는 것이 안전합니다.

- 담보대출
- 주식담보비율
- 반대매매
- 강제청산
- 채무 탕감
- 대출채권 매각
- 이자 원금 편입

특히 강제매도는 작은 시장에서 연체가 가격하락을 만들고, 가격하락이 추가 연체와 매도를 만드는 연쇄 하락 엔진이 될 수 있습니다.

## 7. 필요한 DB 구조

권장 테이블은 다음과 같습니다.

### 은행

- `stock_loan_bank_state`
  - 은행 상태, 현금, 승인예약금, 버전

- `stock_loan_bank_cash_flow`
  - 출자, 대출 지급, 원금 회수, 이자 회수, 관리자 조정 원장

- `stock_loan_bank_daily_snapshot`
  - 현금, 예약금, 원금채권, 이자채권, 누적이자수익, 연체채권

### 공통 금융금리

- `stock_financial_rate`
  - 대출·예금·단기자금 등 여러 금융 기능이 참조하는 금리 정의

- `stock_financial_rate_version`
  - 금리 정의별 실제 금리값·적용일·상태의 불변 버전

### 대출 상품·발행

- `stock_loan_product`
  - 상품 식별자

- `stock_loan_product_version`
  - 상품 경제조건의 불변 버전

- `stock_loan_offering`
  - 실제 신청 기간과 발행 한도

### 신청·제안

- `stock_loan_application`
  - 신청과 심사 스냅샷

- `stock_loan_offer`
  - 승인금액·금리·만료일·은행 예약금

### 계약·상환

- `stock_user_loan`
  - 계약과 현재 원금·이자·연체 상태

- `stock_user_loan_rate_period`
  - 고정 및 변동금리 적용 구간

- `stock_user_loan_repayment_schedule`
  - 납부 회차와 예정·납부 금액

- `stock_user_loan_ledger`
  - 모든 경제 이벤트와 잔액 변화를 기록하는 권위 원장

- `stock_loan_borrower_state`
  - 계좌별 총부채·연체·주문 제한 상태

### 장마감·배치

- `stock_close_loan_snapshot`
  - 장마감 시 계좌별 원금·이자부채

- `stock_user_loan_daily_processing`
  - 대출·날짜·처리유형별 멱등 처리 상태

핵심 유일 조건:

- 공통 금융금리 `rate_code` 유일
- `financial_rate_id + version_no` 유일
- 동일 `financial_rate_id + effective_business_date`에는 `SCHEDULED/ACTIVE` 버전 하나만 허용
- 적용 전 버전을 취소하면 해당 적용일 슬롯을 해제해 교체 버전을 예약할 수 있어야 함
- 상품 코드 유일
- 상품별 버전 유일
- 사용자 신청 요청키 유일
- 제안 수락키 유일
- 대출 계약 코드 유일
- 대출 원장 멱등 키 유일
- `close_cycle_id + account_id` 대출 스냅샷 유일
- `loan_id + business_date + processing_type` 일일 처리 유일

`stock_loan_product_version`은 `benchmark_financial_rate_id`를 참조하고, `stock_loan_offer`, `stock_user_loan`, `stock_user_loan_rate_period`는 계산에 사용한 `financial_rate_version_id`와 당시 기준금리·스프레드·최종 적용금리를 함께 보관해야 합니다. 참조 ID만 저장하면 과거 계산 재현과 장애 시 대사가 불가능합니다.

모든 금액·잔액은 음수 방지 CHECK가 필요하지만 `net_asset`만은 음수를 허용해야 합니다.

## 8. 장마감 처리 순서

현재 장후 흐름은 `LEDGER_FROZEN → PORTFOLIO_SETTLED → CORPORATE_CASH_APPLIED → OVERNIGHT_CASH_APPLIED` 순서입니다.

[PostClosePhase.java](../../../stock-batch-service/src/main/java/stock/batch/service/marketclose/model/PostClosePhase.java:3)

[PostCloseCoordinatorScheduler.java](../../../stock-batch-service/src/main/java/stock/batch/service/scheduler/PostCloseCoordinatorScheduler.java:146)

대출 적용 후 권장 순서는 다음입니다.

```text
LEDGER_FROZEN
→ LOAN_ACCRUAL_APPLIED
→ PORTFOLIO_SETTLED
→ CORPORATE_CASH_APPLIED
→ LOAN_COLLECTION_APPLIED
→ OVERNIGHT_CASH_APPLIED
→ REPORTS_AGGREGATED
→ PREOPEN_SECURITY_TRANSFORMS_APPLIED
→ MARKET_DATA_PREPARED
→ FINANCIAL_RATE_PREPARED
→ LOAN_PREOPEN_PREPARED
→ AUTO_MARKET_PREPARED
→ READY_TO_OPEN
```

각 단계 책임:

- `LOAN_ACCRUAL_APPLIED`
  - 당일 원금 기준 이자 발생
  - 납부 예정금 확정
  - 만기·연체 전환
  - 계좌별 대출 마감 스냅샷 생성

- `PORTFOLIO_SETTLED`
  - 대출 마감 스냅샷을 읽어 순자산·수익률·랭킹 계산

- `CORPORATE_CASH_APPLIED`
  - 배당 등 기존 장후 현금행동

- `LOAN_COLLECTION_APPLIED`
  - 배당을 포함한 가용 현금으로 자동 납부
  - 부분납부·연체 잔액 반영

- `FINANCIAL_RATE_PREPARED`
  - 적용일이 도래한 공통 금융금리 버전을 정의별 독립 트랜잭션으로 활성화
  - 금리 정의별 현재 버전과 예약 버전 충돌 검사
  - 대출·예금·기관 등 다음 장에서 필요한 필수 금리 코드 준비상태 검증
  - 활성 금리 버전 집합과 적용 시뮬레이션 날짜를 감사 원장에 고정

- `LOAN_PREOPEN_PREPARED`
  - 활성 공통 금융금리를 참조해 대출 상품·발행 정책 활성화
  - 변동금리 계약 재조정과 금리 구간 원장 생성
  - 만료 제안 해제
  - 장후 접수된 지급·상환 요청 처리
  - 대출자 주문 제한 상태 확정
  - 다음 장 대출 준비상태 검증

신청과 견적은 장중·장후 모두 가능하지만, 현금을 움직이는 지급·상환은 다음 규칙이 안전합니다.

| 요청 시점 | 처리 |
|---|---|
| PRE_OPEN/REGULAR | 조건 충족 시 즉시 |
| 장마감 진행 중 | 충돌 응답 또는 다음 개장 예약 |
| AFTER_CLOSE | 요청 원장만 생성하고 다음 PRE_OPEN 처리 |
| 은행 신규대출 중지 | 신청·지급 중단, 이자·상환 계속 |

기존 `MarketLedgerFreezeGuard`는 장부 동결 완료 뒤 다시 현금 변경을 허용하기 때문에 대출에는 더 엄격한 전용 mutation guard가 필요합니다.

[MarketLedgerFreezeGuard.java](../../src/main/java/stock/back/service/market/biz/MarketLedgerFreezeGuard.java:49)

## 9. 동시성과 멱등성

대출 API는 적어도 다음 요청에 `clientRequestId`가 필요합니다.

- 신청
- 신청 취소
- 제안 수락
- 대출 지급
- 자발적 상환
- 관리자 은행자금 조정
- 관리자 승인·거절
- 정책 예약

현금이 움직이는 대출 트랜잭션의 잠금 순서는 고정해야 합니다.

```text
시장 영업일/대출 mutation fence
→ 사용자 stock_account
→ stock_loan_bank_state
→ offering
→ application/offer
→ user_loan
→ ledger insert
```

배치에서는 전체 대출을 한 트랜잭션에 잠그면 안 됩니다.

- 대출 ID keyset pagination
- 제한된 chunk
- 정확한 PK row lock
- 대출별 독립 트랜잭션
- 실패 대출 격리
- 처리 커서·멱등 키 저장
- 재시작 시 완료 대출 skip

주문 체결 경로에는 대출 테이블 조인이나 부채 집계를 넣으면 안 됩니다. 주문 접수 시에는 `stock_loan_borrower_state`의 동결된 계좌별 상태만 단건 조회해야 합니다.

## 10. 사용자·관리자 API

기존 `ResponseDataDTO` 계약을 그대로 따라야 합니다.

사용자 API 권장안:

```text
GET  /api/stock/v1/loan-products
POST /api/stock/v1/loan-quotes
POST /api/stock/v1/loan-applications
GET  /api/stock/v1/loan-applications
POST /api/stock/v1/loan-applications/{id}/cancel
POST /api/stock/v1/loan-offers/{id}/accept
GET  /api/stock/v1/loans
GET  /api/stock/v1/loans/{loanId}
GET  /api/stock/v1/loans/{loanId}/schedule
GET  /api/stock/v1/loans/{loanId}/ledger
POST /api/stock/v1/loans/{loanId}/repayments
```

관리자 API 권장안:

```text
GET/POST /api/stock/v1/admin/financial-rates
GET      /api/stock/v1/admin/financial-rates/{rateId}
POST     /api/stock/v1/admin/financial-rates/{rateId}/versions
POST     /api/stock/v1/admin/financial-rate-versions/{versionId}/schedule
POST     /api/stock/v1/admin/financial-rate-versions/{versionId}/cancel
GET      /api/stock/v1/admin/financial-rates/{rateId}/dependencies
POST     /api/stock/v1/admin/financial-rates/{rateId}/impact-preview
GET/PUT  /api/stock/v1/admin/loan-bank
POST     /api/stock/v1/admin/loan-bank/cash-adjustments
GET/POST /api/stock/v1/admin/loan-products
PUT      /api/stock/v1/admin/loan-products/{id}/draft
POST     /api/stock/v1/admin/loan-products/{id}/publish
GET/POST /api/stock/v1/admin/loan-offerings
GET      /api/stock/v1/admin/loan-applications
POST     /api/stock/v1/admin/loan-applications/{id}/approve
POST     /api/stock/v1/admin/loan-applications/{id}/reject
GET      /api/stock/v1/admin/loans
GET      /api/stock/v1/admin/loan-reconciliations
```

공통 금융금리 API는 대출 관리자 화면에 종속시키지 않고 독립된 관리자 리소스로 제공해야 합니다. 대출상품 API는 `benchmarkFinancialRateId`를 받아 유효한 금리 정의를 참조하고, 공통 금리값 자체를 수정하지 않습니다.

대출 원장은 전체 리스트를 매번 반환하지 말고 `cursor + limit` 방식으로 조회해야 합니다.

## 11. 화면 구성

사용자 대출 화면:

- 대출 가능금액
- 현재 총부채
- 고정/변동금리 구분
- 기준금리·스프레드·최종금리
- 금리 상하한
- 다음 금리 재조정일
- 오늘 발생 예상이자
- 예상 총이자
- 다음 납부일·납부액
- 원금·정상이자·연체이자
- 중도상환 입력
- 상환 스케줄
- 대출 원장
- 금리 상승 시나리오
- 연체 시 제한사항

관리자 화면:

- 독립된 공통 금융금리 관리 메뉴
- 금리 코드·이름·분류·연환산 기준
- 현재 활성 버전과 다음 예약 버전
- 금리별 전체 버전·적용 이력
- 금리를 참조하는 대출상품·향후 예금상품·기관 정책
- 금리 비활성화 전 의존 기능 점검
- 은행 현금·예약금·가용대출재원
- 원금·이자 채권
- 오늘 지급·상환·이자 발생
- 연체·부도 계약 수
- 대출상품이 참조하는 공통 기준금리와 예약 정책
- 상품 버전 비교
- 발행 한도 사용률
- 승인 제안 예약금
- 기준금리 변경 영향 미리보기
- 기준금리 `+1%p`, `+5%p`, `+10%p` 스트레스 결과
- 최대 발행 시 시장 현금 증가량
- 대출 원장 대사 결과
- 배치 지연·실패 계약

공통 금융금리 편집은 대출상품 편집 패널 안의 인라인 입력으로 제공하면 안 됩니다. 대출상품에서는 사용할 금리 정의를 선택하고, 공통 금융금리 메뉴에서만 새 버전과 적용일을 관리해야 합니다.

프론트의 포트폴리오 대표값은 다음처럼 바꿔야 합니다.

```text
순자산
총자산
총부채
미상환 원금
발생이자
투자손익
금융비용
순손익
```

현재 `ProfitSummaryResponse.totalProfit`은 주식 실현·평가손익만 합산하므로 대출 도입 후에는 의미를 명확히 분리해야 합니다.

- `tradingProfit`
- `financingCostAccrued`
- `portfolioTotalProfit`
- `netProfitAfterFinancing`

## 12. 구현 순서

### 0단계: 계약 문서 확정

먼저 다음을 문서로 고정합니다.

- 공통 금융금리의 소유 서비스와 참조 범위
- 금리 코드·분류·연환산 기준
- 금리 단위
- 일수 계산
- 이자 발생일
- 첫 이자 시작일
- 상환 우선순위
- 부분납부
- 연체 전환일
- 금리 재조정 규칙
- 상품·발행·제안 상태 전이
- 현금·부채·은행 채권 회계식

### 1단계: 대출 없는 상태에서 회계 기반 수정

- `net_contribution_delta` 추가
- 기존 현금흐름 backfill
- 기존 이유별 CASE 제거
- 포트폴리오에 부채·순자산 컬럼 추가
- 기존 데이터는 부채 0, `net_asset=total_asset`으로 backfill
- 랭킹을 순자산 기준으로 변경
- 프론트에 총자산·순자산 의미 분리

이 단계가 먼저 녹색이어야 합니다.

### 2단계: 공통 금융금리·은행·대출상품 DDL

- `stock_financial_rate`
- `stock_financial_rate_version`
- 은행 원장
- 상품·상품 버전
- 상품 버전의 `benchmark_financial_rate_id` 참조
- 제안·계약·금리 구간의 실제 금리 버전 스냅샷
- 발행 테이블
- 신청·제안·계약·원장 테이블
- schema readiness
- canonical MySQL DDL
- batch H2 DDL
- 두 초기화 스크립트

전체 초기화에서는 공통 금융금리·은행·상품·계약을 모두 제거하고 필수 기본 금리 정의를 다시 시드합니다. 참여자 유지 초기화에서는 공통 금융금리 정의·버전과 상품 정책을 보존할 수 있지만 신청·제안·계약·은행 런타임 잔액은 반드시 초기화해야 합니다.

현재 초기화 스크립트는 계좌 현금과 모든 거래 원장을 초기화하므로 대출 계약만 남기면 심각한 불일치가 발생합니다.

[stock_clear_runtime_history_keep_participants.sql](../../src/main/resources/db/maintenance/stock_clear_runtime_history_keep_participants.sql:17)

### 3단계: 공통 금융금리와 관리자 은행·상품

- 공통 금융금리 정의
- 금리 버전·적용일 예약
- 참조 상품·정책 의존성 조회
- 변경 영향 미리보기
- 은행 초기자본
- 신규대출 중지
- 상품 초안·발행
- 감사 이력

### 4단계: 고정금리 대출

- 견적
- 신청
- 승인 제안
- 은행자금 예약
- 수락
- 지급
- 만기일시상환
- 자발적 원금상환

### 5단계: 이자·장마감·포트폴리오

- 일일 이자 발생
- 대출 마감 스냅샷
- 순자산 정산
- 랭킹
- 자동 납부
- 배치 재시작

### 6단계: 변동금리

- 공통 금융금리 버전 활성화
- 계약별 금리 구간 원장
- 약정 재조정일의 금리 재계산
- 예상 상환액 변경
- 관리자 공통 금리변경 영향 분석
- 필수 공통 금리 누락 fail-closed

### 7단계: 연체·부도

- 부분납부
- 연체이자
- 주문·청약·탈퇴 제한
- 관리자 대사·복구
- 부도 전환

### 8단계: 추가 상환 방식과 UI

- 원금균등
- 원리금균등
- 미래 스케줄 재산정
- 사용자·관리자 전체 화면
- 보고서·시장 영향 지표

## 13. 필수 검증

### 회계 불변식

- 지급 직후 사용자 순자산은 변하지 않음
- 지급 직후 투자원금은 변하지 않음
- 일 이자만큼 사용자 순자산이 감소
- 원리금 상환 자체로 순자산이 다시 감소하지 않음
- 은행 지급액과 사용자 입금액 일치
- 은행 원금채권 합계와 사용자 미상환원금 합계 일치
- 이자채권과 사용자 이자부채 합계 일치
- 승인예약금이 은행 현금을 초과하지 않음

### 공통 금융금리 불변식

- 하나의 `rate_code`는 하나의 금리 정의만 가짐
- 금리 정의별 버전 번호와 적용일이 중복되지 않음
- 적용된 버전은 수정·삭제되지 않음
- 상품 버전은 공통 금리 정의를 참조하고 계약은 실제 적용 버전을 스냅샷함
- 기준금리 변경으로 기존 고정금리 계약의 적용금리가 바뀌지 않음
- 변동금리 계약은 약정된 재조정일 전에는 새 기준금리를 반영하지 않음
- 한 금리 활성화 실패가 다른 금리 정의와 소비 기능을 롤백시키지 않음
- 수수료율·세율·LP 스프레드·행동확률이 공통 금융금리 원장에 혼입되지 않음

### 동시성

- 같은 제안 동시 수락 시 계약 하나
- 은행 잔액보다 많은 두 계약 동시 수락 방지
- 자발적 상환과 자동 납부 동시 실행 시 중복 상환 방지
- 상환과 매수 주문 동시 실행 시 현금 음수 방지
- 대출 지급과 계좌 탈퇴 동시 실행 방지
- 제안 만료와 수락 동시 실행 결과 단일화
- 공통 금융금리 정의별 활성화 중복 방지
- 장마감 동결과 지급 경합 방지

### 배치 재시작

- 공통 금융금리 활성화 중 재시작해도 활성 버전 중복 없음
- 이자 발생 중 재시작해도 중복 이자 없음
- 일부 계약만 납부 후 재시작해도 중복 납부 없음
- 금리 재조정 중 재시작해도 금리 구간 중복 없음
- 장후 phase 실패 후 해당 phase부터 복구
- 건별 실패가 전체 대출 처리를 막지 않음

### 시뮬레이션

- 공통 기준금리 인상·인하와 적용일 경계
- 같은 공통 금리를 참조하는 여러 기능의 적용값 일치
- 대규모 발행
- 다수 사용자 동시 대출
- 주가 급락
- 배당 후 자동 상환
- 현금 부족 연체
- 변동금리 상한·하한
- 만기일 전액·부분상환
- 순자산 음수
- 연체자의 매도·취소 허용, 매수 차단

### 최종 승인 게이트

- back 단위·통합 테스트
- batch EOD·재시작 테스트
- 실제 MySQL DDL 실행
- MySQL 동시성 테스트
- schema readiness
- H2 계약 테스트
- front lint·build·계약 검증
- 실제 시뮬레이션 날짜 최소 여러 장 실행
- DB lock wait·deadlock·배치 처리시간 확인
- 대출 전후 거래대금·가격충격 비교

## 최종 권장 초기 범위

첫 운영 범위는 다음이 가장 적절합니다.

- 일반 수동 사용자만 신청
- 은행은 별도 유한자금 원장
- 관리자 공통 금융금리 정의·불변 버전 관리
- 대출상품은 공통 기준금리를 참조하고 계약은 적용 버전과 금리를 스냅샷
- 일반 신용대출 상품 커스텀
- 고정금리와 변동금리
- 만기일시상환 우선
- 부분·중도상환
- 일 단리, ACT/365
- 이자 발생과 현금 회수 분리
- 연체 시 매수·청약·탈퇴 차단
- 매도·취소·상환 허용
- 담보·반대매매·채무탕감 제외
- 포트폴리오와 랭킹은 순자산 기준

현재 작업 트리에는 기관·LP·인수기관 관련 미완료 변경이 `stock_all.sql`, schema readiness, H2 DDL, 프론트 타입과 겹쳐 있습니다. 따라서 대출 작업은 해당 변경을 먼저 정리한 뒤 별도 단계·별도 커밋으로 시작해야 충돌과 잘못된 DDL 병합을 줄일 수 있습니다. 이번에는 읽기 전용 설계 검토였으므로 테스트는 실행하지 않았습니다.

<oai-mem-citation>
<citation_entries>
MEMORY.md:101-107|note=[read-only stock audit scope and canonical DDL conventions used for the loan-bank plan]
</citation_entries>
<rollout_ids>
019fa0cc-d6ed-73a0-ac86-60dc772331ac
</rollout_ids>
</oai-mem-citation>
