# KOSPI 1/100 시장·자동참여자 V4 전면 재구성 계획

<!-- Updated: 2026-07-31 -->

## 1. 문서 지위

이 문서는 KOSPI 보통주 시장을 1/100로 축소한 stock 시뮬레이션과
자동참여자 V4 행동 모델을 구현하기 위한 단일 실행 기준이다.

- 상태: `IN_PROGRESS`
- 외부 기준일: `2026-07-30` KRX 정규장 마감
- 내부 구조 기준일: 시뮬레이션 `2027-02-09`
- 내부 최신 완료장 기준일: 시뮬레이션 `2027-10-25`
- 코드 기준:
  - stock-back-service `a18e866`
  - stock-batch-service `7a05745`
  - stock-front-service `3f9483d`
- canonical MySQL DDL:
  `stock-back-service/src/main/resources/db/ddl/stock_all.sql`
- batch test DDL:
  `stock-batch-service/src/main/resources/db/ddl/stock_h2.sql`

이 문서는 다음 시점마다 반드시 갱신한다.

1. 단계 구현을 시작하기 직전
2. DDL 또는 API 계약을 확정한 직후
3. 테스트·마이그레이션·재생 검증 직후
4. 단계 통과 또는 롤백 판정 직후

코드나 DB가 이 문서와 다르면 코드와 실제 DB를 다시 측정하고 문서를 고친다.
문서만 맞고 실행 증거가 없으면 완료로 보지 않는다.

## 2. 요청사항을 구현 요구사항으로 변환

### 2.1 시장 규모

- KOSPI 보통주 833개의 정확히 1/100에 해당하는 시장 계약을 저장한다.
- 활성 성숙 종목은 7개가 아니라 8개로 만든다.
- DEMO008은 신규 상장 lifecycle을 거친다.
- 기존 DEMO001~007도 현재 발행주식수·가격·시가총액을 보존 대상으로
  간주하지 않는다. 총량과 종목별 목표 비중을 맞추기 위해 각 종목을
  명시적으로 rebase한다.
- 총 발행주식수, 시가총액, 유통주식, 현금, 역할별 재고가 서로 다른 배율로
  남지 않도록 하나의 시장 계약에서 파생한다.
- 거래량과 거래대금은 최근 20일 평균이 아니라 가장 최근 완료일 관찰값과
  외부 목표값을 분리해 사용한다.

### 2.2 참여자 규모

- 실행 자동참여자는 150계정을 유지한다.
- 대표 인원은 15,000명으로 저장한다.
- 계정당 대표 인원은 100명으로 파생한다.
- 대표 인원 100을 주문수량에 무조건 곱하지 않는다.
- 주문수량은 대표 집단의 AUM, 종목 목표 거래량, 현금, 보유수량,
  반대 호가 깊이, 일일 참여 한도로 제한한다.

### 2.3 자동참여자 V4

- V3를 신규 정책의 기준으로 계속 확장하지 않는다.
- 신규 자동참여자 행동 모델은 `V4`로 구현한다.
- 인간의 주의, 인식, 감정, 기억, 위험판단, 시간성향, 주문 실행 사고를
  프로필 클래스와 분리된 모듈로 둔다.
- 각 프로필은 자신에게 필요한 인간 행동 모듈만 조합한다.
- 하나의 공통 가중치 합산 공식으로 27개 프로필의 결정을 대체하지 않는다.
- 같은 seed, 거래일, 정책 버전, 이벤트 순번은 같은 결정을 재현해야 한다.
- 기존 V3 주문의 model-version 문자열과 과거 정책 JSON은 감사 조회용으로만
  읽을 수 있어야 한다.
- V3 정책·커널·프로필 실행 코드는 V4 전 경로가 연결된 뒤 삭제한다.
- cut-over 뒤 스케줄·결정·주문·재시도는 V4만 실행하며 V3 재활성화 경로를
  제공하지 않는다.

### 2.4 단계 변경

- 한 실험 거래일에는 상호 의존성을 설명할 수 있는 정책 묶음을 하나의
  revision으로 바꿀 수 있다. 변경 필드 전체와 이전값·새값을 감사자료로
  남긴다.
- 정책 묶음 때문에 반드시 함께 바뀌어야 하는 종속 원장은 한 트랜잭션에서
  원자적으로 변경한다.
- 기존 종목의 발행주식수와 가격도 각각 `totalIssuedShares`,
  `targetWeightedPrice` 단계의 종속값으로 변경한다. 기존값을 고정한 채
  부족분을 DEMO008이나 한 계정에 몰지 않는다.
- 거래량, 거래대금, 체결률은 직접 DB에 쓰는 설정값이 아니라 결과 지표다.
- worker, 주문 빈도, TTL, LP 공급량도 필요하면 묶음에 포함할 수 있지만,
  서로 다른 적용 경로와 배포 버전을 명시하고 합산 효과를 한 완료 장에서
  통합 검증한다.
- 각 단계는 현재값·목표값·절대 부족분·필요 배수를 함께 계산한다. 종목 수만
  맞거나 특정 합계 하나만 맞는 상태를 단계 완료로 판정하지 않는다.
- 발행주식수와 시가총액처럼 서로 다른 배율의 부족분은 기존 종목의
  발행·유통주식수와 가격까지 결정적으로 재배분해 동시에 맞춘다. 신규 종목
  하나나 시스템 계정 하나에 잔여 부족분을 몰지 않는다.
- 이 규칙은 목표 journal이나 관리자 화면의 표시값만 맞추는 의미가 아니다.
  단계 5~6 적용일에는 DEMO001~007의 canonical 종목 row, 가격 row,
  보유원장, 평균단가, 계좌현금과 역할별 운용한도를 실제로 함께 수정한다.
  기존 종목 row를 수정하지 않고 별도 목표 row만 맞춘 상태는 미완료다.
- 각 적용 전에는 종목별 `현재-목표-부족분` 행렬을 다시 계산한다. 적용 뒤
  기존 7종목 중간합계와 DEMO008 몫, 8종목 총계, 역할별 자본 수용력 중
  하나라도 어긋나면 전체 트랜잭션을 rollback하고 다음 숫자로 넘어가지
  않는다.
- 구조 변경 뒤 파생되는 계좌 AUM, LP 재고·주문한도, 기관 종목 비중,
  인수·보관 재고가 새 구조와 불일치하면 다음 단계와 개장을 차단한다.
- 기존 종목 수정은 목표 합계를 맞추기 위한 허용 가능한 우회가 아니라 필수
  작업이다. DEMO001~007 중 한 종목이라도 종목별 목표 발행·유통주식수,
  tick 정렬 가격, 시총 또는 보유합계와 다르면 DEMO008을 추가했더라도 구조
  단계는 완료가 아니다. 각 단계의 구현·테스트·격리 replay는 현재 부족분을
  다시 읽어 실제 기존 종목 row를 수정하고 적용 후 잔여 부족분 0을 증명해야
  한다.

### 2.5 수치 부족 해소 강제 계약

- 최종 합계만 맞추는 구현은 금지한다. DEMO001~007은 3.1 표의 종목별
  발행주식수·유통주식수·기준가격·시총·목표 거래량과 각각 정확히
  일치해야 한다.
- 기존 7종목의 고정 중간 합계는 발행주식 `505,128,588주`, 유통주식
  `366,289,285주`, 시총 `39,023,153,275,600원`, 목표 일일 거래량
  `3,237,364주`다. DEMO008 몫과 합쳐야만 8종목 총계가 된다.
- 각 구조 단계는 `현재값`, `목표값`, `부족분`, `적용량`, `적용 후 잔여
  부족분`을 종목별·역할별로 저장한다. 적용 후 잔여 부족분은 모두 0이어야
  하고, 합계용 가상 종목·가상 계정·미분류 잔여 row를 만들지 않는다.
- 주식수 부족분은 기존 보유자의 결정적 largest-remainder 배분과 명시된
  보관·인수·LP·기관·참여자 배정으로 해소한다. 가격·시총 부족분은
  tick-aligned 종목별 가격과 역할별 AUM/현금 계획으로 해소한다.
- 한 종목·한 역할의 목표 보유가치가 해당 역할의 목표 AUM 또는 매도 가능한
  주식수보다 크면 DRAFT 저장부터 차단한다. 적용 뒤 대사 실패는 같은
  트랜잭션 전체를 rollback하고 다음 수치 단계로 넘어가지 않는다.
- 기존 종목의 인수재고를 먼저 실제 체결로 분산해야 share rebase를 적용할
  수 있지만, 현재 거래량만 기준으로 공급 한도를 계산하면 그 분산 자체가
  불가능할 수 있다. 이 순환 의존성은 일반 DRAFT 시장 목표를 즉시 runtime
  기준으로 쓰는 방식으로 풀지 않는다. 관리자가 한 계약의 다음 checkpoint를
  예약할 때만 해당 종목 DRAFT 목표 거래량, source 계약 version, 현재
  발행·유통주식 snapshot과 필요 체결수량을 정책에 고정한다.
- 장전 활성화는 실제 batch 설정에서 일일 제출량, 단일 주문량, 일일 주문
  횟수와 전체 관찰창의 이론 제출 가능량을 다시 계산한다. 이론 제출 가능량이
  checkpoint 필요수량보다 작으면 정책을 활성화하지 않는다. 활성화 뒤
  batch는 일반 DRAFT를 다시 읽지 않고 ACTIVE 정책에 고정된 값만 사용한다.
  따라서 아직 적용되지 않은 전체 시장 목표가 다른 LP·기관·자동참여자
  주문량을 조기에 증폭하지 않는다.

## 3. 고정 시장 계약

| 항목 | 계약값 | 근거 |
|---|---:|---|
| `referenceMarket` | `KOSPI_COMMON` | KOSPI 보통주 |
| `referenceDate` | `2026-07-30` | KRX 정규장 마감 |
| `marketScaleRate` | `0.010000` | 전체시장 1/100 |
| `targetMatureSymbolCount` | `8` | 833/100=8.33의 가까운 정수 |
| `targetIssuedShares` | `577,289,815` | KOSPI 보통주 발행주식 1/100 |
| `targetMarketCapitalization` | `44,594,000,000,000원` | KOSPI 보통주 시총 1/100 |
| `targetDailyVolume` | `3,699,844주` | 기준일 전체 거래량 1/100 |
| `targetDailyTurnoverLower` | `256,330,000,000원` | 제공된 보통주 상위 5개 하한 |
| `targetDailyTurnoverUpper` | `383,210,000,000원` | 제공된 KOSPI 전체 상한 |
| `targetDailyVolumeRate` | 약 `0.6409%` | 목표 거래량/목표 발행주식 |
| `targetTurnoverCapRateLower` | 약 `0.5748%` | 거래대금 하한/목표 시총 |
| `targetTurnoverCapRateUpper` | 약 `0.8593%` | 거래대금 상한/목표 시총 |
| `targetWeightedPrice` | 약 `77,247원` | 목표 시총/목표 발행주식 |
| `engineParticipantCount` | `150` | 실제 실행 계정 |
| `representedParticipantCount` | `15,000` | 대표 시장 참여자 |
| `populationWeight` | `100` | 대표 인원/실행 계정 |

거래대금 하한은 전체 보통주의 정확한 합계가 아니라 제공된 상위 5개 합계다.
따라서 범위 안 진입은 통과 기준으로 사용할 수 있지만 하한을 정확한 전체시장
거래대금이라고 부르지 않는다.

### 3.1 DRAFT 종목별 목표 배분

종목별 KRX 구성비 원본은 제공되지 않았으므로 이를 추정하지 않는다.
DEMO008에 전체 목표의 1/8을 우선 배정하고, 나머지 7/8은
2027-02-09 최신 완료일의 기존 7종목 발행주식·시총 상대 비중을 보존했다.
거래량은 병적인 2027-02-09 거래량 비중을 목표로 복제하지 않고,
목표 발행주식수에 비례시켜 모든 종목이 같은 약 0.6409% 회전율에서
시작하도록 했다.

가격은 프로젝트의 KOSPI 호가단위에 정렬했다. 그 뒤 DEMO003에서
DEMO004로 42주, DEMO001에서 DEMO002로 8,918주를 이동해
총발행주식수와 `가격 × 발행주식수` 합계가 모두 계약값과 정확히
일치하도록 했다.

| 종목 | 목표 발행주식 | 목표 유통주식 | 기준가 | 목표 시총 | 일일 거래량 목표 | 초기 lifecycle |
|---|---:|---:|---:|---:|---:|---|
| DEMO001 | 18,945,251 | 18,945,251 | 198,600원 | 3.762527조원 | 121,420주 | MATURE |
| DEMO002 | 189,550,602 | 189,550,602 | 23,350원 | 4.426007조원 | 1,214,828주 | MATURE |
| DEMO003 | 18,954,126 | 18,954,126 | 518,000원 | 9.818237조원 | 121,477주 | MATURE |
| DEMO004 | 189,541,726 | 94,770,863 | 20,050원 | 3.800312조원 | 1,214,771주 | STRESS |
| DEMO005 | 56,862,505 | 28,431,253 | 94,600원 | 5.379193조원 | 364,431주 | STRESS |
| DEMO006 | 23,692,711 | 11,846,356 | 258,000원 | 6.112719조원 | 151,846주 | STRESS |
| DEMO007 | 7,581,667 | 3,790,834 | 755,000원 | 5.724159조원 | 48,591주 | STRESS |
| DEMO008 | 72,161,227 | 36,080,613 | 77,200원 | 5.570847조원 | 462,480주 | PREPARING |
| 합계 | 577,289,815 | 402,369,898 | 가중 77,247.16원 | 44.594조원 | 3,699,844주 | MATURE 3개 |

목표 유통주식은 외부 KRX free-float 자료가 없으므로 기존 종목별
유통비율(DEMO001~003 100%, DEMO004~007 약 50%)과 신규상장 DEMO008 50%를
유지한 명시적 프로젝트 기준이다. 홀수 발행주식은 기존 신규상장 엔진의
결정적 `RoundingMode.DOWN` 규칙을 따라 DEMO008도 36,080,613주로 고정한다.
이를 한국시장 실제 free-float라고 표현하지 않는다.

DEMO008은 최종 72,161,227주를 한 번에 발행하지 않는다. 기존 7종목의
현재 평균 크기에 맞춘 다음 소규모 구조로 먼저 상장한다.

| 항목 | DEMO008 준비 상장값 | 최종 rebase 목표 |
|---|---:|---:|
| 발행주식 | 3,807,143주 | 72,161,227주 |
| 유통주식 | 1,903,571주 | 36,080,613주 |
| 기준가 | 12,530원 | 77,200원 |
| 시가총액 | 47,703,501,790원 | 5,570,846,724,400원 |

준비 상장 발행주식은 기존 7종목 26,650,000주의 1/7을 반올림한 값이고,
유통주식은 신규상장 엔진의 50% 내림 규칙으로 계산한다. 이 크기에서 실제
초기발행·인수·LP 활성화·체결 기반 100% 유통분산을 먼저 완료한다. 그 뒤
단계 5가 기존 7종목과 DEMO008 모두를 같은 결정적 배분 규칙으로 확대한다.
따라서 초기 매수자금 부족을 피하면서도 최종 부족분을 DEMO008에 몰지 않는다.

### 3.2 기존 종목 발행주식 rebase

기존 7종목의 절대 주식수를 유지하고 DEMO008에 부족분을 몰아넣지 않는다.
DEMO008에 총 목표의 1/8을 배정한 뒤, 나머지 7/8을 2027-02-09 발행주식
상대비율로 배분한다. 따라서 기존 종목도 모두 다음처럼 바뀐다.

| 종목 | 2027-02-09 발행주식 | 목표 발행주식 | 증분 |
|---|---:|---:|---:|
| DEMO001 | 1,000,000 | 18,945,251 | +17,945,251 |
| DEMO002 | 10,000,000 | 189,550,602 | +179,550,602 |
| DEMO003 | 1,000,000 | 18,954,126 | +17,954,126 |
| DEMO004 | 10,000,000 | 189,541,726 | +179,541,726 |
| DEMO005 | 3,000,000 | 56,862,505 | +53,862,505 |
| DEMO006 | 1,250,000 | 23,692,711 | +22,442,711 |
| DEMO007 | 400,000 | 7,581,667 | +7,181,667 |
| DEMO008 | 0 | 72,161,227 | +72,161,227 |
| 합계 | 26,650,000 | 577,289,815 | +550,639,815 |

rebase는 단순 `issued_shares` UPDATE가 아니다.

1. 장을 닫고 열린 주문·active child·예약현금·예약수량이 0인지 확인한다.
2. 종목별 목표 유통·비유통 주식수를 계약에서 읽는다.
3. 기존 유통 보유자에게 새 유통물량을 기존 보유비율대로 largest-remainder
   방식으로 배분한다. 동률 remainder는 `account_id` 순으로 결정해 replay가
   결정적이어야 한다.
4. 비유통 증분은 시스템 보관계정에 배정한다.
5. DEMO004~007은 단계 3에서 완료한 100% 분산 상태를 유지하며 새 주식을
   다시 인수계정에 적재하지 않는다.
6. DEMO008은 초기발행·인수·LP provisioning 원장을 사용한다.
7. `SHARE_STRUCTURE` 트랜잭션에서는 종목 발행·유통주식, 현재 보유수량,
   유통/비유통 bucket과 rebase 원장만 함께 대사한다.
8. LP·기관 수량 한도, 기준 거래량, 인수정책은 발행주식 적용 뒤 별도
   정합성 계획 묶음으로 보정한다. 이 후속 계획이 끝나고 시장계약이
   SCHEDULED 이상이 되기 전에는 readiness가 개장을 차단한다.
9. 과거 기업행사 기준수량, 주문·체결·장마감 snapshot은 수정하지 않고
   rebase audit 원장으로 현재 상태와 경계를 남긴다.
10. 적용 직전에도 source state version, 종목 주식수, 계좌별 수량·예약수량·
   평균단가와 allocation bucket을 다시 잠가 초안과 정확히 같은지 확인한다.
   한 건이라도 다르면 전체 적용을 rollback하고 계획을 `FAILED`로 기록한다.

현재 구현은 다음 세 상태를 분리한다.

- `DRAFT`: 읽기 전용 preview를 통과한 결정적 계좌별 배분안
- `SCHEDULED`: 준비 중인 다음 영업일과 source state version을 다시 확인한
  장전 적용 예약
- `APPLIED`: 장전 원자적 적용과 종목별/전체 보유합계 대사를 통과한 상태

`APPLIED`는 전체 재구성 완료가 아니다. 가격·시총·현금·정책이 아직
DRAFT인 동안 `SCALED_MARKET_REBASE` readiness가 fail-close한다.

### 3.3 부족 규모 분해

2027-02-09에서 목표까지의 부족분을 한 주문 배수로 처리하지 않는다.

| 구조 | 현재 | 목표 | 별도 보정 |
|---|---:|---:|---:|
| 발행주식 | 26,650,000주 | 577,289,815주 | 21.66배 |
| 주식수 가중 가격 | 약 12,526원 | 약 77,247원 | 약 6.17배 |
| 시가총액 | 0.33382조원 | 44.594조원 | 133.59배 |
| 거래량 회전율 | 0.0905% | 0.6409% | 7.08배 |
| 거래대금/시총 | 0.0845% | 0.5748~0.8593% | 6.80~10.17배 |

발행주식·가격·자본 구조를 먼저 맞춘 뒤 남는 회전율 부족만 V4 주문 레버로
보정한다.

## 4. 2027-02-09 고정 기준선

### 4.1 시장

| 지표 | 실제값 |
|---|---:|
| 활성 종목 | 7개 |
| 실질 성숙 종목 | 3개 |
| 발행주식 | 26,650,000주 |
| 유통주식 | 19,325,000주 |
| 시가총액 | 333,820,000,000원 |
| BUY 한쪽 체결건수 | 65건 |
| BUY 한쪽 거래량 | 24,108주 |
| BUY 한쪽 거래대금 | 282,128,590원 |
| VWAP | 약 11,702.70원 |
| 거래량/발행주식 | 약 0.0905% |
| 거래대금/시총 | 약 0.0845% |
| 활성 자동참여자 | 150계정 |
| 활성 자동참여자 현금 | 63,852,134,270원 |
| 활성 자동참여자 보유평가액 | 55,967,689,220원 |
| 활성 자동참여자 AUM | 119,819,823,490원 |
| 자동참여자 AUM/시총 | 약 35.893542% |

`AUTO_PARTICIPANT` 분류 스냅샷은 151계정이지만 1계정은 disabled이고
AUM이 0이다. 실행계정 150과 자본 기준에는 enabled 150계정만 사용한다.
같은 AUM/시총 비율을 44.594조원에 보존한 DRAFT 목표 AUM은
16,006,366,331,295.49원이다.

### 4.2 기준선 자동참여자(당시 V3)

| 지표 | 실제값 |
|---|---:|
| 행동 상태 계정 | 150 |
| 주문 제출 계정 | 27 |
| 제출 주문 | 80 |
| 제출 금액 | 1,619,674,225원 |
| 관찰 제출 | 72 |
| 관찰 체결 | 37 |
| 관찰 체결 금액 | 369,261,070원 |
| 관찰 취소 | 44 |
| rare 주문 | 2 |
| intent | 16 |
| 완료 intent | 3 |
| EOD 후 ACTIVE intent | 13 |
| EOD 후 intent open quantity | 54,283주 |

이 표는 2027-02-09 재생 비교용 과거 사실이다. V3는 신규 실행 모델이 아니며
cut-over 뒤에는 과거 주문·정책 감사 문자열만 남긴다.

### 4.3 확정 P0 결함

`stock_post_close_cycle.id=443`은 `COMPLETED`지만 실제 주문이 모두 terminal인
뒤에도 intent 13개가 취소된 자식 주문을 active child로 유지했고
`open_quantity=54,283`이 남았다. 미체결 목표가 있는 parent의 `ACTIVE` 상태
자체는 재평가를 위해 유효하지만 terminal child와 open 수량은 남으면 안 된다.

원인 후보는 장마감 bulk cancel 경로가
`AutoParticipantOrderIntentService.synchronizeChildren`을 호출하지 않는 것이다.
시장 크기나 V4를 바꾸기 전에 이 결함을 테스트로 재현하고 수정한다.

### 4.4 종목 생애주기 왜곡

DEMO004~007은 유통가능 주식의 약 99.5%가 인수계정에 남아 있다.
실제 분산 유통률은 약 0.5%다.

- DEMO004 보유계정 12개
- DEMO005 보유계정 8개
- DEMO006 보유계정 11개
- DEMO007 보유계정 9개
- 네 종목 거래대금 합계는 전체의 약 0.37%

이 종목을 신규상장 스트레스 종목으로 유지하면 정상 1/100 시장 집계에서
제외한다. 정상시장 구성에 넣으려면 인수계정의 유통주식을 성숙시장 역할로
분배한 뒤 포함한다.

## 5. 불변식

### 5.1 주식

- 종목별 `sum(stock_holding.quantity) = issued_shares`
- 종목별 `tradable_shares <= issued_shares`
- DEMO001~007 합계는
  `505,128,588 issued / 366,289,285 tradable /
  39,023,153,275,600원 cap / 3,237,364 volume`과 정확히 일치한다.
- 8종목 각각의 적용 후 `target - actual = 0`이며, 어느 한 종목이나
  어느 한 역할계정도 다른 종목의 잔여 부족분을 대신 보유하지 않는다.
- 시스템 보관계정은 잠금·비유통 배정만 가진다.
- 성숙 종목 인수계정의 유통주식 잔량은 0이다.
- LP, 기관, 자동참여자, 수동참여자의 합계와 보관·인수량이 발행량을
  정확히 보존한다.
- 보유수량, 예약수량, 배정수량은 음수가 될 수 없다.

### 5.2 현금

- 현금, 예약현금, funding budget은 음수가 될 수 없다.
- 가격·시총 rebase 시 계좌 구매력이 의도치 않게 축소되지 않도록
  통화 배율을 원자적으로 반영한다.
- 대표인원 가중치는 외부 현금흐름 원장 없이 현금을 복제하는 근거가 아니다.
- 관리자 자본 조정은 반드시 cash-flow audit row를 남긴다.

### 5.3 주문·체결

- 시장 거래량과 거래대금은 BUY 한쪽 체결만 집계한다.
- 같은 계좌 또는 같은 self-trade group은 체결하지 않는다.
- 가격 우선·시간 우선 규칙을 유지한다.
- 장마감 후 열린 주문과 active child는 0이어야 한다.
- terminal child를 가리키는 ACTIVE intent는 0이어야 한다.
- intent는 거래량 목표가 아니라 중복 live child 방지 원장이다.
- 150계정 대표가중치 100을 주문수량에 무조건 곱하지 않는다.

### 5.4 시간·정산

- 현재 활성 거래일과 raw simulation date를 혼동하지 않는다.
- EOD 단계는 모두 현재 EOD contract version으로 완료되어야 한다.
- 장마감 스냅샷 이후 원장을 다시 읽어 과거 역할이나 값을 재분류하지 않는다.
- 같은 cycle 재시도는 같은 close run과 snapshot을 재사용한다.

### 5.5 성능

- 주문·체결 hot path에 전역 lock, 무제한 조회, EOD 집계를 넣지 않는다.
- 새 인덱스는 `EXPLAIN ANALYZE`와 INSERT/체결 A/B 없이 추가하지 않는다.
- TPS가 기준선의 95% 미만이거나 p95가 `max(5ms, 10%)`보다 악화되면
  worker 또는 chunk 확대를 승인하지 않는다.

## 6. 관찰값과 목표값 분리

변경 전 `MarketReferenceVolumeSnapshotService`는 완료된 최근 20일
`buy_quantity` 평균을 LP·기관·인수 위험 한도의 분모로 사용했다.

V4 재구성에서는 다음을 분리한다.

### 6.1 관찰값

`observedDailyVolume`

- 가장 최근 완료된 full-market 거래일의 종목별 시장 거래량(`execution_quantity`)
  - 동일 수량의 BUY·SELL 계좌 원장 한 쌍을 실제 거래 1건으로 집계한다.
  - 정상 원장에서는 `execution_quantity = BUY 수량 = SELL 수량 = (BUY+SELL)/2`이다.
- 과거 20일 평균을 사용하지 않는다.
- 아직 완료일이 없는 신규종목은 `null`로 남기고 별도 bootstrap 값을 사용한다.
- 실제 결과와 데이터 품질을 설명하는 값이다.

### 6.2 외부 목표값

`targetDailyVolume`

- 1/100 시장 계약에서 종목별로 배분한 목표
- 전체 합계는 3,699,844주
- LP나 기관이 체결을 강제하는 값이 아니라 시장 용량·참여한도·검증의 기준이다.

### 6.3 금지

- 20일 평균을 가장 최근일이라고 표시하지 않는다.
- 가장 최근 실제 거래량 24,108주를 다음 날 외부 목표로 덮어쓰지 않는다.
- 내부 거래량이 낮아질수록 LP·기관 용량도 계속 낮아지는 자기축소 feedback을
  만들지 않는다.

## 7. 단계별 구현 순서

각 단계의 제목에 적힌 `주 변경값`은 책임 경계를 설명하는 기준값이다.
실제 적용 revision은 주문 생성률·체결 적극성·child 크기처럼 서로 영향을
주고받는 값을 하나의 정합성 있는 정책 묶음으로 함께 바꿀 수 있다. 이때
변경 필드 전체, 이전값·새값, 완료 장 basis와 변경 이유를 감사 JSON에
남기고 종속 원장을 한 트랜잭션으로 적용한다. 서로 무관한 실험을 근거 없이
한 묶음에 넣거나 완료 장 없이 연속 수정하는 것은 계속 금지한다.

### 단계 0 — EOD intent 정합성

- 주 변경값: 없음
- 구현:
  - 장마감 captured-order cancel 뒤 intent child 동기화
  - direct symbol bulk cancel도 같은 동기화 적용
  - EOD completed readiness에 stale active child 검사를 추가할지 부하를 측정한 뒤 결정
- 통과:
  - 장마감 취소된 child의 parent open quantity 0
  - active child id null
  - 미체결 target은 remaining quantity로 반환
  - fully filled intent만 COMPLETED

### 단계 1 — 관찰/목표 거래량 계약

- 주 변경값: `referenceVolumeMode`
- 변경 전: `COMPLETED_20_DAY_ADV`
- 목표: `LATEST_COMPLETED_DAY`
- 종속:
  - 외부 target volume 컬럼/테이블 추가
  - LP·기관·인수의 observed/target 사용처 분리
  - 신규종목 bootstrap source 명시
- 구현 상태:
  - 최근 완료 full-market 일자 한 건만 관찰값으로 사용
  - `observed_daily_volume`과 `target_daily_volume`을 별도 저장
  - 활성 계약의 MATURE/STRESS 목표는 용량 기준, 실제 완료일은 관찰값으로 유지
  - 신규상장은 유통주식의 3% bootstrap으로 명시
  - 관리자 조회 API에서 최신 완료 장과 계약 목표를 별도 객체로 반환

### 단계 2 — V4 독립 정책 계약

- 주 변경값: `behaviorModelVersion`
- 기준선: `V3`
- 목표: `V4`
- 종속:
  - V4 policy revision
  - 주문 생성 당시 model version snapshot
  - V3 과거 row의 model-version·정책 JSON 감사 판독만 유지
  - V3 scheduler/kernel/profile runtime 삭제
  - master stage boolean 없이 각 레버에 명시적인 neutral 값 제공

단계 2의 종속 기반으로 1/100 시장계약과 종목별 목표를 `DRAFT`로 저장한다.
이는 실행시장의 숫자를 바꾸지 않으므로 별도 live 실험 단계로 세지 않는다.
계약을 `SCHEDULED` 또는 `ACTIVE`로 바꾸는 것은 아래 구조 단계의 모든
대사와 replay가 통과한 뒤에만 허용한다.

V4 정책 예약 API는 다음을 서버에서 강제한다.

- 최초 V4 예약은 neutral snapshot만 허용
- 일반 예약 API는 당일 정책 의미 변경을 허용하지 않고 미래 거래일만
  받는다.
- 이후 revision은 calibration 레버 중 하나 이상을 변경할 수 있고 변경
  필드 전체를 정책 JSON에 보존
- 이후 revision은 활성 1/100 계약과 동일한 V4 policy로 완료된 full-market
  장 한 건을 basis로 고정해야 한다.
- 요청의 `basisCloseRunId`, `basisBusinessDate`, `basisContractVersion`,
  `basisPolicyVersion`이 서버의 최신 완전 대사 결과와 다르면 stale 요청으로
  거부한다.
- 완료 장의 엔진 상태 150개, 목표·일봉·reference snapshot 8개,
  V4 주문 metadata 위반 0을 만족해야 다음 정책 묶음을 예약할 수 있다.
- 목표 거래량·거래대금 미달 자체는 예약 차단 사유가 아니다. 미달량은 다음
  정책 묶음을 정하는 관찰 결과이며 임의 합격 임계값을 만들지 않는다.
- 커널 기준값 6개는 운영 calibration revision에서 변경 금지
- 일반 child notional은 희귀 child notional이 0인 상태로 먼저 활성화 가능
- 희귀 child notional은 일반 child notional과 같은 revision에서 활성화할
  수 있지만 일반 값 이상이어야 함

V3 이행 migration 직후처럼 활성 V4가 0개인 최초 PRE_OPEN에는 일반 예약
API를 우회하거나 DB를 직접 수정하지 않는다. 별도
`POST /auto-market/v4/policies/neutral-cutover` 명령으로 migration이 만든
중립 V4 DRAFT 한 건만 `SCHEDULED`로 승격한다. 이 명령은 다음 조건을 모두
같은 transaction과 ledger lock 안에서 강제한다.

- 현재 시뮬레이션 세션이 `PRE_OPEN`
- 요청일 = 시뮬레이션일 = 준비 중 business date
- 해당 날짜의 모든 session fence가 `PREPARING`이고 최소 1건 존재
- `ACTIVE`·`SCHEDULED` V4가 각각 0건
- 비은퇴 V3가 0건
- 해당 날짜 V4 일일 행동 상태가 0건
- disabled V4 DRAFT가 정확히 1건
- DRAFT의 14개 수치가 코드의 immutable neutral snapshot과 정확히 일치

승격은 DRAFT의 숫자를 바꾸거나 새 정책 row를 추가하지 않는다.
효력일·감사 사유·실행자를 기록하고 runtime을 켠 뒤, PRE_OPEN coordinator가
기존 activation 경로로 정확히 한 건을 `ACTIVE`로 전환한다. 하나라도
불일치하면 당일 복구를 포기하고 다음 준비일에 다시 예약한다.

### 단계 3 — 기존 성숙 후보의 유통 재고 분산

- 주 변경값: 종목별 `distributedTradableShareRate`
- 순서: DEMO004, DEMO005, DEMO006, DEMO007
- checkpoint: 0.5% → 5% → 10% → 25% → 50% → 75% → 100%
- 한 계약·한 관찰창에는 한 종목의 다음 checkpoint만 예약한다.
- 취소 주문 제출량이 아니라 실제 체결수량만 분산 진척도로 인정한다.
- 성숙 종목의 인수계정 유통주식 잔량은 최종 0이다.
- 5~75% checkpoint 종료 뒤 인수계정 잔량이 있으면 계약을 `ALLOCATED`로
  되돌려 다음 checkpoint를 받을 수 있게 한다.
- 100% 체결로 인수계정 잔량이 0이 된 경우에만 계약을 `COMPLETED`로 만든다.
- 과거 코드가 부분 분산 계약을 `COMPLETED`로 잘못 닫은 경우에는 열린 주문,
  예약수량, 활성/예약 정책이 모두 없는 계약만 migration으로 `ALLOCATED`에
  되돌린다. 체결·주문·정책 이력은 다시 쓰지 않는다.
- 분산 수량만 100%라고 완료하지 않는다. 매 checkpoint 뒤 현재 보유량을
  최종 종목별 발행·유통주식과 목표 가격으로 재평가해 역할별
  `targetHoldingValue <= targetAum`을 만족하는지 확인한다.
- 2027-02-09 보유비중을 단계 5~6 목표에 그대로 투영하면 기존 7종목의
  자동참여자 목표 보유가치는 약 6.542조원이고 계약 AUM 16.006조원 대비
  여유는 약 9.464조원이다. 반면 DEMO004~007 인수재고의 목표가치는 약
  10.456조원이고 DEMO008 목표 유통분은 약 2.785조원이므로, 전부
  자동참여자에게 넘어가면 계약 AUM을 약 3.777조원 초과한다.
- 따라서 DEMO004~008 전체 분산 과정에서 최소 약 3.777조원 상당의
  목표가치가 LP·기관 등 다른 경제 역할로 귀속돼야 한다. 이 값은 고정
  주문비율이 아니라 각 checkpoint의 실제 체결 후 다시 계산하는 하한이다.
  자동참여자·LP·기관·수동참여자 중 어느 한 역할이라도 목표 보유가치가
  보존 AUM을 넘으면 다음 checkpoint와 단계 5를 차단한다.

격리 replay의 실제 매수계정 구성을 반영한 수용력 재계산에서는 더 큰
부족분이 확인됐다. DEMO004~007의 남은 인수재고까지 현재와 같은
`REPLAY_D4_COUNTERPARTY_01` 수동계정이 전부 산다고 놓고, 현재 보유비율을
단계 5의 결정적 largest-remainder 규칙으로 목표 주식수에 투영하면 기존
7종목의 역할별 결과는 다음과 같다. 이는 주문금액 추정이 아니라 현재
격리 DB 계정·보유 원장, close run 259의 역할별 AUM, 3.1 목표가격을 코드와
같은 방식으로 계산한 값이다.

| 역할 | 목표가격 기준 예상 보유가치 | 보존 가능한 목표 AUM | 잔여 수용력 |
|---|---:|---:|---:|
| 자동참여자 | 6,542,298,595,800원 | 16,006,366,331,295.49원 | +9,464,067,735,495.49원 |
| 기관 | 10,883,611,700원 | 967,583,526,895.36원 | +956,699,915,195.36원 |
| LP | 8,931,136,737,350원 | 38,885,276,544,394.66원 | +29,954,139,807,044.66원 |
| 수동참여자 | 13,030,643,583,400원 | 3,324,715,536,733.09원 | **-9,705,928,046,666.91원** |
| 시스템 보관 | 10,508,190,747,350원 | 12,007,464,172,308.43원 | +1,499,273,424,958.43원 |

따라서 한 수동 상대계정으로 100%까지 계속 매수하는 실행은 실제 체결에는
성공해도 share-rebase 자본 수용력 gate에서 반드시 실패한다. 각 checkpoint
예약 전에는 `현재 체결 완료분 + 이번 checkpoint + 이후 잔량의 역할별 귀속`
시나리오를 다시 계산하고 모든 경제 역할의 잔여 수용력이 0 이상인 경우만
진행한다. 이미 수동계정에 귀속된 물량도 필요한 만큼 LP·기관·자동참여자와
실제 ORDER_BOOK 매매로 재배분하고, 그 체결·현금·보유 원장을 보존한다.
계정의 `participant_category`나 LP·기관 시스템계정의 null `user_key`를
직접 바꿔 수용력 검사를 우회하지 않는다. 시스템 역할 매수는 기존 역할
주문엔진 또는 별도 감사 가능한 역할 재배분 정책으로 실행해야 한다.

이 역할 재배분은 단계 3의 별도 감사 계획으로 다룬다. 수학적으로 함께
결정되는 여러 종목·수취계정 배분은 한 계획에 묶을 수 있지만, 각 거래일 뒤
종목별·역할별 예상 보유가치와 목표 AUM을 다시 대사한다. 모든 역할의 잔여
수용력이 0 이상이고 인수재고, 열린 주문, 예약수량이 0이 되기 전에는 단계
5의 share DRAFT 생성도 허용하지 않는다.

계획 1로 D5 367,500주를 LP182에 완전히 이전한 뒤, 코드와 같은
largest-remainder 주식수 배분과 close run 259 역할별 AUM 보존식을 다시
적용한 현재 격리 원장의 정확한 경계값은 다음과 같다. D5 이전에 계산한
D4 4,736,185주 경계는 역할 귀속이 달라진 과거 snapshot이므로 더 이상
실행값으로 사용하지 않는다.

| 항목 | 수치 | 판정 |
|---|---:|---|
| D4 수동계정 현재 보유 | 4,974,998주 | source |
| D4를 LP로 옮겨야 하는 수학적 최솟값 | 3,002,245주 | 수동 역할 잔여 수용력 +230,033.09원 |
| 최솟값보다 1주 적은 이전 | 3,002,244주 | 수동 역할 잔여 수용력 -150,916.91원, 실패 |
| 채택한 D4 이전량 | **3,100,000주** | 최소값보다 97,755주 큰 실행 버퍼 |
| 이전 뒤 수동계정 D4 | 1,874,998주 | 목표가격 기준 수용력 +37,150,173,283.09원 |
| 이전 뒤 D4 전용 LP 보유 | 3,124,101주 | 기존 24,101주 + 이전 3,100,000주 |
| D4 일일/단일 한도 | 121,477주 / 24,295주 | 목표 ADV의 10% / 2% |
| D4 최소 거래일 | 26거래일 | `ceil(3,100,000 / 121,477)` |

D4를 3,002,244주 이하로 옮기거나 수동계정에 D5 이후 인수물량을 다시
귀속시키는 것은 허용하지 않는다. D5 역할 이전 전의 과거 D4 경계와 D5
이전 후의 현재 경계를 섞지 않는다. 따라서 실행순서는 정확히 다음 세
레버로 분리한다.

1. 열린 계획 1로 수동계정 185의 기존 D5 367,500주를 D5 전용 LP 계정
   182로 먼저 이전한다. 이 레버는 2027-04-22에 완료됐다.
2. 계획 1 완료 원장으로 수용력을 다시 계산한 뒤 계획 2로 D4
   3,100,000주를 같은 수동계정 185에서 D4 전용 LP 계정 181로 이전한다.
3. 두 역할 수용력 대사가 모두 통과한 뒤 D5 이후 인수 checkpoint의
   매수자는 수동계정이 아니라 D5 전용 LP 계정 182로 고정한다.

역할 재배분 실행 계약은 다음과 같다.

- `stock_scaled_market_liquidity_distribution_plan`의 열린 계획은 전 시장에
  하나뿐이다. `open_slot=1` unique 계약으로 동시 DRAFT 경쟁도 DB에서
  차단하고 `COMPLETED`·`FAILED`에서만 slot을 비운다.
- source는 활성 `MANUAL_PARTICIPANT` 또는 `ISSUE_UNDERWRITER`, target은
  해당 종목의 활성 전용 LP, funder는 target과 다른 활성 LP 계정이어야 한다.
- source가 `ISSUE_UNDERWRITER`이면 source 계정과 종목에 대응하는 열린
  인수 checkpoint가 정확히 하나여야 한다. 그 checkpoint의 계약 ID,
  policy version, 효력일, 남은 필요수량, 일일 제출상한, 단일 주문상한을
  역할 이전 계획과 다시 대사하고 하나라도 다르면 계획 생성·예약·실행을
  모두 차단한다. 단순히 같은 종목의 다른 인수계정이나 다른 policy 주문을
  source로 연결하지 않는다.
- 인수 checkpoint SELL과 전용 LP BUY를 같은 child 단위로 묶는다. 인수
  엔진이 생성한 `ISSUE_UNDERWRITER` origin과 계약 ID를 확인한 뒤에만
  source order를 역할 이전 계획에 연결하고, 수동계정 BUY를 중간
  counterparty로 다시 사용하지 않는다.
- 계획 생성과 예약 때 전체 목표수량을 현재 가격제한폭 상단에서 살 수 있는
  target+funder 현금을 검증한다. 첫 child만 살 수 있는 상태는 시작하지 않는다.
- source SELL은 현재 bounded 수량과 정확히 같은 단일 주문이어야 하고,
  같은 종목에 다른 열린 주문이 없어야 한다. 연결된 LP BUY만 taker가 되며
  일반 LP 주문의 post-only 계약은 바꾸지 않는다.
- funder→target 현금은 동일 금액의 `WITHDRAW`·`DEPOSIT` 두
  `MARKET_ROLE_TRANSFER` 원장으로 남긴다. LP 집단 총 현금과 총 AUM은 이
  내부 이동으로 증가하지 않는다.
- source SELL과 target BUY의 실제 `INTERNAL_ORDER_BOOK` 체결수량이 항상
  같아야 하며, 수량·보유·현금 중 하나라도 어긋나면 그 child 전체를
  rollback한다.
- 기능 플래그는 back·batch 모두 기본 `false`다. 격리 replay migration과
  preflight를 통과한 명시 실행에서만 두 플래그를 켠다.

DEMO004 첫 5% checkpoint는 기존 한도로 완료할 수 없는 것이 숫자로
확인됐다.

| 항목 | 현재 runtime 기준 | DRAFT 목표를 정책에 고정 |
|---|---:|---:|
| 기준 일일 거래량 | 25,000주 | 1,214,771주 |
| 일일 제출상한 10% | 2,500주 | 121,477주 |
| 단일 주문상한 2% | 500주 | 24,295주 |
| 일일 주문상한 | 20건 | 20건 |
| 일일 이론 제출 가능량 | 2,500주 | 121,477주 |
| 20일 이론 제출 가능량 | 50,000주 | 2,429,540주 |
| 5% checkpoint 필요량 | 224,998주 | 224,998주 |
| 20일 완수 최소 일일량 | 11,250주 | 11,250주 |
| 판정 | 174,998주 부족, 활성화 금지 | 2,204,542주 여유, 활성화 가능 |

이 보정은 거래량 결과를 직접 쓰거나 아직 적용되지 않은 종목 구조를
활성화하는 것이 아니다. `DISTRIBUTED_TRADABLE_SHARE_CHECKPOINT_V1`
정책 하나에만 다음을 고정한다.

- `capacityReferenceDailyVolume`
- `capacityReferenceVolumeSource`
- `capacityReferenceContractVersion`
- `requiredCheckpointQuantity`
- `minimumDailySubmissionQuantity`
- 장전 재계산한 `dailySubmissionQuantityLimit`
- 장전 재계산한 `singleOrderQuantityLimit`
- `dailyOrderLimit`
- `theoreticalWindowSubmissionCapacity`

정확한 checkpoint 정책이 하나라도 누락·손상됐거나, 종목의 현재
발행·유통주식 snapshot이 DRAFT source와 달라졌거나, 장전 재계산값이
예약값과 다르면 공급을 fail-close한다. 과거 일반 인수정책은 현재 유통량
기반 레거시 계산을 유지해 기존 동작을 소급 변경하지 않는다.

격리 replay의 DEMO004 5% checkpoint 실측은 다음과 같다.

| 항목 | 2027-02-12 | 2027-02-13 | 2027-02-14 | checkpoint 합계/종료값 |
|---|---:|---:|---:|---:|
| 고정 기준거래량 | 1,214,771주 | 1,214,771주 | 1,214,771주 | 불변 |
| 일일 제출한도 | 121,477주 | 121,477주 | 121,477주 | 불변 |
| 실제 제출량 | 121,477주 | 121,477주 | 6,339주 | 249,293주 |
| TTL 만료·취소 | 1건, 24,295주 | 0건 | 0건 | 1건, 24,295주 |
| 실제 인수 매도 체결 | 5건, 97,182주 | 6건, 121,477주 | 1건, 6,339주 | 12건, 224,998주 |
| 실제 인수 매도 거래대금 | 317,056,300원 | 399,659,360원 | 20,982,090원 | 737,697,750원 |
| legacy 1주 포함 계약 누적 체결 | 97,183주 | 218,660주 | 224,999주 | limit 224,999주 |
| 5% checkpoint 잔여 | 127,816주 | 6,339주 | 0주 | 완료 |
| 인수계정 보유 | 4,877,816주 | 4,756,339주 | 4,750,000주 | 유통분의 95% |
| 계약·일별 상태 | `STABILIZING` / `ACTIVE` | `STABILIZING` / `ACTIVE` | `ALLOCATED` / `COMPLETED` | `FILLED_TARGET_REACHED` |
| 열린 DEMO004 주문·예약 | 0건, 0 | 0건, 0 | 0건, 0 | 0 |

활성화 당시 이미 분산된 수량은 25,002주였으므로 이번 checkpoint의 신규
필요량은 224,998주다. 계약에는 과거 `ISSUE_UNDERWRITER` 체결 1주를
포함한 누적 상한 224,999주가 저장돼 두 값은 서로 다른 의미를 가진다.
신규 체결 224,998주 뒤 인수계정 보유가
`4,974,998 → 4,750,000주`, 전체 분산수량이 정확히 250,000주가 되어
유통분의 5%와 일치했다.

첫 수동 호출은 안전 점프로 clock이 정지된 상태라 0건이었고, 이를 이유로
정규장 gate를 완화하지 않았다. replay batch를 `checkpoint-trading` 모드로
다시 기동해 clock start/heartbeat만 예약 실행하고 인수·체결은 내부 API로
한 번씩 호출했다. 첫 매도 주문은 10분 TTL 동안 공격적 매수호가가 없어
정상 만료됐으며 제출량에는 포함되지만 분산 진척에는 포함하지 않았다.
그 뒤에는 남은 매수 취소 → post-only 인수매도 생성 → 새 공격적 매수 →
체결 실행 순서를 사용했다. 2월 14일 마지막 6,339주 체결 뒤 인수 job을
한 번 더 호출해 부분 checkpoint 계약을 `ALLOCATED`로 되돌렸다.
같은 날 장마감 snapshot 397건, 정산 152건, 보고서 1,027건을 완료하고
2월 15일 00:00 `REPORTS_AGGREGATED`에서 시계를 정지했다.

같은 격리 replay에서 DEMO004 10% checkpoint도 실제 주문·체결로
완료했다.

| 항목 | 2027-02-16 | 2027-02-17 | 2027-02-18 | checkpoint 합계/종료값 |
|---|---:|---:|---:|---:|
| 고정 기준거래량 | 1,214,771주 | 1,214,771주 | 1,214,771주 | 불변 |
| 일일 제출한도 | 121,477주 | 121,477주 | 121,477주 | 불변 |
| 실제 인수 매도 체결 | 6건, 121,477주 | 6건, 121,477주 | 1건, 7,046주 | 13건, 250,000주 |
| 실제 인수 매도 거래대금 | 403,911,045원 | 406,947,980원 | 23,745,020원 | 834,604,045원 |
| legacy 1주 포함 계약 누적 체결 | 346,476주 | 467,953주 | 474,999주 | limit 474,999주 |
| 10% checkpoint 잔여 | 128,523주 | 7,046주 | 0주 | 완료 |
| 인수계정 보유 | 4,628,523주 | 4,507,046주 | 4,500,000주 | 유통분의 90% |
| 계약·일별 상태 | `STABILIZING` / `GATED` | `STABILIZING` / `GATED` | `ALLOCATED` / `COMPLETED` | `FILLED_TARGET_REACHED` |
| 열린 DEMO004 주문·예약 | 0건, 0 | 0건, 0 | 0건, 0 | 0 |

5% 완료 뒤 예약한 version 7의 최초 효력일은 2월 15일이었다. 직전
checkpoint가 정상 완료되면서 version 6이 이미 `RETIRED`였지만 장전 활성화
코드는 현재 `ACTIVE` 정책 한 건을 반드시 은퇴시키도록 가정해 활성화가
rollback됐다. 활성화 서비스는 이제 현재 계약 version이 `ACTIVE`인 경우에는
그 한 건만 은퇴시키고, 이미 `RETIRED`이며 다른 `ACTIVE`가 0건인 연속
checkpoint 상태는 정상 no-op으로 받아들인다. 현재 version row가 없거나 다른
version이 활성 상태면 계속 fail-close한다. realistic 5→10 상태와 누락 정책
실패 테스트를 포함한 focused 18건이 통과했고, 미체결로 남은 2월 15일을 DB로
되감지 않고 2월 16일 PRE_OPEN에서 overdue version 7을 정상 활성화했다.

최종 7,046주 체결 뒤 인수 job을 다시 호출해 계약을
`STABILIZING → ALLOCATED`, version 7 정책을 `ACTIVE → RETIRED`로 닫았다.
인수계정 보유는 정확히 4,500,000주이고 예약수량 0주, 계약 귀속 SELL 누적은
474,999주/1,572,304,980원, counterparty 보유는 474,998주다. 과거 계약
귀속 1주는 다른 계정에 있으므로 총 분산량은 정확히 500,000주, 유통분의
10%다.

### 단계 4 — 성숙 종목 수와 DEMO008 준비

- 주 변경값: `matureEnabledSymbolCount`
- 현재 실질값: 3개
- 목표: 8개
- 순서:
  1. 분산 100%를 통과한 DEMO004를 MATURE로 전환
  2. DEMO005, DEMO006, DEMO007을 거래일별로 같은 방식으로 전환
  3. DEMO008을 3.1의 소규모 값으로 disabled/PREPARING 생성
  4. DEMO008 초기발행·인수계정·LP·기관·자동참여자 준비
  5. DEMO008 시장을 안전한 다음 영업일에 활성화하고 실제 체결로
     5→10→25→50→75→100% checkpoint를 순서대로 통과
  6. 완료된 장마감, 인수계정 잔량 0, 예약수량 0, 열린 주문·intent·정책
     0을 확인한 뒤 DEMO008을 MATURE로 전환
  7. 단계 5~6 대사와 시장계약 활성화 뒤 다음 안전 개장일부터 성숙 8개 운용
- DEMO008 생성 시 운영시장 활성 종목 수는 늘리지 않는다.
- MATURE 전환은
  `stock_scaled_market_symbol_maturity_change`에 source lifecycle, 실제
  발행·유통주식, 인수계정 잔량, 최근 완료 close run과 적용일을 남긴다.
- 하나의 계약에서 같은 영업일에는 한 종목만 MATURE로 전환할 수 있다.

### 단계 5 — 기존 7종목과 DEMO008의 총 발행주식수

- 주 변경값: `totalIssuedShares`
- 2027-02-09 기준선: 26,650,000주
- 목표: 577,289,815주
- 배수: 21.66배
- 격리 replay 적용 결과: 577,289,815주, 적용 후 잔여 부족분 0주
- 기존 7종목 적용 결과: 발행 505,128,588주, 유통 366,289,285주
- DEMO008 적용 결과: 발행 72,161,227주, 유통 36,080,613주
- 종속:
  - 3.2 표의 8종목 target issued/tradable shares
  - 기존 유통 보유자의 결정적 비례배분
  - 현재 시스템 보관·LP·기관·자동참여자·수동참여자 보유수량
  - 현재 인수계정 잔량과 현재 allocation bucket
- 이 단계에서는 max order quantity, LP inventory band, 기관 한도,
  과거 기업행사 기준수량을 함께 바꾸지 않는다. 주문·유동성 정책은 후속
  단계에서 변경 목록을 감사 가능한 계획 단위로 적용하고 과거 기업행사
  원장은 불변으로 보존한다.
- 기존 7종목을 모두 확대하며 부족분을 DEMO008 한 종목에 몰지 않는다.
- DEMO008도 준비 상장 3,807,143주에서 목표 72,161,227주로 같은
  largest-remainder 계획 안에서 확대한다.
- 종목별 보유합계와 발행주식수가 정확히 일치하지 않으면 전부 rollback한다.
- share DRAFT를 저장하기 전에 largest-remainder 결과를 목표가격으로
  평가한 역할별 자본 수용력 검사를 수행한다. 이후 단계 3 체결이나 계정
  역할이 바뀌면 schedule 시 같은 source를 다시 대사하며, 수용력이
  깨졌으면 발행주식 확대를 적용하지 않는다.

### 단계 6 — 기존 7종목과 DEMO008의 가격·시총·구매력

- 주 변경값: `targetWeightedPrice`
- 2027-02-09 기준선: 가중 약 12,526원, 시총 0.33382조원
- 목표: 약 77,247원
- 결과 목표 시총: 44.594조원
- 격리 replay 적용 결과: 가중 77,247.16224207원, 시총 44.594조원,
  적용 후 잔여 시총 부족분 0원
- 기존 7종목 적용 결과: 시총 39,023,153,275,600원
- DEMO008 적용 결과: 시총 5,570,846,724,400원
- 계좌 자본 적용 결과: 181계좌 현금 28,010,712,206,798.60원,
  보유주식 평가액 44,594,000,000,000원, 총 AUM
  72,604,712,206,798.60원, 계획 대비 현금·보유평가액 차이 0원
- 종속:
  - 3.1 표의 종목별 tick-aligned 기준가·현재가·전일종가
  - 현재 보유의 평균단가와 평가 기준 경계
  - 계좌 현금·예약현금·funding budget의 역할별 자본 rebase
  - 자동참여자 목표 AUM 약 16.006조원
  - LP·기관·인수·보관 재고의 평가액과 위험한도
- 현금에 133.59를 일괄 곱하지 않는다. 역할별 목표 AUM에서 rebase 후
  주식평가액을 차감해 필요한 현금만 감사 원장과 함께 조정한다.
- 과거 체결·장마감 가격은 수정하지 않고 rebase 경계를 별도 기록한다.
- `SHARE_STRUCTURE`가 실제 적용된 뒤에만 `PRICE_CAPITAL` DRAFT를 만든다.
  첫 PRE_OPEN 실행은 주식수 적용 뒤 가격계획 부재로 의도적으로
  fail-close할 수 있다. 같은 준비일에 가격계획을 생성·예약한 뒤 재실행해
  가격·평균단가·현금 적용과 시장계약 활성화를 함께 끝낸다.

### 단계 7 — 시장 역할 운용한도

- 주 변경값: `marketRoleReferenceDailyVolume`
- 현재 문제:
  - 발행·유통주식과 가격·시총·계좌 AUM을 바꿔도 LP의
    `referenceDailyVolume`, `maxOrderQuantity`, `targetInventoryQuantity`,
    `inventoryBandQuantity`, `dailyLossLimitAmount`는 과거 시장 크기로 남는다.
  - 기관 4개의 종목별 기준거래량·시총가중치·최대배분율·참여율도
    DEMO001~003과 DEMO004~007 사이에 서로 다른 과거 기준이 섞여 있고
    DEMO008 mandate가 없다.
- 목표:
  - 8종목의 LP 기준거래량을 계약의 종목별 목표 거래량과 정확히 일치
  - LP 목표재고를 주식수 rebase 뒤 해당 LP 계좌의 실제 목표 보유량과 일치
  - LP inventory band는 source 유통주식 대비 비율을 보존하고,
    max order는 목표 거래량×기존 단일주문 참여율과 band 중 작은 값으로 계산
  - LP 일손실한도는 source 계좌 NAV 대비 비율을 가격·현금 rebase 뒤
    target NAV에 적용
  - 기관 4개 모두 8종목 mandate를 보유하고, base weight는
    `targetTradableShares × targetReferencePrice` 유통시총 비중으로
    largest-remainder 배분해 합계 1.000000을 보장
  - 기관 최대 종목배분율은 기존 포트폴리오 상한과 8종목 분산 규칙으로
    다시 계산하고, 종목별 기준거래량은 계약 목표와 일치
  - 기관 일일 참여율은 현재 코드 카탈로그의 스타일별
    3%·5%·8%·10% 용량 envelope를 사용
- 원칙:
  - 가격·시총 계획의 계좌별 target AUM과 주식수 계획의 목표 보유량을
    source로 고정한 별도 `MARKET_ROLE_CAPACITY` 계획을 만든다.
  - 기존 7종목과 DEMO008을 모두 계획 row에 포함한다.
  - 다른 LP 호가성향, 기관 민감도·turnover·의사결정 주기는 바꾸지 않는다.
  - 열린 주문·active intent·당일 사용량·다른 예약 정책이 있으면 적용하지
    않고 전체 rollback한다.
  - 계획 적용 시 LP 8개와 기관 4개 정책 버전을 함께 올리고
    `stock_market_policy_version` 감사 JSON을 보존한다.
  - 이 계획이 `APPLIED`가 아니거나 live 정책이 계획값과 정확히 다르면
    1/100 시장계약 활성화와 PRE_OPEN 종료를 차단한다.
- 격리 replay 적용 결과:
  - 자동시장 8종목, 종목별 최대주문수량 합계 1,086,933주
  - LP 8계약, 기준 일일 거래량 합계 3,699,844주
  - 기관 4포트폴리오 × 8종목 = 32 mandate
  - 자동시장·LP·기관 계획 대비 실제 정책 불일치 0건

### 단계 8 — 참여자 대표계약

- 주 변경값: `representedParticipantCount`
- 현재: 명시값 없음
- 목표: 15,000
- 파생:
  - engine participant 150
  - population weight 100
- 주문수량:
  - `base quantity * 100` 금지
  - 계정 cohort AUM, 목표 종목 참여율, 호가 깊이, 현금·보유 상한으로 계산
- 격리 replay 적용 결과: 실행 자동참여자 150명, 대표 인원 15,000명,
  population weight 100, 실행 가능한 V3 정책 0개, 활성 V4 정책 1개

### 단계 9 — 종목별 거래량 목표

- 계약값: 한 종목의 `targetDailyVolume`과 `targetDailyVolumeRate`
- 최종 전체: 발행주식 대비 약 0.6409%, 3,699,844주
- 적용 우선순위:
  DEMO004, DEMO005, DEMO006, DEMO007, DEMO008, DEMO003, DEMO002, DEMO001
- 종목별 목표는 실험일마다 다시 쓰는 조절값이 아니다. 8개 발행주식·가격·
  LP·기관 용량과 함께 활성 시장계약에 원자적으로 고정한다.
- 실제 거래량은 주문·체결의 결과이므로 목표 미달분을 DB에 강제로 체결하거나
  `populationWeight=100`으로 곱하지 않는다.
- 장마감 뒤 위 우선순위의 종목별 목표/실제/부족량/회전율을 불변
  calibration snapshot으로 만들고, 미달·편중 종목을 다음 정책의 주 관찰
  대상으로 삼는다.
- 단계 10~17의 calibration 값은 상호 의존성이 명확하면 같은 policy
  revision에서 함께 바꿀 수 있다. 대신 정책 JSON에 변경 필드 전체를
  `changedCalibrationFields`로 남기고, 적용 전후 8개 종목의 거래량·
  거래대금·취소율·집중도 회귀를 묶음 단위로 판정한다.
- 종목 목표 자체를 낮춰 관찰값에 맞추거나, 한 종목만 별도 주문 quota로
  강제 달성하는 기능은 만들지 않는다.

### 단계 10 — 가격 공격성

- 주 변경값: `directionalUrgencyScale`
- 예시 checkpoint: 0.00, 0.25, 0.50

### 단계 11 — 자발적 실행 확률

- 주 변경값: `executionInterceptOffset`
- 예시 checkpoint: 0.00, +0.25, +0.50
- attention 수보다 decision-to-order 전환을 먼저 본다.

### 단계 12 — 일반 child 주문금액

- 주 변경값: `ordinaryChildNotionalRate`
- 예시 checkpoint: 0.0010, 0.0015, 0.0020
- 주문수와 체결률이 안정된 뒤 적용한다.
- 이 단계에서는 `rareChildNotionalRate=0`을 유지한다.

### 단계 13 — 프로필 follow-through

- 주 변경값: `followThroughScale`
- 예시 checkpoint: 1.0, 1.1, 1.2

### 단계 14 — attention

- 주 변경값: `attentionScale`
- 예시 checkpoint: 1.0, 1.25
- 2027-02-09의 19,819 event sequence를 고려해 후순위로 둔다.

### 단계 15 — 대형 주문 꼬리

- 첫 거래일 주 변경값: `rareOrderProbability`
- 다음 거래일 주 변경값: `rareChildNotionalRate`
- 희귀 notional이 0이면 희귀 분류도 일반 notional cap을 사용한다.

### 단계 16 — TTL

- 주 변경값: `orderTtlSeconds`
- 가격 공격성과 intent 정합성이 안정된 뒤 변경한다.

### 단계 17 — 체결 worker

- 주 변경값: `executionWorkerCount`
- 현재: 2
- 후보: 4
- 동일 데이터·동일 동시성 MySQL A/B 통과 뒤에만 적용한다.

## 8. V4 코드 구조

목표 경로:

```text
stock-batch-service/src/main/java/stock/batch/service/automarket/v4/
├── AutoParticipantV4Policy.java
├── AutoParticipantV4Kernel.java
├── AutoParticipantV4Random.java
├── HumanDecision.java
├── HumanDecisionContext.java
├── human/
│   ├── attention/
│   │   ├── AttentionClock.java
│   │   ├── RoutineAttention.java
│   │   └── SalienceAttention.java
│   ├── perception/
│   │   ├── TrendPerception.java
│   │   ├── LiquidityPerception.java
│   │   ├── CrowdPerception.java
│   │   ├── NewsPerception.java
│   │   └── PortfolioPerception.java
│   ├── memory/
│   │   ├── TradingMemory.java
│   │   ├── PositionMemory.java
│   │   └── OutcomeStreakMemory.java
│   ├── emotion/
│   │   ├── LossAversionThought.java
│   │   ├── FearThought.java
│   │   ├── FomoThought.java
│   │   ├── RegretThought.java
│   │   ├── ConfidenceThought.java
│   │   └── FatigueThought.java
│   ├── risk/
│   │   ├── CashSafetyThought.java
│   │   ├── ConcentrationThought.java
│   │   ├── DrawdownThought.java
│   │   └── LiquidityRiskThought.java
│   ├── horizon/
│   │   ├── IntradayHorizon.java
│   │   ├── SwingHorizon.java
│   │   └── LongTermHorizon.java
│   └── execution/
│       ├── OrderUrgencyThought.java
│       ├── OrderSizeThought.java
│       ├── PricePatienceThought.java
│       └── ExitCompletionThought.java
└── profile/
    ├── V4ProfileBehavior.java
    ├── V4ProfileRegistry.java
    └── 27개 프로필별 *V4Behavior.java
```

### 8.1 모듈 원칙

- 인간 모듈은 시장·계좌 사실을 읽고 하나의 `HumanThought`를 만든다.
- thought에는 방향, 강도, veto 여부, 근거 code가 들어간다.
- 프로필은 필요한 thought만 호출하고 명시적인 판단 순서로 결정을 만든다.
- 인간 모듈은 주문이나 DB row를 직접 생성하지 않는다.
- 현금·보유·가격제한·자전거래 방지는 최종 공통 안전계층이 다시 검증한다.
- 프로필의 핵심 성향을 공통 weighted-sum 하나로 대체하지 않는다.

### 8.2 프로필 조합 예시

- `FOMO_BUYER`
  - TrendPerception
  - CrowdPerception
  - FomoThought
  - LiquidityRiskThought
  - OrderUrgencyThought
- `LOSS_AVERSE`
  - PortfolioPerception
  - LossAversionThought
  - RegretThought
  - DrawdownThought
  - PricePatienceThought
- `DAY_TRADER`
  - RoutineAttention
  - TrendPerception
  - IntradayHorizon
  - OrderUrgencyThought
  - ExitCompletionThought
- `LONG_TERM_HOLDER`
  - SalienceAttention
  - PortfolioPerception
  - LongTermHorizon
  - ConcentrationThought
  - PricePatienceThought

### 8.3 V4 정책 레버

V4는 master stage 하나로 여러 행동을 동시에 켜지 않는다.

- `attentionScale`
- `executionInterceptOffset`
- `followThroughScale`
- `ordinaryChildNotionalRate`
- `rareOrderProbability`
- `rareChildNotionalRate`
- `directionalUrgencyScale`
- `maxAttentionEventsPerSession`

각 값은 neutral 상태를 가질 수 있고 독립적으로 변경·검증한다.

## 9. DDL·API 변경 후보

아래 이름과 소유권을 canonical DDL, H2 DDL, MySQL alter에 확정했다.

### 9.1 시장계약

- `stock_scaled_market_contract`
- 기준시장·기준일·scale·목표 지표·적용일·버전
- ACTIVE 계약은 하나

### 9.2 종목별 목표

- `stock_scaled_market_symbol_target`
- 계약 버전, 종목, target weight, issued/tradable shares
- target cap, target daily volume, listing lifecycle
- 기준선에 없던 종목은 `pre_rebase_issued_shares`,
  `pre_rebase_tradable_shares`, `pre_rebase_reference_price` 세 값을 하나의
  준비상장 source 계약으로 저장한다.
- 준비상장 API, rebase preview, 성숙 전환은 세 값과 실제 종목 원장을
  정확히 대사하며 일부 값만 있거나 한 값이라도 다르면 저장·전환을 거부한다.

### 9.3 참여자 대표계약

- `stock_auto_participant_population_contract`
- engine participant count, represented count, derived weight
- population weight는 주문 row에 곱해진 결과가 아니라 정책 snapshot으로 감사

### 9.4 거래량 관찰

- 현재 `stock_market_reference_volume_snapshot`의 의미를 분리하거나
  새 observed/target 컬럼을 추가한다.
- source enum은 `LATEST_COMPLETED_DAY`, `NEW_LISTING_BOOTSTRAP`,
  `EXTERNAL_SCALED_TARGET`을 구분한다.

확정 컬럼:

- `observed_daily_volume`, `observed_business_date`
- `target_daily_volume`, `target_contract_version`

관리자 조회:

- `GET /api/stock/v1/markets/admin/scaled-market/overview`
- `observedMarket`: 최신 완료 full-market snapshot만 사용
- `activeContract`: 현재 거래일에 유효한 ACTIVE 계약
- `scheduledContracts`: 현재 거래일보다 미래인 SCHEDULED 계약
- 계약별 합계·가중치·대표인원 reconciliation을 함께 반환

### 9.5 V4

- profile config의 model check에 `V4` 추가
- V4 policy revision 저장
- `stock_order.auto_behavior_model_version='V4'` snapshot
- 기존 V3 row는 감사 조회에서만 판독하고 실행 대상으로 선택하지 않음

### 9.6 기존 종목 주식수 rebase

- `stock_scaled_market_rebase_plan`
- `stock_scaled_market_rebase_symbol_plan`
- `stock_scaled_market_rebase_holding_plan`
- baseline close run과 영업일, source business-state version을 고정
- 기존 보유자는 유통/비유통 bucket 안에서 largest-remainder로 결정적 배분
- 신규 DEMO008도 준비 상장의 현재 발행·유통 구조를 source로 잠그고
  target 구조까지 기존 종목과 같은 방식으로 확대
- 계획 생성은 현재 원장을 바꾸지 않으며 관리자 preview와 DRAFT row만 저장
- 예약은 준비 중인 다음 영업일 한 날짜만 허용
- 배치 적용은 `preopen-security-transform-flow` 안에서 기업행사 변환 뒤,
  최종 변환 검증 전에 원자적으로 실행

관리자 API:

- `GET /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/rebase-preview`
- `POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/share-rebase-plans`
- `GET /api/stock/v1/markets/admin/scaled-market/share-rebase-plans/{planId}`
- `POST /api/stock/v1/markets/admin/scaled-market/share-rebase-plans/{planId}/schedule`

### 9.7 종목 성숙 전환

- `stock_scaled_market_symbol_maturity_change`
- 한 계약·적용 영업일당 한 종목만 허용
- 인수계정 0주, 계약 `COMPLETED`, 열린 주문·intent·활성 정책 0,
  종목 보유합계=발행주식, 완료된 장마감이 모두 필요
- 준비상장 source 계약이 있는 종목은 성숙 전환 직전 발행주식·유통주식·
  초기 기준가가 계약값과 정확히 같아야 한다.

관리자 API:

- `POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/symbols/{symbol}/promote-mature`

### 9.8 가격·시총·현금 rebase

- `stock_scaled_market_rebase_plan`의 `PRICE_CAPITAL` stage
- `stock_scaled_market_rebase_symbol_plan`의 가격 source/target snapshot
- `stock_scaled_market_rebase_holding_plan`의 평균단가 source/target
- `stock_scaled_market_rebase_capital_cohort_plan`
- `stock_scaled_market_rebase_account_plan`
- 가격·평균단가·계좌 현금과 `SCALED_MARKET_REBASE` cash-flow를 원자 적용

관리자 API:

- `POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/price-capital-rebase-plans`
- `GET /api/stock/v1/markets/admin/scaled-market/price-capital-rebase-plans/{planId}`
- `POST /api/stock/v1/markets/admin/scaled-market/price-capital-rebase-plans/{planId}/schedule`

### 9.9 시장 역할 운용한도 rebase

- `stock_scaled_market_rebase_plan`의 `MARKET_ROLE_CAPACITY` stage
- `stock_scaled_market_lp_capacity_plan`
- `stock_scaled_market_institution_capacity_plan`
- 적용할 `PRICE_CAPITAL` plan id를 고정하고 그 계획의 계좌 target NAV,
  보유 target과 8종목 계약 목표를 사용한다.
- 계획 생성·예약은 live 정책을 바꾸지 않는다.
- 장전 적용은 LP와 기관 현재 정책 버전, 주문·intent·당일 사용량을 다시
  잠근 뒤 정책 row와 감사 policy version을 한 트랜잭션에서 변경한다.

관리자 API:

- `POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/role-capacity-plans`
- `GET /api/stock/v1/markets/admin/scaled-market/role-capacity-plans/{planId}`
- `POST /api/stock/v1/markets/admin/scaled-market/role-capacity-plans/{planId}/schedule`

### 9.10 실제 역할 주식 재배분

- `stock_scaled_market_liquidity_distribution_plan`
- `stock_scaled_market_liquidity_distribution_source_order`
- `stock_order_strategy_origin.role_transfer_plan_id`
- 전 시장의 열린 계획은 `open_slot` unique 계약으로 한 건만 허용한다.
- source SELL과 전용 LP BUY는 실제 주문장 체결로만 보유·현금을 바꾼다.
- 목표 LP의 현금 부족분은 다른 활성 LP 계정에서 paired
  `MARKET_ROLE_TRANSFER` cash flow로 이동하며 LP cohort AUM은 불변이다.
- 종목 목표 ADV의 일일 10%, child 2% 상한을 사용하고 매 거래일 이후
  체결수량·보유·현금·역할 수용력을 다시 대사한다.
- 수동 source 계획은 같은 종목의 `STABILIZING` 계약이나 `SCHEDULED`
  인수 checkpoint가 있으면 생성·예약하지 않는다. 반대로 열린 수동 계획이
  있으면 관리자 예약과 PRE_OPEN 인수 활성화를 모두 차단하고, 실행 중에도
  계약 상태를 다시 확인해 plan 활성화·현금이전·주문생성 전에 rollback한다.
- 같은 계약의 열린 재배분 계획이 있으면 시장계약 활성화를 차단한다.

관리자·내부 API:

- `POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/symbols/{symbol}/liquidity-distribution-plans`
- `GET /api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/{planId}`
- `POST /api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/{planId}/schedule`
- `POST /internal/stock-batch/v1/jobs/scaled-market-liquidity-distribution/run`

### 9.11 시장계약 예약·활성화

- 계약 예약 시 적용할 `SHARE_STRUCTURE`, `PRICE_CAPITAL`,
  `MARKET_ROLE_CAPACITY` plan id를 고정한다.
- 8개 목표 모두 MATURE이고 적용일이 도래했는지 확인한다.
- 8개 종목별 실제 발행·유통주식, 가격×주식수 시총, 보유합계,
  예약수량과 전체 합계를 목표 row와 정확히 대사한다.
- 대표계약 150/15,000/100과 V4 실행정책을 확인한다.
- 배치가 세 rebase plan의 `APPLIED`와 live LP·기관 정책의 계획값 일치를
  확인한 뒤 기존 ACTIVE 계약을
  RETIRED로 바꾸고 예약 계약 하나만 ACTIVE로 만든다.
- 일부 수치만 적용됐거나 V3 실행정책이 남아 있으면 PRE_OPEN을 차단한다.

### 9.12 V4 장마감 calibration snapshot

- `stock_auto_participant_v4_calibration_snapshot`
- `stock_auto_participant_v4_calibration_symbol_snapshot`
- `post-close-report-aggregation`이 종목 일봉 snapshot을 모두 만든 직후
  하루 한 번만 주문 일자 범위를 집계한다.
- 관리자 10초 polling과 정책 예약은 `stock_order`/`stock_execution`을
  다시 스캔하지 않고 헤더 1건과 종목별 최대 8건만 읽는다.
- 같은 close run 재실행뿐 아니라 같은 거래일·계약·정책을 정정 close run으로
  다시 집계해도 이전 basis의 헤더·종목 row를 잠그고 새 run으로 교체한다.
- 실제 BUY 한쪽 거래량, 거래대금, 주문·취소건수, V4 metadata 위반,
  150/15,000 대표계약, 발행·유통주식, reference target 일치를 보존한다.
- 실행대상은 상태 row 수만 세지 않고 V4 reader와 같은
  `enabled + 미탈퇴 + ACTIVE account + V4 profile` 계정 집합을 만든다.
  일일 상태의 account id·user key·profile과 양방향 대사하여 활성계정 수와
  집합 불일치 수를 별도 저장한다.
- 대표인구 가중치는 감사·표시값이며 실제 거래량에 곱하지 않는다.
- 완료 장 snapshot이 없거나 구조·정책 대사가 깨지면 다음 V4 policy
  revision을 fail-close한다.

## 10. 실행 명령 기준

### 10.1 작업 전 상태

```bash
git -C stock-back-service status --short
git -C stock-batch-service status --short
git -C stock-front-service status --short
git -C stock-back-service log -1 --oneline
git -C stock-batch-service log -1 --oneline
git -C stock-front-service log -1 --oneline
```

### 10.2 코드 탐색

```bash
rg --files stock-back-service/src/main stock-back-service/src/test
rg --files stock-batch-service/src/main stock-batch-service/src/test
rg --files stock-front-service/app
rg -n "V3|behavior_model_version|auto_intent_id|reference_daily_volume" \
  stock-back-service stock-batch-service stock-front-service
```

### 10.3 백엔드

```bash
./gradlew :stock-back-service:compileJava
./gradlew :stock-back-service:test
```

### 10.4 배치

```bash
./gradlew :stock-batch-service:compileJava
./gradlew :stock-batch-service:test
./gradlew :stock-batch-service:mysqlTest
```

`mysqlTest`가 Docker 부재로 skip되면 통과로 기록하지 않는다.

### 10.5 프론트

```bash
cd stock-front-service
npm run verify:contract
npm run lint
npm run build
```

### 10.6 전역 verifier

```bash
node scripts/verify-stock-initial-scope.mjs
node scripts/verify-stock-auto-profiles.mjs
git -C stock-back-service diff --check
git -C stock-batch-service diff --check
git -C stock-front-service diff --check
```

### 10.7 DB 적용 전

```bash
curl -s http://localhost:20480/api/stock/v1/system/status
curl -s http://localhost:20481/internal/stock-batch/v1/system/status
ps -ef | rg 'stock-(back|batch)-service|Stock.*Application'
```

서비스 쓰기를 중지하고 미완료 EOD cycle, 열린 주문, 실행 중 batch lock을 확인한다.
운영 DB 비밀값을 명령·문서·로그에 출력하지 않는다.

### 10.8 기존 STRESS 종목 안정화와 DEMO008 준비 상장

아래 명령은 API 계약 확인용 template이다. `$STOCK_ADMIN_TOKEN`,
`$CONTRACT_VERSION`, `$UNDERWRITING_CONTRACT_ID`, `$SHARE_PLAN_ID`,
`$PRICE_PLAN_ID`, `$ROLE_PLAN_ID`, `$EXPECTED_SOURCE_STATE_VERSION`을 실제
응답으로 채운다.
운영 DB migration과 사전 대사가 끝나기 전에는 실행하지 않는다.

먼저 2027-02-09 기준 약 0.5%만 분산된 DEMO004~007을 종목별로
`DEMO004 → DEMO005 → DEMO006 → DEMO007` 순서로 끝낸다. 한 종목의
checkpoint 실제 체결, 장마감, 인수잔량·열린 주문·예약수량 대사를 통과하기
전에는 다음 종목이나 DEMO008을 시작하지 않는다.

첫 예약 전에는 현재 기준 거래량으로 관찰창 안에 필요한 수량을 제출할 수
있는지 계산한다. DEMO004 5%는 현재 25,000주 기준으로 20일 최대
50,000주뿐이라 필요 224,998주에 못 미친다. 따라서 아래 `activate`는
DEMO004의 DRAFT 목표 거래량 1,214,771주와 현재 주식구조 snapshot을 함께
고정해야 하며, 장전 활성화 결과가 일일 121,477주·단일 24,295주·20일
2,429,540주와 다르면 주문 job을 실행하지 않는다.

```bash
curl -sS \
  http://localhost:20480/api/stock/v1/markets/underwriting-contracts \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}"

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/underwriting-contracts/${UNDERWRITING_CONTRACT_ID}/supply/suspend" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "changeReason": "Retire the legacy partial tranche before the first exact checkpoint"
  }'

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/underwriting-contracts/${UNDERWRITING_CONTRACT_ID}/supply/activate" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "targetDistributedTradableShareRate": 0.05,
    "changeReason": "Advance exactly one existing-symbol distribution checkpoint"
  }'
```

기존 D4~D7은 이미 과거 정책으로 `STABILIZING`이므로 첫 5% 요청 전에
반드시 한 번 `suspend`한다. 이 구조 전이는 열린 인수주문을
`ROLE_SUSPENDED`로 정리하고 계약을 `ALLOCATED`로 되돌리지만 보유주식,
현금, 체결, 발행량은 바꾸지 않는다. `STABILIZING` 상태에서 곧바로
`activate`를 호출하면 현재 구현은 멱등 반환하므로 5%가 예약되지 않는다.

각 종목에서 `0.05`만 `0.10`, `0.25`, `0.50`, `0.75`, `1.00`으로
순서대로 바꾼다. 각 값은 주문 제출률이 아니라 계약 유통분 대비 누적
실체결 분산률이다. 100% 뒤 장마감·인수계정 0주·열린 원장 0을 확인하고
그 종목만 MATURE로 전환한다.

```bash
curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/symbols/${STRESS_SYMBOL}/promote-mature" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "changeReason": "Promote one existing symbol after full real-fill distribution and completed close"
  }'
```

DEMO004~007 네 종목이 모두 MATURE가 된 뒤에만 아래 DEMO008 준비 상장을
시작한다.

소규모 DEMO008 준비 상장:

서버는 DRAFT 계약의 DEMO008 준비상장 source와 아래 요청을 먼저 잠가
대사한다. `3,807,143주 / 1,903,571주 / 12,530원` 중 하나라도 다르면
종목·계정·보유 원장을 저장하기 전에 요청 전체를 거부한다.

```bash
curl -sS -X POST \
  http://localhost:20480/api/stock/v1/markets/order-book-instruments \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "symbol": "DEMO008",
    "name": "Demo Eight",
    "market": "KOSPI",
    "initialPrice": 12530,
    "issuedShares": 3807143,
    "priceLimitRate": 30,
    "initialIssueAllocation": {
      "mode": "SCALED_ROLE_SEPARATED",
      "tradableShareRate": 0.5
    }
  }'
```

인수계약과 0.5% LP seed 예약:

```bash
curl -sS -X POST \
  http://localhost:20480/api/stock/v1/markets/underwriting-contracts/DEMO008 \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "underwritingType": "FIRM_COMMITMENT",
    "changeReason": "Stage DEMO008 for the KOSPI one-hundredth contract"
  }'

curl -sS -X POST \
  http://localhost:20480/api/stock/v1/markets/liquidity-mandates/DEMO008 \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"sourceAccountId\": ${UNDERWRITER_ACCOUNT_ID},
    \"referenceDailyVolumeRate\": 0.03,
    \"seedInventoryRate\": 0.005,
    \"initialCashToInventoryValue\": 1.0,
    \"changeReason\": \"Activate staged DEMO008 with a bounded LP seed\"
  }"
```

각 인수분산 checkpoint는 앞 checkpoint의 실제 체결 완료와
`ALLOCATED` 복귀를 확인한 뒤 하나씩 예약한다.

```bash
curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/underwriting-contracts/${UNDERWRITING_CONTRACT_ID}/supply/activate" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "targetDistributedTradableShareRate": 0.05,
    "changeReason": "Advance exactly one distributed-share checkpoint"
  }'
```

DEMO008도 `0.05`만 `0.10`, `0.25`, `0.50`, `0.75`, `1.00`으로
순서대로 바꾼다. 100% 뒤 장마감·인수계정 0주·열린 원장 0을 확인하고
MATURE로 전환한다.

```bash
curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/symbols/DEMO008/promote-mature" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "changeReason": "Promote after full real-fill distribution and completed close"
  }'
```

8종목 주식수 계획 생성·예약:

```bash
curl -sS \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/rebase-preview" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}"

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/share-rebase-plans" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "changeReason": "Apply the exact eight-symbol issued-share contract"
  }'

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/share-rebase-plans/${SHARE_PLAN_ID}/schedule" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"effectiveBusinessDate\": \"${PREPARING_BUSINESS_DATE}\",
    \"expectedSourceStateVersion\": ${EXPECTED_SOURCE_STATE_VERSION}
  }"
```

첫 PRE_OPEN 실행에서 주식수 적용을 확인한 뒤 가격·시총·현금 계획을
생성·예약한다. 가격 계획 생성 전에 주식수 적용을 우회하지 않는다.

```bash
curl -sS -X POST \
  http://localhost:20481/internal/stock-batch/v1/jobs/corporate-actions/run

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/price-capital-rebase-plans" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data '{
    "changeReason": "Apply exact tick prices, market cap, and cohort AUM"
  }'

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/price-capital-rebase-plans/${PRICE_PLAN_ID}/schedule" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"effectiveBusinessDate\": \"${PREPARING_BUSINESS_DATE}\",
    \"expectedSourceStateVersion\": ${EXPECTED_SOURCE_STATE_VERSION}
  }"
```

가격·시총 계획을 source로 LP 8개와 기관 4개×8종목의 기준 거래량,
주문 상한, 목표 재고, 손실한도, mandate를 다시 계산한다. 생성은 DRAFT
journal만 쓰며 활성 정책은 바꾸지 않는다.

```bash
curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/role-capacity-plans" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"priceCapitalRebasePlanId\": ${PRICE_PLAN_ID},
    \"changeReason\": \"Rebase LP and institution capacity to the exact scaled market\"
  }"

curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/role-capacity-plans/${ROLE_PLAN_ID}/schedule" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"effectiveBusinessDate\": \"${PREPARING_BUSINESS_DATE}\",
    \"expectedSourceStateVersion\": ${EXPECTED_SOURCE_STATE_VERSION}
  }"
```

주식수 계획이 `APPLIED`, 가격·시총과 역할 운용한도 계획이 같은 적용일의
`SCHEDULED`임을 각 GET API로 다시 확인한 뒤 세 plan id를 시장계약에
고정한다.

```bash
curl -sS -X POST \
  "http://localhost:20480/api/stock/v1/markets/admin/scaled-market/contracts/${CONTRACT_VERSION}/schedule" \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"effectiveBusinessDate\": \"${PREPARING_BUSINESS_DATE}\",
    \"shareRebasePlanId\": ${SHARE_PLAN_ID},
    \"priceCapitalRebasePlanId\": ${PRICE_PLAN_ID},
    \"roleCapacityPlanId\": ${ROLE_PLAN_ID},
    \"changeReason\": \"Pin the exact share, price, capitalization, AUM, and role capacity plans\"
  }"
```

세 계획 예약 뒤 PRE_OPEN을 재실행하면 가격·현금 적용, 역할 운용한도 적용,
시장계약 활성화, 최종 readiness가 순서대로 통과해야 한다. 관리자 화면에서는
`/admin/market/scaled-market`에서 같은 순서와 고정 plan id를 확인한다.

활성 계약과 V4로 완료된 첫 장의 불변 calibration basis 확인:

```bash
curl -sS \
  http://localhost:20480/api/stock/v1/markets/auto-market/v4/operations \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}"
```

응답의 `calibrationReadiness.nextRevisionAllowed=true`와
`basisCloseRunId`, `basisBusinessDate`, `contractVersion`,
`activePolicyVersion`을 확인한 뒤 다음 거래일 정책을 예약한다. calibration
필드는 하나 이상을 함께 바꿀 수 있지만 kernel 필드는 계속 불변이며, 요청에
포함한 나머지 값은 응답의 현재 active policy와 동일하게 복사한다. 아래는
`directionalUrgencyScale` 한 값을 바꾸는 최소 예시다.

```bash
curl -sS -X POST \
  http://localhost:20480/api/stock/v1/markets/auto-market/v4/policies/scheduled \
  -H "Authorization: Bearer ${STOCK_ADMIN_TOKEN}" \
  -H "Content-Type: application/json" \
  --data "{
    \"effectiveTradeDate\": \"${NEXT_BUSINESS_DATE}\",
    \"changeReason\": \"Change an auditable V4 calibration bundle from a completed immutable basis\",
    \"basisCloseRunId\": ${BASIS_CLOSE_RUN_ID},
    \"basisBusinessDate\": \"${BASIS_BUSINESS_DATE}\",
    \"basisContractVersion\": ${CONTRACT_VERSION},
    \"basisPolicyVersion\": ${ACTIVE_POLICY_VERSION},
    \"executionIntercept\": -0.35,
    \"signalSensitivity\": 1.70,
    \"fatigueSensitivity\": 1.15,
    \"fatigueHalfLifeSeconds\": 2700.0,
    \"reentryTauSeconds\": 180.0,
    \"ordinaryQuantityGamma\": 3.0,
    \"rareOrderProbability\": 0.025,
    \"attentionScale\": 1.0,
    \"executionInterceptOffset\": 0.0,
    \"followThroughScale\": 1.0,
    \"ordinaryChildNotionalRate\": 0.0,
    \"rareChildNotionalRate\": 0.0,
    \"directionalUrgencyScale\": 0.25,
    \"maxAttentionEventsPerSession\": 0.0
  }"
```

### 10.9 MySQL migration

확정 파일:

1. `db/ddl/stock_eod_runtime_contract_alter.sql`
2. `db/ddl/stock_market_reference_volume_snapshot_alter.sql`
3. `db/ddl/stock_auto_participant_v4_cutover_alter.sql`
4. `db/ddl/stock_auto_participant_v4_runtime_failure_alter.sql`
5. `db/ddl/stock_auto_participant_v4_calibration_snapshot_alter.sql`
6. `db/ddl/stock_scaled_market_v4_foundation_alter.sql`
7. `db/ddl/stock_scaled_market_symbol_staging_alter.sql`
8. `db/ddl/stock_scaled_market_symbol_maturity_alter.sql`
9. `db/ddl/stock_scaled_market_rebase_plan_alter.sql`
10. `db/ddl/stock_scaled_market_contract_activation_alter.sql`
11. `db/ddl/stock_liquidity_provider_adaptive_execution_alter.sql`
12. `db/ddl/stock_scaled_market_role_capacity_alter.sql`
13. `db/ddl/stock_institution_participation_contract_alter.sql`
14. `db/ddl/stock_scaled_market_role_redistribution_alter.sql`
15. `db/ddl/stock_underwriter_distribution_checkpoint_alter.sql`
16. `db/ddl/stock_scaled_market_liquidity_distribution_alter.sql`
17. `db/maintenance/stock_scaled_market_v4_contract_seed.sql`

마지막 파일은 DRAFT 계약만 저장하고 실행 시장을 바꾸지 않는다.
운영 적용 전에는 다음 순서를 지킨다.

필수 원칙:

1. schema preflight
2. data preflight
3. 서비스 쓰기 중지
4. alter 적용
5. schema postflight
6. data reconciliation
7. 같은 alter NO-OP 재실행
8. 서비스 시작
9. readiness 확인

운영 스키마와 분리된 MySQL 8 검증은 루트 스크립트로 실행한다.
스크립트는 `STOCK_V4_VERIFY_...` 형식만 허용하고, 같은 이름의 스키마가
이미 있으면 덮어쓰거나 삭제하지 않는다. 실행이 직접 생성한 임시 스키마만
종료 시 제거한다. canonical 스키마 위에 V3 ACTIVE fixture를 만든 뒤
V3→V4 cut-over, 위 12개 alter, DRAFT seed를 두 번 적용하고 아래를
자동 대사한다.

- DEMO001~007의 정확한 재조정 발행주식수·가격·시총·거래량
- DEMO008 준비상장 source와 최종 target
- 8종목 합계 `577,289,815주 / 402,369,898 유통주 /
  44.594조원 / 3,699,844주`
- 150 실행계정 / 15,000 대표인구 / 가중치 100 / 자동참여자 목표 AUM
- V3 정책 RETIRED·disabled와 중립 V4 DRAFT 단일성
- V4-only 프로필·재생성 가능 schedule
- calibration snapshot 표·unique index·활성계정/상태 identity 컬럼
- 적용 전후 `stock_order`·`stock_execution` 인덱스 지문 불변

```bash
read -r -s STOCK_MYSQL_PASSWORD
export STOCK_MYSQL_PASSWORD
export STOCK_MYSQL_HOST='<isolated-mysql-host>'
export STOCK_MYSQL_PORT='3306'
export STOCK_MYSQL_USER='<isolated-mysql-user>'
export STOCK_MYSQL_VERIFY_SCHEMA="STOCK_V4_VERIFY_$(date +%Y%m%d_%H%M%S)"
bash scripts/verify-stock-v4-mysql-migration.sh
unset STOCK_MYSQL_PASSWORD STOCK_MYSQL_HOST STOCK_MYSQL_PORT \
  STOCK_MYSQL_USER STOCK_MYSQL_VERIFY_SCHEMA
```

이 검증은 schema migration과 수치 계약의 멱등성 증거다. 동일 2월 9일
원장의 동시성·실체결 replay를 대신하지 않는다.

### 10.10 재생·부하

먼저 운영 스키마를 읽기 전용 일관 스냅샷으로 추출한다. 스크립트는
close run 259와 시장 합계를 다시 대사하고, 실제 사용자키·표시명·복구값을
artifact에 넣지 않는다. 출력 디렉터리가 이미 있으면 덮어쓰지 않는다.

```bash
read -r -s STOCK_MYSQL_PASSWORD
export STOCK_MYSQL_PASSWORD
export STOCK_MYSQL_HOST='<source-mysql-host>'
export STOCK_MYSQL_PORT='3306'
export STOCK_MYSQL_USER='<read-only-or-source-user>'
export STOCK_MYSQL_SOURCE_SCHEMA='STOCK_SERVICE'
export STOCK_V4_EXPORT_RUN_ID='2027-02-09_manual1'
bash scripts/export-stock-v4-baseline-readonly.sh
node scripts/verify-stock-v4-baseline-artifact.mjs \
  "artifacts/stock-v4-baseline/${STOCK_V4_EXPORT_RUN_ID}"
unset STOCK_MYSQL_PASSWORD STOCK_MYSQL_HOST STOCK_MYSQL_PORT \
  STOCK_MYSQL_USER STOCK_MYSQL_SOURCE_SCHEMA STOCK_V4_EXPORT_RUN_ID
```

artifact는 다음 두 값을 모두 보존한다.

- 원본 `stock_holding_snapshot.reserved_quantity`: 장마감 취소 전 감사값
- 재생 `reservedQuantity=0`: 완료 장 bulk cancel 뒤 share rebase가 시작할
  실제 상태

현금은 현재 계좌값이 아니라 같은 close run의 `post_cancel_cash`를 사용한다.
이 변환은 재생 편의를 위한 가상이 아니라 장마감 계약의 전후 상태를
명시적으로 분리한 것이다.

다음으로 같은 artifact를 격리 schema에 넣어 canonical 현재 상태를
재구성한다. loader는 `local_infile`을 켜지 않고 검증된 TSV를 UTF-8
hex INSERT로 바꾼다. 이미 존재하는 schema는 덮어쓰지 않으며 이름이
`STOCK_V4_REPLAY_...`인 격리 schema만 허용한다.

```bash
export STOCK_MYSQL_REPLAY_SCHEMA="STOCK_V4_REPLAY_$(date +%Y%m%d_%H%M%S)"
export STOCK_V4_BASELINE_ARTIFACT=\
"artifacts/stock-v4-baseline/${STOCK_V4_EXPORT_RUN_ID}"
bash scripts/prepare-stock-v4-replay-schema.sh
bash scripts/materialize-stock-v4-replay-baseline.sh
bash scripts/verify-stock-v4-replay-migration.sh
export STOCK_MYSQL_REPLAY_BATCH_SCHEMA=\
"STOCK_V4_REPLAY_BATCH_$(date +%Y%m%d_%H%M%S)"
bash scripts/prepare-stock-v4-replay-batch-metadata.sh
read -r -s STOCK_BATCH_INTERNAL_TOKEN
export STOCK_BATCH_INTERNAL_TOKEN
bash scripts/run-stock-v4-replay-back.sh --check-only
bash scripts/run-stock-v4-replay-batch.sh --check-only
bash scripts/run-stock-v4-replay-batch.sh
unset STOCK_MYSQL_PASSWORD STOCK_MYSQL_HOST STOCK_MYSQL_PORT \
  STOCK_MYSQL_USER STOCK_MYSQL_REPLAY_SCHEMA \
  STOCK_MYSQL_REPLAY_BATCH_SCHEMA STOCK_V4_BASELINE_ARTIFACT \
  STOCK_BATCH_INTERNAL_TOKEN
```

열 스크립트의 경계는 다음과 같다.

1. `prepare-stock-v4-replay-schema.sh`: canonical DDL과 artifact 7,370행을
   staging table에 적재하고 29개 section 지문을 검사한다.
2. `materialize-stock-v4-replay-baseline.sh`: 익명 계좌·보유·종목·정책·
   주문·체결·intent뿐 아니라 현금흐름·기업행동/권리·역할 전이·배정·
   기준거래량·일별상태·주문전략 출처까지 2월 9일 완료 장 상태로
   재구성한다. current holding 예약수량은 0, immutable snapshot
   예약수량은 59,203주다.
3. `verify-stock-v4-replay-migration.sh`: 실제 799개 주문과 130개 체결이
   있는 상태에서 12개 V4 migration과 DRAFT target seed를 두 번 적용한다.
   기존 경제 원장과 hot-table index 지문 불변, 8종목 정확 합계,
   V3 실행 가능 정책 0건을 검사한다.
4. `prepare-stock-v4-replay-batch-metadata.sh`: 이름이
   `STOCK_V4_REPLAY_BATCH_...`인 새 schema에 Spring Batch 6 메타데이터
   10개 표와 `0|0|0` 시퀀스를 만든다. 기존 schema를 덮어쓰지 않고 공유
   `STOCK_BATCH_METADATA`를 조회하거나 변경하지 않는다.
5. `run-stock-v4-replay-batch.sh`: 업무·메타데이터 두 격리 schema의
   존재와 분리를 검사하고, 전역 scheduler·시뮬레이션 clock·signal
   polling·모든 개별 자동 job을 끈 수동 API 전용 batch를 기동한다.
   `--check-only`는 기동 없이 같은 preflight만 수행한다.
   `--checkpoint-trading`은 별도 승인값이 있을 때 clock start/heartbeat만
   예약 실행하고 모든 business job은 계속 수동 API 전용으로 둔다.
6. `run-stock-v4-replay-back.sh`: master와 slave pool을 모두 같은 격리
   business schema로 강제하고 운영 `STOCK_SERVICE`, Eureka, Redis 가격
   listener를 배제한 clock/admin API를 기동한다.
7. `run-stock-v4-underwriter-checkpoint-day.sh`: 정규장에 활성화된 인수
   checkpoint 한 거래일을 공식 주문·수동 batch API만으로 채우며, MySQL은
   단일 공개 주문·정확 체결·일일 gate·보유/예약 대사용 SELECT에만 사용한다.
8. `run-stock-v4-eod-to-next-open.sh`: 완료된 한 거래일을 공식 clock action과
   EOD coordinator로 다음 개장까지 승격하고 각 phase의 post-state를 검증한다.
9. `run-stock-v4-underwriter-checkpoint-to-completion.sh`: 새 수치 목표를
   예약하지 않고 현재 `SCHEDULED` 또는 `ACTIVE`인 checkpoint 한 개만 대상으로
   7번과 8번을 거래일별로 반복한다. 계약이 다시 `ALLOCATED`, 정책이
   `RETIRED`가 되는 즉시 종료하므로 25→50처럼 서로 다른 수치 단계를 한
   실행에 합치지 않는다.
10. `calculate-stock-v4-replay-checkpoint-cash-floor.sh`: 현재
    `ACTIVE` 또는 다음 `SCHEDULED` checkpoint 한 개만 선택해 남은 수량을
    일일 제출한도 안에서 다시 단일 주문한도로 분할한다. 각 주문마다
    KRX 동적 호가단위로 다음 인수 SELL 가격을 만들고 실제 replay BUY
    지정가·일일 주문한도·가격제한폭을 검증한 뒤 모든 BUY 예약금액을
    합산한다. 단순 `총수량 ÷ 단일한도`나 `총수량 × 마지막 가격`을
    계산 근거로 사용하지 않는다.
11. `ensure-stock-v4-replay-counterparty-cash.sh`: 10번에서 계산한 보수적
    주문가격 경로로 계산한 보수적 구매력 하한과 상대계정 가용현금의 차액만
    공식 사용자 현금조정 API로 입금한다. 격리 schema, 정지된 정규장,
    수동참여자, 열린 BUY 예약 0, 정확한 현금 delta와 `ADMIN_DEPOSIT`
    감사행 1건을 모두 확인하며 DB 현금을 직접 수정하지 않는다.
12. `apply-stock-v4-replay-liquidity-distribution-migration.sh`: 역할 재배분
    원장과 주문 origin 연결을 격리 업무 schema에만 두 번 적용한다. 계획이
    이미 진행 중이어도 계획·source-order 행 수와 기존 경제 원장 지문이
    전후 동일해야 하므로 재실행이 감사행을 지우거나 0건으로 가정하지 않는다.
13. `run-stock-v4-liquidity-distribution-day.sh`: 열린 계획 한 건의 수동 SELL과
    전용 LP BUY를 child 2%·일일 10% 한도 안에서 실체결하고, 같은 종목의
    활성 인수 checkpoint가 0건인지 먼저 확인한다.
14. `run-stock-v4-liquidity-distribution-to-completion.sh`: 13번과 EOD 전환을
    거래일별로 교대 실행해 현재 계획 하나만 `COMPLETED`까지 보낸다. 다음
    종목 계획이나 다음 인수 checkpoint는 자동 생성하지 않는다.

완료 거래일을 다음 PRE_OPEN으로 전환해야 할 때만 명시적 승인과 함께
아래 모드를 사용한다. 주문·체결·LP·기관·인수·현금흐름·clock scheduler는
계속 꺼 두고 EOD prefix/suffix만 켠다. 가격 준비는 `replay-fixed`를
사용해 숫자를 움직이지 않으며, 정규장 자동 queue reconcile은 끄고
coordinator의 PRE_OPEN strict replacement만 허용한다.

```bash
export STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES
bash scripts/run-stock-v4-replay-batch.sh --check-only --eod-transition
bash scripts/run-stock-v4-replay-batch.sh --eod-transition
unset STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION
```

정규장 인수 checkpoint의 실제 주문·체결을 실행할 때만 다음 모드를
사용한다. 자동 인수·자동 체결·LP·기관·자동참여자·signal·시장데이터·
현금흐름·장마감은 모두 꺼져 있고 시계 heartbeat만 동작한다.

```bash
export STOCK_V4_REPLAY_ALLOW_CHECKPOINT_TRADING=YES
bash scripts/run-stock-v4-replay-batch.sh \
  --check-only --checkpoint-trading
bash scripts/run-stock-v4-replay-batch.sh --checkpoint-trading
unset STOCK_V4_REPLAY_ALLOW_CHECKPOINT_TRADING
```

batch 기동 뒤 한 인수 tranche는 다음 순서로만 실행한다. 내부 token은
환경변수에서 헤더로 전달하고 출력·문서·git에 저장하지 않는다.

```bash
curl -sS -X DELETE \
  -H 'X-User-Key: REPLAY_D4_COUNTERPARTY_01' \
  -H 'X-User-Role: USER' \
  "http://127.0.0.1:30490/api/stock/v1/orders/${OPEN_COUNTERPARTY_BUY_ORDER_ID}"

curl -sS -X POST \
  -H "X-Internal-Token: ${STOCK_BATCH_INTERNAL_TOKEN}" \
  http://127.0.0.1:30492/internal/stock-batch/v1/jobs/issue-underwriter-market/run

# 생성된 ISSUE_UNDERWRITER SELL의 limit_price보다 한 tick 높은 새 BUY를
# 같은 counterparty로 제출한 직후 아래 체결 작업을 정확히 한 번 호출한다.
curl -sS -X POST \
  -H "X-Internal-Token: ${STOCK_BATCH_INTERNAL_TOKEN}" \
  http://127.0.0.1:30492/internal/stock-batch/v1/jobs/order-book-execution/run
```

tranche마다 인수 SELL 체결수량, 양쪽 execution 2행, 인수 보유감소,
counterparty 보유증가, 양쪽 현금, 일별 제출량, 열린 주문·예약을 조회한다.
TTL 만료 주문은 먼저 인수 작업을 한 번 호출해 `TTL_EXPIRED`로 취소하고,
다음 호출에서만 대체 주문을 생성한다. 취소된 제출량을 checkpoint 진척으로
간주하지 않는다.

반복 거래일은 수동 주문 ID 복사를 피하기 위해 아래 검증형 runner를
우선한다. 이 runner는 replay schema를 SELECT만 하고, 모든 변경은 위와 같은
공식 주문·배치 API로 수행한다. 실행 시계가 정규장·running이고
`activeBusinessDate`가 일치하는지, 현재 계약/policy가
`STABILIZING/ACTIVE`인지, 종목에 인수 SELL 한 건만 열려 있는지 확인한다.
각 SELL 잔량과 같은 수량의 한 tick 높은 counterparty BUY를 제출해 잔여
대량 BUY를 만들지 않으며, 양쪽 `FILLED`, 일일 gate, 인수 보유·예약과 열린
주문 0건을 매일 검증한다. BUY 제출 직전에는 상대계정 현금에서 모든 열린
BUY 예약현금을 차감한 가용현금과 이번 tranche 필요금액을 비교한다. 부족하면
주문을 제출하지 않고 잔액·가용액·필요액·부족액을 출력해 fail-close한다.
거래량 목표를 현금 부족 상태에서 주문 실패나 미체결 증가로 대신 채우지 않는다.

```bash
export STOCK_V4_REPLAY_BATCH_URL='http://127.0.0.1:30492'
export STOCK_V4_REPLAY_CONTRACT_ID='4'
export STOCK_V4_REPLAY_COUNTERPARTY_USER_KEY='REPLAY_D4_COUNTERPARTY_01'
export STOCK_V4_REPLAY_ALLOW_CHECKPOINT_DAY=YES
bash scripts/run-stock-v4-underwriter-checkpoint-day.sh
unset STOCK_V4_REPLAY_BATCH_URL STOCK_V4_REPLAY_CONTRACT_ID \
  STOCK_V4_REPLAY_COUNTERPARTY_USER_KEY \
  STOCK_V4_REPLAY_ALLOW_CHECKPOINT_DAY
```

한 checkpoint를 예약한 뒤 필요한 여러 거래일을 끝까지 반복할 때는 아래
오케스트레이터를 사용한다. `--check-only`는 계약·시계·격리 schema만 확인하고
변경하지 않는다. 실제 모드는 checkpoint batch와 EOD batch를 동시에 띄우지
않고 매 거래일 교대로 기동한다.

```bash
export STOCK_V4_REPLAY_ALLOW_CHECKPOINT_COMPLETION=YES
bash scripts/run-stock-v4-underwriter-checkpoint-to-completion.sh --check-only
bash scripts/run-stock-v4-underwriter-checkpoint-to-completion.sh
unset STOCK_V4_REPLAY_ALLOW_CHECKPOINT_COMPLETION
```

다음 checkpoint를 예약한 직후 실제 거래를 시작하기 전에는 먼저 아래
계산기를 실행한다. 계산기는 일별 제출한도 때문에 생기는 마지막 짧은
주문까지 포함해 주문별 BUY 예약금액을 합산한다. 출력의
`requiredAvailableCash`보다 가용현금이 부족할 때만 정확한 차액을 보충한다.
두 replay batch의 인수 제출률·단일 주문률·일일 주문수는 계산기와 같은
`STOCK_V4_REPLAY_UNDERWRITER_*` 값으로 고정한다.

```bash
export STOCK_V4_REPLAY_CONTRACT_ID='<isolated replay contract id>'
bash scripts/calculate-stock-v4-replay-checkpoint-cash-floor.sh

export STOCK_V4_REPLAY_COUNTERPARTY_USER_KEY='<isolated replay user key>'
export STOCK_V4_REPLAY_REQUIRED_AVAILABLE_CASH='<requiredAvailableCash output>'
export STOCK_V4_REPLAY_ALLOW_COUNTERPARTY_FUNDING=YES
bash scripts/ensure-stock-v4-replay-counterparty-cash.sh
unset STOCK_V4_REPLAY_ALLOW_COUNTERPARTY_FUNDING
unset STOCK_V4_REPLAY_REQUIRED_AVAILABLE_CASH
```

`STOCK_MYSQL_HOST`, `STOCK_MYSQL_PORT`, `STOCK_MYSQL_USER`,
`STOCK_MYSQL_PASSWORD`, `STOCK_MYSQL_REPLAY_SCHEMA`,
`STOCK_MYSQL_REPLAY_BATCH_SCHEMA`,
`STOCK_BATCH_INTERNAL_TOKEN`은 앞서 격리 back/batch를 기동한 동일 환경값을
사용한다. 운영 schema 이름, 정지 시계, 다른 공개 주문 또는 다른
checkpoint-day runner가 감지되면 실행하지 않는다.

최초 V4가 없는 상태에서 PRE_OPEN coordinator가 fail-close한 경우에는
백엔드 격리 포트와 실패 cycle id를 확인한 뒤 아래 공식 API만 사용한다.

```bash
curl -sS -X POST \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  -H 'Content-Type: application/json' \
  --data '{"effectiveTradeDate":"2027-02-11","changeReason":"isolated replay neutral V4 cutover"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/auto-market/v4/policies/neutral-cutover

curl -sS -X POST \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  http://127.0.0.1:30490/api/stock/v1/markets/batch-jobs/eod/cycles/444/retry
```

두 명령 전후에 주문·체결·보유·현금·발행주식·시총 경제 지문이 같아야
한다. V4 정책 상태와 D4 유통분산 정책 활성화만 허용된 변화다.

이 단계까지는 replay schema의 구조·원장·목표계약 검증이다. 실제
DEMO008 주문·체결 lifecycle과 MySQL 동시성 A/B runner는 아직 남아 있다.
운영 schema를 replay 대상으로 사용하지 않는다.

필수 비교:

- 제출 주문수·금액
- BUY 한쪽 체결수·수량·금액
- 종목별 거래량/발행주식
- 취소율
- intent terminal 대사
- 주문/체결 TPS, p50, p95, p99
- commit latency, lock wait, deadlock

## 11. 단계별 완료 증거

| 단계 | 코드 | 테스트 | DB | 실행 결과 | 상태 |
|---|---|---|---|---|---|
| 0 EOD intent | 구현 완료 | focused·전체 batch 통과 | 기존 결함 확인 | MySQL EOD replay 대기 | `IN_PROGRESS` |
| 1 관찰/목표 거래량 | 코드·DDL·조회 API 구현 | focused 통과 | 격리 MySQL alter 2회 통과 | 운영 적용·다음 EOD 대기 | `IN_PROGRESS` |
| 2 V4 정책 | V4 runtime·27 profile·29 thought·V3 실행코드 제거·다중 calibration 변경목록 감사 | focused·전체 back/batch·front 통과, 다중 변경·NO-OP 거부 focused 통과 | 2월 9일 실제 익명 원장 위 V4 migration 2회, V3 실행 가능 0/V4 중립 DRAFT 1 통과, 운영은 아직 V3 | 운영 cut-over·첫 완료장 대기 | `IN_PROGRESS` |
| 3 유통분산 | 절대 checkpoint·실체결 진척·부분 완료 ALLOCATED 복귀·최종 0주 COMPLETED·checkpoint별 명시적 공급능력 고정·장전 이론 capacity gate·격리 checkpoint-trading 실행모드·연속 checkpoint의 RETIRED 이전 정책 허용·단일 checkpoint 완료 오케스트레이터·역할 재고분산 원장 구현 | back/batch focused 통과, 연속 checkpoint·완료 라이프사이클·당일 close 강제·인수공급 중복차단 회귀 통과 | CODEX5에서 DEMO004~007과 DEMO008의 5→10→25→50→75→100% 실제 BUY/SELL 분산 완료, 인수계정 잔량·열린 주문·예약수량 0 | 2027-09-29 장마감 뒤 DEMO001~008 모두 `MATURE`, 분산율 1.0 | `COMPLETED` |
| 4 성숙 8종목 | DEMO008 소규모 3개 source 수치·상장 전 저장 차단·성숙 전 재대사·한 거래일 한 종목 MATURE journal/API 구현 | listing/maturity/rebase/DDL back focused 및 현재 거래일 close 강제 테스트 통과 | 2월 9일 불변 기준선으로 만든 격리 replay에서 DEMO001~008 모두 MATURE, 열린 유동성 분산 계획 0 | 8종목 계약 활성화 게이트 통과 | `COMPLETED` |
| 5 발행주식 | preview·DRAFT journal·예약·장전 원자 적용·readiness 차단 구현 | back/batch focused 통과 | 격리 replay 실제 instrument·holding 원장에 8종목 577,289,815주/유통 402,369,898주 적용, 기존 7종목 505,128,588주, 보유합계 불일치 0 | plan 1 `APPLIED`, 종목별·합계 잔여 부족분 0 | `COMPLETED` |
| 6 가격·시총·현금 | 가격·평균단가·계좌현금·cohort AUM journal/예약/원자 적용/rollback 구현 | back/batch focused 통과 | 격리 replay 실제 price·holding average price·account cash 원장에 44.594조원/총 AUM 72.604712조원 적용, cash-flow 162건, 불일치 0 | plan 2 `APPLIED`, 기존 7종목 시총 39.023153조원과 8종목 합계 독립 대사 | `COMPLETED` |
| 7 역할 운용한도 | LP 8개 기준량/재고/위험과 기관 4개×8종목 mandate, 격리 bulk 실체결, 후속 계획의 기관 전용 수취·정책비율 고정 구현 | capacity·rollback·일반/일괄 실체결·최종현금·기관 전용 계획 focused 통과 | CODEX6 plan 4에서 LP 초과재고 173,137,595주를 기관 4개에 20 pair 실제 체결로 이전, 보유·현금·한도 불일치 0 | 자동참여자 AUM 불변, 기관별 실제 주식비중이 각 max 이하, LP 예약·미체결 0 | `COMPLETED` |
| 8 대표계약 | population 계약·정확한 share/price/role plan 고정·PRE_OPEN 원자 활성화 구현 | schedule/activation/readiness와 사후 정상매매 허용 focused 통과 | 계약 1 `ACTIVE`; 실행계정 150/대표 15,000/가중치 100, V3 live 0/V4 active 1 | 2027-10-20 06:00 개장, 8종목·주식수·시총·목표거래량과 완료 role plan 정확 대사 | `COMPLETED` |
| 9 종목별 거래량 | 8종목 불변 목표·우선순위·장마감 종목별 실제/gap snapshot·활성 엔진 계정 identity 대사 구현 | 합계 3,699,844주·population 비증폭·same/new close run 멱등·계정 교체 탐지 focused 및 전체 back/batch/front 통과 | CODEX6 policy 2 두 장은 450,128주/161.2607241억원, 419,838주/122.0924711억원이지만 기관 4개가 replay 원장 ID 충돌로 정지돼 V4·LP 기준선으로만 보존 | 기관 복구 뒤 policy 4의 첫 완전 시장 장을 새 기준으로 측정 중 | `IN_PROGRESS` |
| 10~17 V4 유동성 | 완료 basis·kernel 불변·다중 calibration 변경목록 감사 | 다중 변경·NO-OP 거부, 기관 과거 origin 격리·정책 재활성화 focused 통과 | policy 3은 10월 22일 964,575주가 DEMO002 97.93%에 편중되고 10월 23일은 76,341주로 재현되지 않아 기각, policy 4에서 urgency 0.0 복귀 | 기관 4개 policy v5 재활성화 뒤 주문 생성률·가격 교차·child notional·분산 용량의 정합성 묶음 설계 | `IN_PROGRESS` |

## 12. 작업 로그

### 2026-07-31 — 기준선 고정

- 첨부 요구사항 원문 확인
- 세 저장소 기준 commit 확인
- 2027-02-09 full-market EOD `COMPLETED` 확인
- 7종목, 24,108주, 282,128,590원, 시총 333,820,000,000원 확인
- EOD 완료 뒤 intent 13개가 terminal child와 open 54,283주를 남기는 P0 결함 확인
- active policy version 1이 V3 Stage 0 JSON인 것을 확인
- 기준선 측정 중 DB와 코드는 수정하지 않음

### 2026-07-31 — 단계 0 코드 수정

- captured-order 일괄취소 뒤 parent intent child 동기화 추가
- direct symbol 일괄취소에도 같은 동기화 추가
- 미체결 target은 `remaining_quantity`로 복귀하고 fully filled parent만
  `COMPLETED`가 되는 기존 intent 계약 유지
- `MarketCloseRolloverServiceUnitTest`,
  `AutoParticipantOrderIntentServiceTest` focused test 통과
- stock-batch 전체 테스트 1,172개 통과, failures/errors/skipped 0
- DB 데이터는 수정하지 않음

### 2026-07-31 — 단계 1 기반 계약과 DRAFT 목표

- `stock_market_business_state`의 실제 canonical key가 `DEFAULT`임을
  코드와 운영 DB에서 재확인하고 신규 resolver 조인도 `DEFAULT`로 통일
- 최근 20일 평균 대신 거래일 이전 최신 완료 full-market 시장 거래량
  `execution_quantity` 한 건 사용
- 관찰 거래량·관찰일과 외부 목표 거래량·계약 버전을 별도 컬럼으로 저장
- 시장계약, 종목별 목표, 150/15,000 대표계약 canonical/H2 DDL 추가
- `GET /api/stock/v1/markets/admin/scaled-market/overview`와
  계약 합계 reconciliation 추가
- 2027-02-09 enabled 자동참여자 AUM을 119,819,823,490원으로 재대사
- 합계가 정확한 8종목 DRAFT seed와 유효 KOSPI tick 가격 확정
- back 계약 조회 및 batch reference-volume focused test 통과
- Docker daemon 부재로 Testcontainers `mysqlTest`는 초기화 실패
- 대체 격리 MySQL 스키마에서 foundation alter와 DRAFT seed를 각각
  2회 적용해 멱등성, 8개 목표, 발행주식, 시총, 거래량, 가중치, tick 대사 통과
- 검증용 스키마 삭제, 운영 DB는 변경하지 않음

### 2026-07-31 — V4 전환과 유통 checkpoint 기반

- V3 scheduler, kernel, profile runtime 소스를 삭제하고 V4 runtime만 연결
- 과거 V3 주문·정책 문자열은 감사·migration 호환을 위해서만 유지
- 27개 V4 프로필이 공통 weighted-sum 대신 필요한 인간 thought 모듈을
  명시적으로 조합하도록 분리
- V4 policy, scheduler, decision trace, 주문 snapshot, retry 경로 연결
- 최초 V4는 neutral snapshot만 허용한다. 초기 구현은 이후 revision에서
  calibration 레버 하나만 허용했으나, 상호 의존 정책 묶음을 허용하라는
  후속 요구에 따라 한 개 이상 변경과 전체 필드 감사 방식으로 전환
- 일반 child notional을 희귀 child notional보다 먼저 단독 활성화할 수 있게
  back validation, batch policy, safe quantity 계산을 통일
- 인수계정 분산은 제출량이 아니라 실제 체결량으로 진척을 계산
- D4~D7 분산 checkpoint를 0.5→5→10→25→50→75→100% 절대 목표로 고정
- 목표 미달 관찰창은 거짓 완료하지 않고 취소 후 ALLOCATED로 되돌려 재예약
- 운영 DB는 읽기 전용으로 재측정했고 V4 schema/정책은 아직 적용하지 않음

### 2026-07-31 — 기존 종목 rebase 요구 반영

- 기존 DEMO001~007의 절대 발행주식·가격·시총을 고정하지 않도록 계약 명시
- 기존 7종목 목표 발행주식 합계 505,128,588주와 신규 DEMO008
  72,161,227주를 합쳐 577,289,815주로 확정
- 기존 보유자 비례배분, remainder 결정 규칙, 비유통 보관, 과거 이력 보존,
  역할별 현금/AUM 보정 원칙을 단계 5~6에 추가
- live 순서를 유통분산 → 성숙종목/DEMO008 준비 → 발행주식 → 가격·시총·현금
  → 대표계약 → 종목별 유동성 → V4 레버로 교정
- 운영 DB는 변경하지 않음

### 2026-07-31 — 기존 종목 주식수 rebase 실행 경로

- 계약에 `baseline_close_run_id=259`, `baseline_business_date=2027-02-09`를
  고정하고 현재 원장과 목표의 종목별 gap을 반환하는 preview API 구현
- 기존 DEMO001~007과 준비된 DEMO008의 종목/계좌별 source·target을
  보존하는 3개 rebase journal table과 멱등 alter 추가
- 유통/비유통 bucket별 largest-remainder 배분과 `account_id` tie-break 구현
- DRAFT 생성은 DB 시장수치를 바꾸지 않고 총 target holding 합계만 검증
- 예약 시 준비 중인 다음 영업일, source state version, 종목 구조,
  계좌별 수량·예약수량·평균단가·bucket을 모두 재검증
- 장전 security-transform flow에 원자 적용 단계를 연결하고 실패 시 전체
  rollback과 `FAILED` 감사상태 기록
- 적용 뒤 종목별 발행주식=보유합계, 비유통주식=lockup 보유, 예약수량=0,
  전체 발행주식=계약 목표를 재검증
- 주식수만 적용된 DRAFT 계약은 `SCALED_MARKET_REBASE` readiness로
  개장을 차단해 낡은 LP·기관·거래량 정책이 실행되지 않게 함
- back 계획/예약/API 계약 테스트와 batch 성공/실패/flow/readiness focused
  테스트 통과
- 운영 DB는 변경하지 않음

### 2026-07-31 — 가격·시총·계약 활성화와 관리자 제어

- 기존 DEMO001~007과 소규모 준비상장 DEMO008 모두를 목표 발행주식수와
  목표 시총에 재배분하도록 share/price 계획을 분리
- 가격, 전일종가, 초기값, tick, 보유 평균단가, 계좌 현금과
  `SCALED_MARKET_REBASE` 원장을 한 트랜잭션에서 적용하고 실패 시 rollback
- 계약 예약 시 최종 `SHARE_STRUCTURE`와 `PRICE_CAPITAL` plan id를 고정
- PRE_OPEN에서 두 plan의 `APPLIED`, 8종목별 주식수·가격·시총·보유합계,
  150/15,000 대표계약, 자동참여자 AUM, V4 단일 실행정책을 재대사
- 일부 적용 계약, 기한이 지난 SCHEDULED 계약, 활성 계약과 고정 plan의
  불일치가 하나라도 있으면 최종 PRE_OPEN readiness 실패
- `/admin/market/scaled-market`에 완료장/목표/종목별 gap, 성숙,
  share plan, price plan, 계약 예약 제어 화면 추가
- 운영 DB는 변경하지 않음

### 2026-07-31 — LP·기관 역할 운용한도 rebase

- 발행주식·유통주식·가격·시총만 확대하고 과거 주문한도를 남기는 불일치를
  차단하도록 `MARKET_ROLE_CAPACITY`를 독립 rebase stage로 추가
- LP 8개는 종목별 목표 거래량, rebase 뒤 실제 보유 목표, 기존 재고밴드율,
  단일주문 참여율, NAV 대비 손실한도율을 source journal로 고정해 재계산
- 기관 4개는 목표 유통시총 비중의 largest-remainder로 8종목 weight 합계를
  정확히 1로 만들고 스타일별 3/5/8/10% 참여율을 명시
- DEMO008의 누락 기관 mandate는 적용 트랜잭션에서 생성하고 기존 7종목은
  source version을 검증한 뒤 갱신
- LP 8개, 기관 portfolio 4개, 기관 mandate 32개, 새 활성 정책 12개와
  구 정책 12개 은퇴를 적용 후 재대사
- 가격계획 적용 전에는 역할계획을 적용할 수 없고, 계약은 세 plan id를 모두
  고정하지 않으면 예약·활성화·PRE_OPEN을 통과할 수 없게 함
- 성공과 source NAV 변경 rollback focused test, 전체 back/batch test,
  프론트 contract/lint/build 통과
- 운영 DB는 변경하지 않음

### 2026-07-31 — DEMO008 준비상장 source 수치 고정

- 기준선에 없던 DEMO008이 임의 발행량·유통량·가격으로 생성된 뒤 최종
  목표의 잔여분을 떠안는 경로를 차단
- DRAFT 종목 목표에 준비상장 source
  `3,807,143주 / 1,903,571주 / 12,530원`을 함께 저장
- 일반 종목 생성 API가 같은 symbol의 DRAFT 축소시장 계약을 잠그고
  요청값 세 개를 저장 전에 정확히 대사하도록 구현
- rebase preview가 기존 7종목은 2027-02-09 기준선, DEMO008은 준비상장
  source 계약과 비교하도록 source 의미를 분리
- DEMO008 성숙 전환도 실제 발행주식·유통주식·초기가가 source 계약과
  다르면 차단하도록 구현
- canonical/H2 DDL과 멱등 staging alter, readiness, DTO, 관리자 수치·판정,
  migration/서비스 focused test를 함께 갱신
- 운영 DB는 변경하지 않음

### 2026-07-31 — 역할별 자본 수용력 기준선 보정

- 2월 9일 `stock_close_account_snapshot`을 다시 대조해 LP 7개가
  `settlement_target=false`이면서도 모두 `MATCHED`이고, 현금·보유주식
  합계 AUM 2,910.85863929억원을 가진 경제 역할임을 확인
- 가격·시총 계획이 `settlement_target=true`만 기준선으로 읽어 LP
  baseline AUM을 0원으로 만들던 오류를 수정
- 기준선 전체를 무차별 포함하지 않고 현재 `ACTIVE/DETACHED` 계정 ID와
  close run 259를 교차해, 현재 LP는 포함하고 이미 CLOSED인 과거
  인수계정은 제외하도록 변경
- `settlement_target=false` LP의 기준 AUM 100원이 시총 배율 4.4배를
  적용받아 목표 AUM·현금 440원이 되는 회귀 테스트 추가 및 통과
- 2월 9일 기존 7종목을 목표 주식수·가격으로 최대잔여 재배분한 역할별
  목표 보유가치는 자동참여자 6.542조원, LP 8.931조원, 수동참여자
  2.575조원, 기관 108.84억원, 인수 10.456조원, 보관 10.508조원
- 인수재고 분산 뒤 자동참여자 목표 보유가치가 계약 AUM 16.006조원을
  넘지 않도록 단계 3 및 share DRAFT의 선행 자본 수용력 게이트로 추가
- 운영 DB는 읽기 전용 트랜잭션으로만 측정했으며 변경하지 않음

### 2026-07-31 — share 적용 전 자본 수용력 게이트 구현

- share DRAFT 생성 전에 2월 9일 보유수량을 목표 주식수로 최대잔여
  배분하고 목표가격으로 평가해 역할별 목표 보유가치·AUM·현금여유를
  계산하도록 구현
- LP가 `settlement_target=false`여도 현재 경제계정 ID와 기준 close run을
  교차해 baseline AUM에 포함하고, 이미 종료된 과거 인수계정은 제외
- 역할별 target holding이 target AUM을 넘거나 source 현금·계정구성이
  바뀌면 DRAFT/schedule/apply를 각각 차단
- 배치 적용 직전에도 같은 자본계획을 잠그고 다시 계산하며 불일치 시 전체
  rollback 및 계획 `FAILED`
- 관리자 화면에 역할별 목표 보유가치/AUM/현금여유와 수용 가능 여부 추가
- back·batch 전체 테스트와 front contract/lint/build 통과
- 운영 DB는 변경하지 않음

### 2026-07-31 — V4 완료 장 보정 기준 구현

이 절은 당시 calibration read model 구현 기록이다. 대표가중치를 실제
주문경로에 제한적으로 연결한 후속 변경은 아래
`2027-10-25 정상 완료장과 target-flow 실행계약` 절이 현재 계약이다.

- 활성 1/100 계약 이후 완료된 full-market close run에서 BUY 한쪽
  `buy_quantity`와 `turnover_amount`를 읽어 목표와 실제를 분리
- 150명이 15,000명을 대표하는 `populationWeight=100`은 응답에 감사값으로
  노출하되 실제 주문·체결 수량에는 곱하지 않음
- 계약 종목별 목표 발행·유통주식, reference volume snapshot,
  완료 장 일봉을 대사하고 종목별 목표/실제/부족량/달성률/거래대금을 계산
- 활성 policy와 같은 버전의 일일 행동 상태가 엔진 참여자 수만큼 있고,
  V4 주문 metadata 위반이 0인 경우에만 다음 revision을 허용
- 다음 policy JSON에 변경 레버와 완료 장/계약/policy basis를 함께 보존하며
  stale basis 요청을 거부
- 관리 화면에 완료 장, 계약/policy, 150/15,000 계약, 총량 및 종목별 부족량,
  거래대금 범위, 구조·용량 대사를 추가
- 최초 구현의 관리자 polling 경로가 완료일 `stock_order`를 다시 집계하는
  문제를 발견하고, 무거운 집계를 `post-close-report-aggregation`의 종목
  일봉 다음 단일 step으로 이동
- 헤더 1건과 종목별 최대 8건을 canonical/H2/멱등 alter에 저장하고,
  관리자 조회·정책 예약은 이 bounded read model만 읽도록 변경
- 자동참여자 계정이 V4 metadata 없이 만든 주문과 orphan
  `AUTO_PARTICIPANT` 주문을 모두 계약 위반으로 잡아 다음 revision을 차단
- 같은 close run 재실행 멱등성, 대표인구 비증폭, snapshot 부재 fail-close,
  DDL 계약 focused test 통과
- 운영 DB는 변경하지 않음

### 2026-07-31 — 격리 MySQL V3→V4·수치 계약 멱등 검증

- Docker/Testcontainers를 사용할 수 없는 현재 환경에서도 운영
  `STOCK_SERVICE`를 건드리지 않도록
  `scripts/verify-stock-v4-mysql-migration.sh` 추가
- `STOCK_V4_VERIFY_...` 이름 강제, 기존 schema 덮어쓰기 금지, 이번 실행이
  만든 schema만 정리하는 fail-safe 적용
- canonical MySQL에 V3 ACTIVE 정책·V3 프로필 fixture를 만든 뒤 11개 alter와
  DRAFT seed를 2회 적용
- V3 1건 RETIRED/disabled, 비은퇴 V3 0건, 중립 V4 DRAFT 1건,
  V4 이외 프로필·schedule 0건 확인
- 기존 DEMO001~007과 DEMO008의 종목별 목표값, 8종목 합계
  `577,289,815주 / 402,369,898 유통주 / 44.594조원 / 3,699,844주`,
  가중치 합계 각각 1.00000000 확인
- `150 / 15,000 / 100`, 자동참여자 목표 AUM
  `16,006,366,331,295.49원` 확인
- `stock_order`·`stock_execution` 인덱스 105개 지문
  `cfc92d74...34bdad83`이 적용 전후 동일함을 확인
- calibration header/symbol table과 basis unique index 확인
- 구 calibration schema에서 `active_participant_count`,
  `participant_identity_mismatch_count`를 제거한 뒤 alter가 두 컬럼과
  강화된 CHECK를 복구하고 재적용되는 것까지 확인
- 검증 schema `STOCK_V4_VERIFY_20260731_CODEX3` 제거 완료
- 운영 DB는 변경하지 않음

### 2026-07-31 — V4 완료장 basis 정정·계정집합 대사 강화

- 같은 close run만 지우던 멱등 경로를 같은
  `simulation_trade_date + contract_version + policy_version`의 이전
  close run까지 잠그고 header/symbol을 함께 교체하도록 수정
- 정정 close run 701이 기존 run 700 basis를 잔존·unique 충돌 없이
  교체하는 H2 회귀 테스트 통과
- 상태 row 수만 150개면 통과하던 허점을 막고 실제 V4 reader의 활성
  계정집합과 일일 상태 account id·user key·profile을 양방향 대사
- 활성 계정 하나를 다른 계정으로 바꿔 row 수를 동일하게 유지해도
  identity mismatch 2건과 blocker가 기록되고 다음 revision이 차단되는
  회귀 테스트 통과
- 신규 수치를 canonical/H2/멱등 MySQL alter, schema readiness, bounded
  back API, 관리자 화면에 연결
- 구 컬럼 상태에서 격리 MySQL alter 2회, 기존 7종목·DEMO008 수치계약,
  hot-ledger index 지문 불변 검증 통과
- 운영 `stock_order` 약 283만 행에서 2027-02-09 ORDER_BOOK 하루 범위는
  기존 `idx_stock_order_market_created_status(market_type, created_at,
  status)` range scan으로 799행만 읽고 단순 대사형 EXPLAIN ANALYZE가
  약 29.4ms에 끝남을 읽기 전용으로 확인
- 운영에는 아직 `auto_decision_trace` 신규 컬럼이 없으므로 V4 metadata
  전체 식의 실제 시간은 격리 2월 9일 replay 뒤 다시 측정한다.
- 운영 DB는 변경하지 않음

### 2026-07-31 — 전체 소스 회귀와 V3 잔존 경계 재확인

- 백엔드 전체 테스트 787개, 배치 전체 테스트 1,130개가
  failures/errors/skipped 0으로 통과
- 프론트 `verify:contract`, lint, Next.js production build 통과
- 루트 initial-scope/profile verifier와 격리 MySQL 검증 스크립트
  `bash -n` 통과
- 루트·stock-back·stock-batch·stock-front 네 저장소
  `git diff --check` 통과
- 프론트와 신규 실행 소스에는 V3 panel·route·scheduler·kernel·profile
  runtime 참조가 0건임을 전체 검색으로 재확인
- 남은 `V3` 문자열은 과거 주문 감사값, 구 schema에서 V4로 넘어가는
  멱등 migration, V3가 활성 상태가 아님을 검사하는 cut-over gate,
  그리고 그 경계를 검증하는 테스트에만 한정
- canonical 정책 CHECK는 V4만 실행 가능하고 V3는
  `RETIRED + runtime_enabled=false`일 때만 보존 가능
- 운영 DB는 변경하지 않음

### 2026-08-01 — V3 운영 보고서 제거와 V4 수치 보고서 전환

- 실행 코드·프론트 화면 삭제에 더해
  `stock_auto_participant_v3_validation_report.sql`도 제거
- 대체 파일 `stock_auto_participant_v4_validation_report.sql`은 활성
  프로필을 V4로만 판정하고 미설정 값을 `UNCONFIGURED`로 분리
- V4 calibration snapshot에서 150/15,000 인구 계약, 목표·실제
  거래량, 거래대금 band, 주문·체결·취소, 계약 위반, 주식구조 mismatch와
  다음 revision 허용 여부를 같은 기간 범위로 출력
- 과거 주문의 V3 model-version은 `ORDER_CANARY`의 감사 dimension으로만
  읽으며 신규 주문 계약에는 V4를 요구
- 이름·내용·읽기 전용·최근 20개 완료 장 범위 계약을 검증하는 focused
  테스트 통과

### 2026-07-31 — 2027-02-09 실제 원장 읽기 전용 artifact 고정

- `scripts/export-stock-v4-baseline-readonly.sh`를 추가해 운영 스키마에서
  close run 259를 `REPEATABLE READ + READ ONLY + CONSISTENT SNAPSHOT`으로
  추출
- 추출 전 close run, 7종목 합계, 종목별 보유합계, 계좌 reconciliation을
  고정값과 다시 대사하고 하나라도 다르면 export 전에 실패
- 사용자키와 표시명을 내보내지 않고 계정 ID 기반 `REPLAY_AUTO_*`와
  `REPLAY_ROLE_*` 식별자를 생성해 경제 원장과 개인정보 경계를 분리
- 장마감 보유 snapshot의 예약수량 59,203주는 원본 감사값으로 보존하고,
  재생 current holding에는 완료된 bulk cancel 이후 상태인 0주를 별도 필드로
  고정; 현금은 `post_cancel_cash` 사용
- 최초 version 5는 계좌·보유·주문·체결 중심 1,820행만 포함해,
  실제 API 기동 시 인수계약 7건이 `ALLOCATION_LEDGER_MISMATCH`로
  판정되는 재생 충실도 결함을 확인
- version 6에서 다음 운영 원장을 추가해 총 7,370행/29개 section으로 고정:
  계좌 현금흐름 4,649, 기업행동 8/권리 72, 자동시장 설정 7,
  LP 전이 7, 증권배정 25, 기준거래량 snapshot 14,
  인수 일별상태 8, LP 일별상태 41, 주문전략 출처 719
- 계좌 현금흐름의 입출금 순액 288,537,382,484원이
  장마감 `post_cancel_cash` 합계와 정확히 일치하고, 증권배정 25건/
  37,183,802주의 참조와 계약별 최초발행 유통·잠금 수량을 대사
- BUY 한쪽 65체결/24,108주/282,128,590원과 ACTIVE intent
  13건/54,283주를 artifact verifier로 재대사
- 2월 9일 immutable snapshot의 DEMO006 인수재고는 621,875주이고,
  조회 시점 current holding은 621,874주라서 1주가 달라짐을 확인;
  replay 입력은 current가 아니라 immutable snapshot을 사용
- checksum
  `3af683c4719e436ed4b4ec3b3ca0708fa6674f686f071bf1c8ef66f73da474c6`
  검증 통과
- artifact는 gitignore된 로컬 증거이며 운영 DB는 변경하지 않음

위 checksum을 가진 권위 source 경로는
`artifacts/stock-v4-baseline/2027-02-09_20260731_CODEX8/baseline.ndjson.tsv`이다.
`CODEX1`∼`CODEX7` 디렉터리는 section이 부족한 초기 수집 중간
산출물이므로 replay source로 사용하지 않는다. 경로 접미사보다
`7,370행 / 29 section / SHA-256 3af683...74c6`의 세 가지 검증을
권위로 삼는다.

### 2026-07-31 — 2월 9일 실제 원장 격리 MySQL 물질화·V4 이행

- `local_infile`이 비활성인 서버 설정을 바꾸지 않고
  `emit-stock-v4-baseline-insert-sql.mjs`의 hex INSERT로 artifact를 적재
- `STOCK_V4_REPLAY_20260731_CODEX4` 격리 schema에 canonical DDL,
  artifact version 6의 7,370행/29 section 지문 적재 통과
- 익명 계좌 179, 자동참여자 151/활성 150, current holding 395행/
  26,650,000주/예약 0주, immutable snapshot 예약 59,203주 물질화 통과
- 2월 9일 BUY 65체결/24,108주/282,128,590원, 주문 799건,
  intent 16건/ACTIVE 13건·54,283주와 D4~D7 인수재고 대사 통과
- 현금흐름·기업행동/권리·자동시장 설정·LP 전이·증권배정·기준거래량·
  인수/LP 일별상태·주문전략 출처를 canonical table에 물질화하고,
  인수계약별 최초배정 원장 불일치 0건 확인
- 실제 원장 위 11개 V4 migration과 DRAFT target seed를 두 번 적용하고,
  경제 원장과 `stock_order`/`stock_execution` index 지문 불변 확인
- 목표 8종목, 발행주식 577,289,815주, 유통주식 402,369,898주,
  시총 44.594조원, 거래량 3,699,844주, 거래대금
  2,563.3억~3,832.1억원 정확합계 통과
- 기존 DEMO001~007도 모두 발행주식수와 기준가격을 바꾸며 DEMO008에
  부족분을 몰지 않는 종목별 target 8건 재대사 통과
- V3는 비실행 감사 이력 1건만 유지되고 실행 가능 V3는 0건,
  V4 neutral DRAFT 1건, V4 이외 profile/schedule 0건 확인
- `stock-back-service`를 port 30490에서 CODEX4 master/slave로 기동해
  schema readiness와 actuator readiness `UP` 확인
- canonical API에서 인수계약 7건 모두
  `allocationLedgerMatched=true`, issues 0건, LP mandate 7건 모두
  `LIVE_ACTIVE`·role eligible 확인
- scaled-market API의 현재 lifecycle은 DEMO001~003 `MATURE`,
  DEMO004~007 `STRESS`, DEMO008 `PREPARING`임을 확인하고 서버 정상 종료
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — 격리 D4 첫 checkpoint 예약·수동 batch 기동 안전성

- `STOCK_V4_REPLAY_BATCH_20260731_CODEX4`를 새로 만들고 canonical
  Spring Batch 6 메타데이터 10개 표와 `0|0|0` 시퀀스를 확인
- 공유 `STOCK_BATCH_METADATA`는 조회하거나 변경하지 않음
- D4 계약 4번의 legacy 상태를 고정:
  `STABILIZING`, 인수재고 4,974,998주, 예약 0주, 이미 분산된
  25,002주(유통주식의 약 0.50004%), 열린 주문 0건
- 격리 stock-back API로 먼저 `suspend`하여 계약을 `ALLOCATED`,
  정책 version 3으로 전환하고 보유·현금·체결·발행량 불변 확인
- 이어 누적 분산 목표 `0.05` 하나만 예약하여 policy version 4,
  `SCHEDULED`, 효력일 2027-02-11, 기간 20일 확인
- 2월 9일 cycle이 이미 `COMPLETED`이고 raw clock이 2월 10일
  PRE_OPEN이므로 이미 지난 2월 10일 준비 phase를 소급하지 않고
  다음 합법 개장일인 2월 11일을 사용
- 예약 전후 경제 지문은 주문 799건, 체결 130건, 보유 395행/
  26,650,000주, 발행 26,650,000주, 유통 19,325,000주,
  시총 333,820,000,000원으로 동일
- 자동 job을 개별로 꺼도 시계 start 이벤트와 signal polling이 남는
  재현 안전성 결함을 발견해 다음 세 kill switch를 추가:
  `stock.batch.schedulers-enabled`,
  `stock.simulation-clock.scheduler-enabled`,
  `stock.batch.signal.enabled`
- 운영 기본값은 모두 `true`, test와 격리 replay만 `false`; 전역
  scheduling 비활성화 시에도 `StockBatchJobRunner`의 선행 bean 계약을
  지키도록 clock component는 유지하고 start/heartbeat/stop만 무동작
- `run-stock-v4-replay-batch.sh`가 업무·메타데이터 schema 이름과 분리를
  검증하고 모든 자동 job·Redis queue/lock을 차단한 수동 API 서버를
  port 30491에서 기동
- readiness `UP`, runtime control 19개 모두
  `schedulerConfigured=false`, `effectiveEnabled=false` 확인
- 42초 기동과 정상 종료 뒤 clock은
  `2027-02-10 / accumulated=0 / running=false / heartbeat=null`,
  signal 0건, batch execution 0건, 메타데이터 시퀀스 `0|0|0`,
  경제 지문 불변 확인
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — 격리 EOD 전환·최초 V4 PRE_OPEN 복구 계약

- replay 전용 `replay-fixed` 가격 provider와 정규/startup profile queue
  reconcile 독립 kill switch를 추가해 EOD 전환 중 가격·주문 숫자를
  움직이지 않게 함
- 2월 10일 close run 260을 완료하고 2월 11일 PRE_OPEN
  `MARKET_DATA_PREPARED`까지 진행했으며 주문 799건, 체결 130건,
  보유 26,650,000주, 현금 288,537,382,484원, 시총
  333,820,000,000원 지문 불변 확인
- DEMO004는 공식 예약 경로로 policy version 4,
  누적 분산 목표 5%, `STABILIZING` 활성화까지 적용
- 이어 V4 실행정책이 아직 DRAFT라서
  `Pre-open requires exactly one effective ACTIVE V4 policy: count=0`으로
  coordinator가 의도대로 fail-close한 것을 확인
- 일반 미래일 정책 예약의 의미를 완화하지 않고, PRE_OPEN·준비일·
  session fence·행동 상태·V3/V4 정책 cardinality를 잠그고 확인한 뒤
  기존 immutable neutral DRAFT 한 건만 승격하는 전용 API를 추가
- 당일 일반 예약 거부, 정상 중립 승격, 정규장 거부, 기존 활성정책 거부
  focused test 통과
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — 기존 종목 인수재고 선행 분산 capacity 계약

- 기존 DEMO001~007도 3.1의 발행주식·유통주식·가격·시총으로 실제
  재기준화해야 하며, DEMO008이나 보관계정에 부족분을 몰아 합계만 맞추는
  상태는 완료가 아님을 다시 고정
- share rebase의 선행조건인 DEMO004~007 인수재고 0주를 만들기 전에
  현재 거래량 한도로 checkpoint가 가능한지 코드와 격리 DB를 교차 확인
- DEMO004 5% 필요량 224,998주에 대해 현재 기준거래량 25,000주,
  일일상한 2,500주, 20일 최대 50,000주라 174,998주 부족함을 확인
- DRAFT 종목 목표 1,214,771주를 해당 checkpoint 정책에만 고정하면
  일일상한 121,477주, 단일상한 24,295주, 20일 최대 2,429,540주가 되어
  필요량을 충족함을 확인
- 일반 DRAFT 시장 목표가 live 주문의 묵시적 기준이 되지 않도록
  source 계약 version·현재 주식구조 snapshot·필요량·최소 일일량을
  예약 정책에 명시하고 PRE_OPEN에서 실제 batch 한도로 다시 검증
- 활성 정책에는 장전에서 파생한 일일·단일·횟수·관찰창 capacity를 모두
  저장하며, batch planner는 정확한 checkpoint에서만 이를 사용
- 필드 누락, 수량 불일치, source drift, 이론 capacity 부족은 각각
  fail-close하고 레거시 정책은 기존 runtime reference 계산을 유지
- back/batch compile과
  `UnderwritingSupplyTransitionServiceTest`,
  `IssueUnderwriterSupplyPlannerTest`,
  `IssueUnderwriterSupplyProcessorIntegrationTest` 통과
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 5% checkpoint 첫 거래일 실체결

- 2월 11일 정규장에서 D4~D7 구형 정책을 공식 `suspend`; D4는
  현재 경제 원장을 바꾸지 않은 채 새 capacity 계약 policy v6을
  2027-02-12 효력으로 다시 예약
- 2월 11일 장마감과 2월 12일 PRE_OPEN coordinator를 공식 경로로 통과해
  D4 하나만 `STABILIZING`으로 활성화하고 D5~D7은 `ALLOCATED` 유지
- 활성 정책에서 기준거래량 1,214,771주, 일일한도 121,477주,
  단일한도 24,295주, 20일 이론 capacity 2,429,540주,
  필요량 224,998주를 확인
- 격리 counterparty 계정 185를 공식 계좌/API로 만들고 첫 거래일 전
  20.1억원, 두 번째 거래일 전 30억원을 추가해 총 50.1억원의
  현금을 부여하고 실제 ORDER_BOOK 반대 주문을 제출
- 정지 clock 때문에 첫 인수 호출이 0건인 것을 확인하고 session gate를
  우회하지 않음. replay runner에 명시적 승인형 `--checkpoint-trading`
  모드를 추가해 clock start/heartbeat만 예약 실행
- 첫 post-only 매도 24,295주는 반대 호가가 늦어 10분 TTL로 정상
  만료·취소. 이후 매 tranche를 남은 BUY 취소 → 인수 SELL 수동 생성 →
  한 tick 높은 새 BUY → 체결 수동 실행 순으로 수행
- 2월 12일 제출량은 일일한도와 같은 121,477주, 실제 인수 SELL 체결은
  5건 97,182주/317,056,300원, 만료 취소는 1건 24,295주
- 마지막 일일한도 잔여 2주도 별도 주문으로 정확히 체결
- 과거 실제 체결 1주를 포함한 계약 누적 분산은 97,183주,
  5% checkpoint 잔여는 127,816주, 인수보유는 4,877,816주
- counterparty는 97,182주를 실제 보유하고 현금 1,692,943,700원,
  DEMO004 열린 주문·예약수량·예약현금은 모두 0
- clock은 2027-02-12 07:06에 정상 정지했고 자동 business job은
  한 건도 켜지 않음
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 5% checkpoint 완료와 2월 14일 장마감

- 2월 13일에는 일일 제출한도 121,477주를 6건으로 전부 실체결하고
  거래대금 399,659,360원, 계약 누적 218,660주, 잔여 6,339주를 확인
- 2월 13일 장마감 snapshot 397건, 정산 152건, 기업현금 0건,
  보고서 1,027건, 다음 장 준비 1/0/28/27/12건을 모두 공식 EOD
  coordinator 경로로 완료
- 2월 14일 인수 SELL 6,339주를 3,310원에 만들고, 그 뒤 생성한
  counterparty BUY를 3,315원에 제출해 실제 ORDER_BOOK 체결 2행 생성
- 상대 BUY의 나머지 493,661주는 공식 취소해 예약현금 0원으로 복구
- 인수 job을 다시 호출해 신규 필요량 224,998주와 legacy 포함 누적
  224,999주 도달을 확인하고 계약을 `STABILIZING → ALLOCATED`,
  일별 상태를 `COMPLETED/FILLED_TARGET_REACHED`로 전환
- 인수계정 보유는 정확히 4,750,000주, 예약수량 0주,
  counterparty 보유는 224,998주, 현금 4,272,302,250원,
  DEMO004 열린 주문·예약현금은 모두 0
- 2월 14일 장마감 snapshot 397건, 정산 152건, 기업현금 0건,
  보고서 1,027건을 완료하고 시계를
  2027-02-15 00:00 `REPORTS_AGGREGATED`에서 정지
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 10% checkpoint 활성화 복구와 완료

- 5% 완료 뒤 예약한 policy version 7은 2월 15일 PRE_OPEN에서 직전
  version 6이 이미 `RETIRED`인 정상 상태를 처리하지 못해 activation
  transaction이 rollback됨을 실측
- `IssueUnderwriterScheduledSupplyActivationService`가 현재 version
  `ACTIVE` 한 건 또는 현재 version `RETIRED`·다른 `ACTIVE` 0건만 허용하고,
  누락·다른 활성 version·복수 활성은 fail-close하도록 수정
- realistic 5→10 연속 checkpoint와 현재 policy 누락 실패 케이스를 추가해
  `IssueUnderwriterSupplyProcessorIntegrationTest` focused 18건 통과
- DB를 되감거나 2월 15일 원장을 직접 수정하지 않고 장마감한 뒤, 2월 16일
  PRE_OPEN에서 overdue version 7이 `ACTIVE`, 계약이 `STABILIZING`으로
  정상 전환되는 것을 확인
- 고정 capacity는 기준 1,214,771주, 일일 121,477주, 단일 24,295주,
  일일 20건, 20일 2,429,540주, 신규 필요량 250,000주로 유지
- 2월 16일 121,477주/403,911,045원/6건, 2월 17일
  121,477주/406,947,980원/6건, 2월 18일 7,046주/23,745,020원/1건을
  실제 ORDER_BOOK 주문·체결로 완료
- 신규 합계는 정확히 250,000주/834,604,045원이고, legacy 1주를 포함한
  계약 누적은 474,999주/1,572,304,980원
- 최종 인수계정 보유 4,500,000주, 예약수량 0주, counterparty 보유
  474,998주, 열린 DEMO004 주문 0건을 확인
- 마지막 인수 job 재호출로 계약 `ALLOCATED`, policy v7 `RETIRED`, 일별
  `COMPLETED/FILLED_TARGET_REACHED`를 확인
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 25% checkpoint 완료와 수치 부족 fail-close

- policy version 8을 2027-02-19 개장에 활성화하고 기준거래량
  1,214,771주, 일일한도 121,477주, 단일한도 24,295주,
  신규 필요량 750,000주를 고정
- 2월 19일부터 24일까지 121,477주씩 6일, 2월 25일 마지막
  21,138주를 실제 ORDER_BOOK 주문·체결로 완료
- 신규 합계는 정확히 750,000주/2,597,008,290원/인수 SELL 37건이고,
  legacy 1주와 5%·10%를 포함한 계약 누적은
  1,224,999주/4,169,313,270원/63건
- 최종 인수계정 보유 3,750,000주, 상대계정 보유 1,224,998주,
  종목 전체 보유합계 10,000,000주, 양쪽 예약수량·예약현금과 열린 주문은 0
- 계약 `ALLOCATED`, policy v8 `RETIRED`, 마지막 일별 상태
  `COMPLETED/FILLED_TARGET_REACHED`를 확인
- 일별 runner에 상대계정의 잔액·열린 BUY 예약현금·이번 tranche 필요금액을
  비교하고 부족액을 출력하는 주문 전 fail-close를 추가했으며, 2월 24일과
  25일 실제 체결 경로에서 현금 용량 검사를 통과
- 현재 checkpoint 하나만 거래일별로 완료하고 다음 목표를 예약하지 않는
  `run-stock-v4-underwriter-checkpoint-to-completion.sh`를 추가하고,
  2월 24일 활성 원장에서 `--check-only` 통과
- `IssueUnderwriterSupplyProcessorIntegrationTest` 18건 재통과
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 50% checkpoint와 완료 오케스트레이터 실증

- 상대계정의 기존 가용현금 840,689,915원으로는 다음 1,250,000주에
  약 48.6억원이 필요한 수치 부족을 확인하고, 공식 관리자 현금흐름 API로
  50억원만 입금; `ADMIN_DEPOSIT` 원장과 적용 후 잔액 5,840,689,915원,
  예약현금 0원을 확인
- policy version 9를 2027-02-26 효력으로 예약하고 목표 50%, 신규 필요량
  1,250,000주, 기준거래량 1,214,771주, 최소 일일량 62,500주를 고정
- 첫 거래일 뒤 batch 종료와 clock shutdown 사이의 짧은 지연을 즉시
  fail-close한 뒤, 포트 종료뿐 아니라 `running=false`와 같은 거래일을
  확인하도록 오케스트레이터를 보강하고 이미 닫힌 일일 gate를 0주로 재검증
- 2월 26일부터 3월 7일까지 121,477주씩 10일, 3월 8일 마지막
  35,230주를 실제 ORDER_BOOK 주문·체결로 완료
- 신규 합계는 정확히 1,250,000주/4,636,765,625원/인수 SELL 62건,
  취소 0건이고, 계약 누적은 2,474,999주/8,806,078,895원/125건
- 최종 인수계정 보유 2,500,000주, 상대계정 보유 2,474,998주,
  종목 전체 보유합계 10,000,000주, 양쪽 예약수량·예약현금과 열린 주문 0
- 계약 `ALLOCATED`, policy v9 `RETIRED`, 마지막 일별 상태
  `COMPLETED/FILLED_TARGET_REACHED`; 현재 파일 `bash -n`과 완료 원장
  `--check-only` 재검증 통과
- 실행 중 오케스트레이터 파일을 보강하면서 종료 시 셸 재읽기 경고가 한 번
  발생했으나 현재 파일 정적 구문검사와 무변경 재검증은 통과했고 경제 원장은
  위 수치로 완전 대사됨. 다음 실행 중에는 해당 파일을 수정하지 않는다.
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 75% checkpoint 실제 완료

- 상대계정의 checkpoint 시작 전 가용현금을 다음 1,250,000주 전체를
  보수적 최대 매수가 4,130원으로 사는 데 필요한 5,162,500,000원에
  정확히 맞추도록 공식 관리자 현금 API로 부족분 3,958,575,710원만 입금
- 위 4,130원은 `ceil(총수량/단일한도)`만 사용해 일일한도 경계에서 생긴
  짧은 주문을 누락한 사전 계산이었다. 실제로는 하루 6주문씩 10일과
  마지막 2주문, 총 62주문이며 마지막 BUY 지정가는 4,180원이었다.
  이미 입금한 금액은 앞선 낮은 체결가와 매 tranche 현금 검증 때문에
  실제 완료에는 충분했지만 계산 방식은 재사용하지 않는다.
- policy version 10을 2027-03-09 개장에 활성화하고 목표 75%, 신규 필요량
  1,250,000주, 기준거래량 1,214,771주, 일일한도 121,477주,
  단일한도 24,295주를 고정
- 3월 9일부터 18일까지 121,477주씩 10일, 3월 19일 마지막
  35,230주를 실제 ORDER_BOOK 주문·체결로 완료
- 신규 합계는 정확히 1,250,000주/5,024,265,625원/인수 SELL 62건,
  취소 0건이고, 계약 누적 분산은 legacy 1주를 포함해 3,724,999주
- 최종 인수계정 보유 1,250,000주, 상대계정 보유 3,724,998주,
  종목 전체 보유합계 10,000,000주, 전체 예약수량·열린 주문·예약현금 0
- 계약 `ALLOCATED`, policy v10 `RETIRED`, 마지막 일별 상태
  `COMPLETED/FILLED_TARGET_REACHED`; 완료 감독 프로세스·두 배치 포트·lock
  모두 종료됨을 확인
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D4 100% checkpoint 완료와 MATURE 전환

- 공식 공급 활성화 API로 policy version 11, 목표 100%, 신규 필요량
  1,250,000주를 2027-03-20 효력으로 활성화했고, 공식 관리자 현금 API
  `ADMIN_DEPOSIT` 5,474,265,625원으로 상대계정 가용현금을
  5,612,500,000원까지 보충
- 3월 20일 첫 거래일 121,477주/인수 SELL 6건/508,988,660원을 실제
  ORDER_BOOK에서 체결; 인수잔량 1,128,523주, 열린 주문·예약 0
- 새 현금 하한 계산기는 이 부분 완료 상태에서 남은 1,128,523주를
  10거래일·56주문으로 재분할하고, BUY 지정가 4,215원부터 4,490원까지
  주문별 예약금액을 합산해 정확한 보수 하한 4,908,419,580원을 산출
- 상대계정 실제 가용현금 5,103,511,340원이 하한보다
  195,091,760원 많아 `ensure-stock-v4-replay-counterparty-cash.sh`가
  추가 입금 0원으로 통과
- 3월 21일 두 번째 거래일 121,477주/6건도 실제 체결해 인수잔량
  1,007,046주, 상대계정 현금 4,590,878,370원, 열린 주문·예약 0 확인
- 동일 계약 completion lock을 별도 실행이 이미 보유한 상태에서는 두 번째
  실행을 거부해 단일 오케스트레이터만 남은 거래일을 수행
- 3월 20일부터 29일까지 121,477주씩 10일, 3월 30일 마지막 35,230주를
  체결해 version 11 신규 합계가 정확히
  `1,250,000주 / 5,411,765,625원 / 인수 SELL 62건 / 취소 0건`과 일치
- D4 전체 checkpoint 실체결은 legacy 1주, 5% 224,998주, 10% 250,000주,
  25% 750,000주, 50%·75%·100% 각 1,250,000주로 총 4,974,999주이며,
  인수계정 0주, 전체 보유 10,000,000주, 예약·열린 주문 0으로 대사
- 최종 상태는 계약 `COMPLETED`, policy v11 `RETIRED`, 마지막 일별 상태
  `COMPLETED/FILLED_TARGET_REACHED`; 완료 감독기가 이 정상 조합을 한 차례
  실패로 오인한 조건을 `ALLOCATED|COMPLETED + RETIRED + 예약정책 0`의
  공통 terminal 판정으로 수정하고 무변경 재실행 성공을 확인
- 3월 30일 close run 308과 일일 snapshot
  `35,230주 / 157,885,075원` 생성 뒤에만 MATURE 전환을 허용했다. 전환
  change 1은 source `STRESS / 0.00500040`, observed `1.00000000`,
  source underwriter 0주, source date 2027-03-30, effective date
  2027-03-31을 기록
- 현재 격리 계약의 MATURE 종목은 DEMO001~004 4개이고, D5가 다음 단일
  수치 레버다. 당일 report snapshot 이전의 오래된 close로 전환하지 못하도록
  서비스·실행 스크립트·focused test를 함께 고정
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D5 5% checkpoint 실제 완료

- D4 성숙 전환 뒤 같은 변경을 중복 호출하지 않고 maturity audit row를
  재대사하는 재개 경로를 추가했다. MySQL `BIT(1)`은
  `CAST(... AS UNSIGNED)`로 정규화하고 API 응답의 실제 필드
  `observedDistributedShareRate`를 검증한다.
- 장마감 일봉은 `PORTFOLIO_SETTLED`가 아니라 다음 날 00:00
  `REPORTS_AGGREGATED`에서 생성되는 실제 파이프라인에 맞춰
  `run-stock-v4-eod-to-next-open.sh --stop-after-reports`를 추가했다.
  성숙 전환은 이 지점에서 활성 영업일과 최신 완료 일봉 날짜가 정확히
  같은 경우만 허용한다.
- DEMO005 policy version 4를 2027-03-31 효력, 목표 5%, 신규 필요량
  67,500주로 예약했다. 고정 기준거래량 364,431주, 일일한도 36,443주,
  단일한도 7,288주, 일일 주문한도 20건을 사용한다.
- 현금 하한 계산 결과는 2거래일·11주문, BUY 지정가
  15,360~15,460원, 보수적 예약현금 1,039,905,850원이다. 기존 상대계정
  가용현금 200,734,375원에 부족분 839,171,475원만 공식
  `ADMIN_DEPOSIT`으로 입금해 정확히 하한에 맞췄다.
- 3월 31일 36,443주/6건, 4월 1일 31,057주/5건을 실제 ORDER_BOOK에서
  전량 체결했다. 신규 합계는 정확히
  `67,500주 / 1,039,230,850원 / 인수 SELL 11건 / 취소 0건`이다.
- 최종 인수계정 보유 1,425,000주, 예약·열린 주문 0, 계약
  `ALLOCATED`, policy v4 `RETIRED`, 마지막 일별 상태
  `COMPLETED/FILLED_TARGET_REACHED`를 확인했다.
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D5 10→25% checkpoint 실제 완료

- DEMO005 policy version 5를 목표 10%, 신규 필요량 75,000주로
  예약했다. 고정 기준거래량 364,431주, 일일한도 36,443주,
  단일한도 7,288주는 5% 단계와 동일하게 유지해 분산비율 하나만
  변경했다.
- 4월 2일 36,443주/6건, 4월 3일 36,443주/6건, 4월 4일
  2,114주/1건을 실제 ORDER_BOOK에서 전량 체결했다. 신규 합계는 정확히
  `75,000주 / 1,163,398,160원 / 인수 SELL 13건 / 취소 0건`이다.
- 10% 종료 시 인수계정 보유는 정확히 1,350,000주, 상대계정의 DEMO005
  보유는 142,500주, 종목 전체 보유합계는 3,000,000주였고 예약·열린
  주문은 모두 0이었다. 계약은 `ALLOCATED`, policy v5는 `RETIRED`로
  닫혔다.
- 다음 단일 레버인 25% policy v6의 신규 필요량 225,000주는
  4월 5일부터 10일까지 36,443주씩 6일, 4월 11일 마지막 6,342주로
  실제 체결했다. 신규 합계는 정확히
  `225,000주 / 3,547,205,520원 / 인수 SELL 37건 / 취소 0건`이다.
- 25% 종료 시 인수계정 보유는 1,125,000주, DEMO005 추가 실체결 누계는
  367,500주다. 계약 `ALLOCATED`, policy v6 `RETIRED`, 마지막 일별 상태
  `COMPLETED/FILLED_TARGET_REACHED`, 예약·열린 주문 0을 확인했다.
- 운영 `STOCK_SERVICE`는 변경하지 않음

### 2026-07-31 — D5 50% 전 역할 재고분산 계획 1 예약

- D5 50% underwriting policy v7은 2027-04-12 효력으로 이미
  `SCHEDULED`됐지만, 현재 수동 역할에 누적된 D4·D5 목표가치가 보존 AUM을
  초과하므로 추가 checkpoint 체결보다 역할 재고분산을 먼저 실행한다.
- 격리 DB의 완료 정산 상태 2027-04-11에서
  `stock_scaled_market_liquidity_distribution_plan.plan_id=1`을 생성하고
  2027-04-12 다음 개장으로 예약했다.

| 항목 | 계획 1 고정값 |
|---|---:|
| 종목 | DEMO005 |
| source | 수동계정 185 |
| target | D5 전용 LP 계정 182 / mandate 5 |
| funder | 활성 LP 계정 164 |
| 목표수량 | 367,500주 |
| 기준 ADV | 364,431주 |
| 일일 상한 | 36,443주 |
| 단일 주문 상한 | 7,288주 |
| 최소 거래일 | 11거래일 |

- 수동 주문의 자기체결 그룹은 계정 컬럼이 비었을 때
  `ACCOUNT:{accountId}`로 결정되는데 계획·배치만 빈 값으로 거부하던
  불일치를 수정했다. 계정 185의 역할이나 DB 그룹을 우회 변경하지 않고,
  계획 조회와 보유 대사 모두 실제 주문과 같은 fallback을 사용한다.
- `open_slot` 컬럼·unique index·CHECK를 기존 설치에도 추가하는 멱등
  migration을 보강했다. 격리 스키마에 두 번 적용한 뒤 업무 원장 지문
  `180|319630134394.00|397|26650000|0|1422|748|4659|1029`가
  그대로이고 열린 계획 이전 행과 잘못된 역할 이전 origin이 0임을 확인했다.
- 다음 두 명령은 직접 보유수량을 UPDATE하지 않는다. 매 child마다 수동 SELL,
  LP 내부 현금이전, 전용 LP BUY, 실제 주문장 체결, 체결·보유·예약 대사를
  수행하며 하루 10%·child 2% 상한을 넘지 않는다.

```bash
STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=1 \
STOCK_V4_REPLAY_DISTRIBUTION_SOURCE_USER_KEY=REPLAY_D4_COUNTERPARTY_01 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=1 \
STOCK_V4_REPLAY_DISTRIBUTION_SOURCE_USER_KEY=REPLAY_D4_COUNTERPARTY_01 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

- 2027-04-12 06:00 정규장·clock stopped까지 전진했고, 계획 1은
  `SCHEDULED / 0주 체결 / open_slot=1`이다.
- 이 역할 재고분산이 끝나도 기존 7종목의 작은 시총·발행주식수를 보존하지
  않는다. DEMO004 재고분산까지 완료한 뒤 단계 5에서 DEMO001~007 각각을
  3.1 표의 목표 발행주식수·유통주식수로 직접 rebase하고, 단계 6에서 각
  목표가격·시총으로 직접 rebase한다. DEMO008 몫을 제외한 기존 7종목
  중간합계와 8종목 최종합계를 별도로 대사하며 잔여 부족분은 0이어야 한다.

### 2026-07-31 — D5 역할 재고분산 계획 1 실제 완료

- 계획 1은 2027-04-12부터 2027-04-22까지 11거래일에 실행했다. 최초
  10거래일은 매일 36,443주, 마지막 날은 3,070주를 체결해 목표
  367,500주를 정확히 채웠다.
- 일일 10% 상한 36,443주와 child 2% 상한 7,288주를 한 번도 넘지 않았다.
  BUY와 SELL은 각각 61체결이며 수량 367,500주, 거래대금
  5,861,625,000원으로 양쪽이 정확히 일치한다.
- 계획 상태는 `COMPLETED`, `open_slot=NULL`, 제출·체결수량은 모두
  367,500주, 종료 사유는 `FILLED_TARGET_REACHED`다. 연결 주문은 모두
  `FILLED`이고 열린 주문·주문 예약현금·보유 예약수량은 모두 0이다.
- 수동계정 185의 DEMO005 보유는 367,500주에서 0주가 됐고, 전용 LP182는
  기존 6,942주를 포함해 374,442주를 보유한다. 전 계좌 DEMO005 합계
  3,000,000주는 전후 동일하다.
- LP164→LP182의 `MARKET_ROLE_TRANSFER` 원장은 WITHDRAW·DEPOSIT 각각
  60건, 5,740,663,580원으로 대칭이다. 목표계정의 기존 현금
  120,961,420원과 합쳐 실제 매수대금 5,861,625,000원을 정확히 충당했고,
  LP164 최종 현금은 105,392,183,320원, LP182 최종 현금은 0원이다.
  LP 집단 내부 현금이전 자체로 AUM을 증액하지 않았다.
- DEMO005 50% 공급 policy v7은 역할 이전과 겹치지 않도록 `RETIRED`,
  계약은 `ALLOCATED`이고 중립 정지 policy v8만 `ACTIVE`다.
  `STABILIZING` 계약은 0건이다.
- 완료 후 동일 스크립트를 다시 실행하면 거래를 만들지 않고 완료 상태를
  확인한 뒤 종료코드 0으로 끝나는 멱등성을 확인했다. 운영
  `STOCK_SERVICE`는 변경하지 않았다.

### 2026-07-31 — D5 완료 원장 기준 D4 수용력 재계산과 계획 2

- D5 이전 전 계산값을 재사용하지 않고, 계획 1 완료 뒤의 실제 계좌별 보유를
  3.1의 목표 주식수로 largest-remainder 배분하고 목표가격으로 다시
  평가했다. 수동 역할 목표 AUM은 close run 259 기준
  3,324,715,536,733.09원으로 동일하다.
- D4 이전 0주에서는 수동 역할이 1,140,946,423,466.91원 부족하다.
  D4 3,002,244주 이전은 150,916.91원 부족해 실패하고, 3,002,245주부터
  230,033.09원 양수로 전환된다. 이 1주 경계는 코드와 같은
  remainder 내림·remainder 내림차순·account id 동률순으로 계산했다.
- 실행값은 경계보다 97,755주 큰 3,100,000주로 고정했다. 완료 후
  수동계정 D4는 1,874,998주, 전용 LP181은 3,124,101주이며 수동 역할
  예상 headroom은 37,150,173,283.09원이다. 이전 총량을 4,750,000주까지
  불필요하게 늘리지 않는다.
- 계획 2는 source 185, target LP181/mandate 4, funder LP164,
  목표 3,100,000주, 기준 ADV 1,214,771주, 일일상한 121,477주,
  child 상한 24,295주로 생성돼 2027-04-23 개장에 예약됐다. 정확히
  26거래일에 실체결 완료됐다.
- 계획 2 완료 원장으로 모든 경제 역할을 함께 재대사하면 자동참여자
  +9,464,067,735,495.49원, 기관 +956,699,915,195.36원, LP
  +28,117,092,058,094.66원, 수동참여자 +37,150,173,283.09원으로 모두
  0 이상이다. D4만 맞추고 LP 수용력을 새로 초과하는 숨은 부족분도 없다.
- 동일 계획 완료 lock을 다른 runner가 보유한 동안 두 번째 runner는
  fail-close했다. 한 번에 열린 계획 하나·실행 runner 하나 계약을 유지한다.

### 2026-07-31 — D4 역할 재고분산 계획 2 실제 완료

- 계획 2는 2027-04-23부터 2027-05-18까지 실행했다. 최초 25거래일은
  매일 121,477주, 마지막 날은 63,075주를 체결해 3,100,000주를
  정확히 채웠다. 마지막 날 child는 24,295주, 24,295주, 14,485주다.
- BUY와 SELL은 각각 153건, 3,100,000주,
  13,903,500,000원으로 정확히 일치한다. 계획은 `COMPLETED`,
  `open_slot=NULL`, `submitted_quantity=filled_quantity=3,100,000`,
  `FILLED_TARGET_REACHED`이며 열린 주문·주문 예약현금·보유 예약수량은
  모두 0이다.
- 수동계정 185의 DEMO004는 4,974,998주에서 1,874,998주로 줄었고,
  전용 LP181은 24,101주에서 3,124,101주로 늘었다. 두 값은 계획의
  opening snapshot ± target과 각각 정확히 일치한다.
- LP164→LP181 `MARKET_ROLE_TRANSFER` 현금원장은 WITHDRAW·DEPOSIT
  각각 153건, 13,825,680,495원으로 대칭이다. LP181의 기존 현금
  77,819,505원과 합쳐 실제 매수대금 13,903,500,000원을 정확히
  충당했다.
- 역할 수용력 검사기는 실제 checkpoint가 아직 예약되지 않은 중립 정책
  상태에서도 DB를 수정하지 않고 예정 수량을 검사할 수 있도록
  `STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY`와
  `STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY`를 받는다. 예약·활성
  checkpoint가 이미 있으면 이 override는 fail-close한다.
- 경계값 1주만 맞추지 않고 수동 역할 target AUM의 1%인
  33,247,155,367.33원을 최소 여유로 다시 검사했다. 계획 2 실제 완료
  원장에서 예정 D5 50% 375,000주를 LP182가 인수해도 수동 역할 여유는
  37,150,173,283.09원으로 통과한다.

계획 생성·예약·실행·완료 후 수용력 확인 명령은 다음 계약으로 고정한다.
MySQL 접속 환경변수와 replay schema는 격리 back 프로세스와 같은 값을
사용하며 운영 `STOCK_SERVICE`를 대상으로 실행하지 않는다.

```bash
curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 185,
    "targetLiquidityMandateId": 4,
    "fundingSourceAccountId": 164,
    "targetQuantity": 3100000,
    "changeReason": "Move the minimum buffered DEMO004 manual inventory to its dedicated LP before the DEMO005 50 percent checkpoint"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO004/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-04-23"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/2/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=2 \
STOCK_V4_REPLAY_DISTRIBUTION_SOURCE_USER_KEY=REPLAY_D4_COUNTERPARTY_01 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=30 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=2 \
STOCK_V4_REPLAY_DISTRIBUTION_SOURCE_USER_KEY=REPLAY_D4_COUNTERPARTY_01 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=30 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh

STOCK_V4_REPLAY_CONTRACT_ID=5 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=182 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=375000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
scripts/check-stock-v4-replay-role-capacity.sh
```

### 2026-07-31 — D5 50% 인수계정→LP 직접 체결 경로 고정

- 2027-05-18 정규장 stopped 원장을 다시 읽은 결과 D5 계약 5는
  `ALLOCATED / policy v8`, 인수계정 178의 DEMO005는 1,125,000주,
  전용 LP182는 374,442주다. 인수 origin의 누적 실체결은 policy v4
  67,500주, v5 75,000주, v6 225,000주로 총 367,500주다. 이전에
  예약했던 50% policy v7은 실체결 0주인 채 역할 재고분산과 겹치지 않도록
  폐기됐으므로, 다음 절대 checkpoint 50%의 신규 필요량은 여전히 정확히
  375,000주다.
- 계획 생성 시에만 체크하던 인수계약 소유권을 실제 배치 source-order
  연결 시점에도 다시 검사한다. 인수 SELL의 전략 participant·contract·policy,
  현재 `STABILIZING/ACTIVE` 계약과 정책, 효력일, 일별 기준거래량·상한,
  계약 누적 잔량과 계획 잔량이 모두 같아야 LP BUY를 생성한다. 다른 정책
  주문이나 수치가 1주라도 어긋난 주문은 계획 활성화까지 transaction
  rollback한다.
- `ScaledMarketLiquidityDistributionProcessorIntegrationTest`에 정상 직접
  결합, 다른 policy 거부, checkpoint 1주 부족 거부를 추가했고 focused
  테스트가 통과했다.
- 일일 실행기는 source가 `MANUAL_PARTICIPANT`이면 기존 사용자 SELL을,
  `ISSUE_UNDERWRITER`이면 인수 엔진의 audited SELL을 사용한다. 후자는
  로그인 user key가 없는 시스템 계정만 허용하고, 같은 child 수량의 LP BUY,
  실제 주문장 체결, 계획·계약 양쪽 종료 대사를 수행한다. 완료 실행기는
  예약일이 다음 개장이면 정확히 한 번 EOD를 수행한 뒤 효력일 일치 여부를
  재검사한다.

다음 단일 레버의 명령 계약은 아래와 같다. 응답에서 policy v9와 plan 3,
효력일 2027-05-19를 각각 확인한 뒤에만 완료 실행을 시작한다.

```bash
curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.50,
    "changeReason": "Directly couple the DEMO005 50 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/5/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 178,
    "targetLiquidityMandateId": 5,
    "fundingSourceAccountId": 164,
    "targetQuantity": 375000,
    "changeReason": "Move the exact DEMO005 50 percent checkpoint from the issue underwriter to LP182"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO005/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-05-19"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/3/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=3 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=20 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=3 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=20 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D5 50% 직접 결합 계획 3 실제 완료

- policy v9와 계획 3은 모두 2027-05-19 효력으로 활성화됐고,
  2027-05-19~2027-05-29의 11거래일에 실행했다. 최초 10일은 매일
  36,443주, 마지막 날은 7,288주+3,282주로 10,570주를 체결해 목표
  375,000주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 62체결, 375,000주,
  6,097,060,420원으로 완전히 대칭이다. 계획 3의
  `submitted_quantity=filled_quantity=375000`,
  `filled_amount=transferred_cash_amount=6097060420.00`,
  `status=COMPLETED`, `open_slot=NULL`,
  `state_reason=FILLED_TARGET_REACHED`다.
- 인수계정 178의 DEMO005는 1,125,000주에서 750,000주로 줄었고,
  LP182는 374,442주에서 749,442주로 늘었다. 전체 보유합계는
  발행주식 3,000,000주와 같고 전체 예약수량은 0이다.
- LP164→LP182 현금원장은 WITHDRAW·DEPOSIT 각각 62건,
  6,097,060,420원이며, 인수계정의 매도대금 증가와 LP의 실제 매수대금도
  같다. 열린 주문·열린 분배계획·`STABILIZING` 계약은 모두 0건이다.
- 완료 reconciliation 호출에서 계약 5는 다음 절대 checkpoint를 위해
  `ALLOCATED`로 복귀했고 policy v9는 `RETIRED`됐다. 다음 75% 신규량
  375,000주를 LP182가 추가 인수하는 사전 역할 수용력도 자동·기관·LP·수동
  네 역할 모두 통과했다. 수동 역할의 1% 최소 headroom 조건에서도
  37,150,173,283.09원으로 통과한다.

다음 단일 레버인 D5 75%는 policy v10·plan 4·2027-05-30 효력,
신규량 375,000주로 고정한다.

```bash
curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.75,
    "changeReason": "Directly couple the DEMO005 75 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/5/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 178,
    "targetLiquidityMandateId": 5,
    "fundingSourceAccountId": 164,
    "targetQuantity": 375000,
    "changeReason": "Move the exact DEMO005 75 percent checkpoint from the issue underwriter to LP182"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO005/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-05-30"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/4/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=4 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=20 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D5 75% 직접 결합 계획 4 실제 완료

- policy v10과 계획 4는 모두 2027-05-30 효력으로 활성화됐고,
  2027-05-30~2027-06-09의 11거래일에 실행했다. 최초 10일은 매일
  36,443주, 마지막 날은 7,288주+3,282주로 10,570주를 체결해 신규량
  375,000주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 62체결, 375,000주,
  6,329,560,420원으로 완전히 대칭이다. 계획 4는
  `submitted_quantity=filled_quantity=375000`,
  `filled_amount=transferred_cash_amount=6329560420.00`,
  `status=COMPLETED`, `open_slot=NULL`,
  `state_reason=FILLED_TARGET_REACHED`다.
- 인수계정 178의 DEMO005는 750,000주에서 375,000주로 줄었고,
  LP182는 749,442주에서 1,124,442주로 늘었다. 전체 보유합계는
  발행주식 3,000,000주와 같고 전체 예약수량은 0이다.
- LP164→LP182 현금원장은 WITHDRAW·DEPOSIT 각각 62건,
  6,329,560,420원으로 대칭이다. 열린 DEMO005 주문, 열린 분배계획,
  `STABILIZING` 계약은 모두 0건이다.
- 마지막 공급 일별 상태는 policy v10, 10,570주, 2주문,
  `COMPLETED/FILLED_TARGET_REACHED`다. 완료 reconciliation 뒤 계약 5는
  `ALLOCATED`, policy v10은 `RETIRED`이며 simulation clock은
  2027-06-09 06:01:36 정규장 stopped 상태다.
- 마지막 100% 신규량 375,000주의 예약 전 수용력 검사는 자동·기관·LP·수동
  네 역할이 모두 통과했다. 적용 후 예상 LP 역할 headroom은
  26,099,894,728,694.66원, 가장 좁은 수동 역할 headroom은
  37,150,173,283.09원으로, 수동 target AUM 1% 최소값
  33,247,155,367.33원도 충족한다.

75% 완료 대사는 아래 읽기 전용 범위를 한 단위로 실행했다. MySQL 연결값은
격리 back process의 환경을 사용했고 schema는
`STOCK_V4_REPLAY_20260731_CODEX4`로 제한했다.

```sql
SELECT *
FROM stock_scaled_market_liquidity_distribution_plan
WHERE plan_id = 4;

SELECT e.side, COUNT(*), SUM(e.quantity), SUM(e.gross_amount)
FROM stock_order_strategy_origin origin
JOIN stock_execution e ON e.order_id = origin.order_id
WHERE origin.role_transfer_plan_id = 4
GROUP BY e.side;

SELECT e.side, COUNT(*), SUM(e.quantity), SUM(e.gross_amount)
FROM stock_scaled_market_liquidity_distribution_source_order source_order
JOIN stock_execution e ON e.order_id = source_order.source_order_id
WHERE source_order.plan_id = 4
GROUP BY e.side;

SELECT account_id, flow_type, COUNT(*), SUM(amount)
FROM stock_account_cash_flow
WHERE created_by = 'LP-DIST:4'
  AND reason = 'MARKET_ROLE_TRANSFER'
GROUP BY account_id, flow_type;
```

다음 단일 레버인 D5 100%는 policy v11·plan 5·2027-06-10 효력,
신규량 375,000주로 고정한다. 먼저 중립 정책 상태에서 읽기 전용 역할
수용력 검사를 실행하고, 정책·계획 생성 후에는 완료 오케스트레이터
`--check-only`를 통과해야 실제 거래를 시작한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=5 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=182 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=375000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 1.00,
    "changeReason": "Directly couple the DEMO005 100 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/5/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 178,
    "targetLiquidityMandateId": 5,
    "fundingSourceAccountId": 164,
    "targetQuantity": 375000,
    "changeReason": "Move the exact DEMO005 100 percent checkpoint from the issue underwriter to LP182"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO005/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-06-10"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/5/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=5 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=20 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=5 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=20 \
scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D5 100% 직접 결합 계획 5 실제 완료

- policy v11과 계획 5는 2027-06-10 효력으로 활성화됐고,
  2027-06-10~2027-06-20의 11거래일에 실행했다. 최초 10일은 매일
  36,443주, 마지막 날은 7,288주+3,282주로 10,570주를 체결해
  최종 신규량 375,000주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 62체결, 375,000주,
  6,562,060,420원으로 완전히 대칭이다. 계획 5는
  `submitted_quantity=filled_quantity=375000`,
  `filled_amount=transferred_cash_amount=6562060420.00`,
  `status=COMPLETED`, `open_slot=NULL`,
  `state_reason=FILLED_TARGET_REACHED`다.
- LP164→LP182 현금원장은 WITHDRAW·DEPOSIT 각각 62건,
  6,562,060,420원으로 대칭이다. LP164의 계획 생성 시점 현금
  79,139,881,985원 안에서 전액 충당됐다.
- 인수계정 178은 375,000주에서 0주가 됐고 LP182는 1,124,442주에서
  1,499,442주로 증가했다. 그 외 자동참여자 549주, 기관 9주,
  시스템 보관 1,500,000주를 합쳐 D5 전체 보유는 발행주식
  3,000,000주와 정확히 같고 예약수량은 0이다.
- 계약 5는 최종 `COMPLETED`, policy v11은 `RETIRED`, 적용된 안정화
  기간은 2027-06-10~2027-06-29다. 열린 DEMO005 주문, 열린 분배계획,
  활성·예약 인수정책, `STABILIZING` 계약은 모두 0건이다.
- 완료 직후 clock은 2027-06-20 06:01:24 정규장 stopped 상태다.
  이 상태에는 아직 2027-06-20 완료 close snapshot이 없으므로 바로
  `MATURE`로 전환하지 않는다.

D5의 다음 단일 변경값은 lifecycle `STRESS → MATURE`다. 2027-06-20
현재 장을 먼저 공식 장마감하고 `REPORTS_AGGREGATED`까지만 진행해 같은
영업일의 완료 close를 만든다. 다음 개장은 열지 않은 상태에서 전환 스크립트가
발행주식·보유합계, 인수잔량 0, 예약·열린 주문·active intent·활성정책 0,
완료 close 날짜, 한 영업일 한 종목 제약을 다시 검사한 뒤 변경한다.

```bash
STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --eod-transition >/tmp/stock-v4-d5-maturity-eod.log 2>&1 &
eod_pid=$!

curl -sS -X PATCH \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"action":"TODAY_MARKET_CLOSE"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/simulation-clock

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh --stop-after-reports

kill "${eod_pid}"
wait "${eod_pid}" || true

STOCK_V4_REPLAY_ALLOW_MATURITY_PROMOTION=YES \
STOCK_V4_REPLAY_SCALED_MARKET_CONTRACT_VERSION=1 \
STOCK_V4_REPLAY_SYMBOL=DEMO005 \
STOCK_V4_REPLAY_MATURITY_REASON='Promote DEMO005 after the exact 100 percent underwriter-to-LP distribution and completed 2027-06-20 close' \
  bash scripts/promote-stock-v4-replay-symbol-mature.sh
```

### 2026-07-31 — D5 MATURE 실제 완료와 D6·D7 원장 확정

- 2027-06-20 장마감 close run 390과 DEMO005 일봉
  `10,570주 / 188,178,820원`을 `REPORTS_AGGREGATED`까지 생성했고,
  다음 장은 열지 않았다. clock은 2027-06-21 00:00,
  active 2027-06-20, preparing 2027-06-21,
  `PRE_OPEN/REPORTS_AGGREGATED/PENDING` stopped 상태다.
- D5 성숙 change 2는 source `STRESS / 0.00500000`, observed
  `1.00000000`, source 발행·유통 `3,000,000 / 1,500,000주`,
  source underwriter 0주, close run 390, source date 2027-06-20,
  effective date 2027-06-21을 기록했다.
- 계약 1의 MATURE 종목은 DEMO001~005, 정확히 5/8개다. 목표계약의
  발행주식 577,289,815주, 시총 44.594조원, 목표 거래량
  3,699,844주, 대표계정 150명·대표인구 15,000명 계약은 변하지 않았다.

D6·D7은 현재 원장을 다시 읽어 아래 시작점으로 고정한다.

| 항목 | DEMO006 | DEMO007 |
| --- | ---: | ---: |
| lifecycle / 계약 분산율 | STRESS / 0.00500000 | STRESS / 0.00500500 |
| 현재 발행·유통주식 | 1,250,000 / 625,000주 | 400,000 / 200,000주 |
| 인수계정·계약 | 179 / 계약 6 | 180 / 계약 7 |
| 인수계정 잔량 | 621,875주 | 198,999주 |
| 이미 분산된 유통주식 | 3,125주 | 1,001주 |
| 전용 LP mandate·계정 | 6 / 183 | 7 / 184 |
| LP 현재 보유 | 2,903주 | 934주 |
| 현재가 / 목표가격 | 41,800 / 258,000원 | 122,500 / 755,000원 |
| 목표 기준 일거래량 | 151,846주 | 48,591주 |
| 열린 주문 / 예약수량 | 0 / 0 | 0 / 0 |

- D6의 5% 절대량은 31,250주이므로 현재 3,125주를 제외한 첫 신규량은
  28,125주다. 이후 10·25·50·75·100% 신규량은 각각
  31,250·93,750·156,250·156,250·156,250주다.
- D7의 5% 절대량은 10,000주이므로 legacy 1주를 포함한 현재
  1,001주를 제외한 첫 신규량은 8,999주다. 이후 10·25·50·75·100%
  신규량은 각각 10,000·30,000·50,000·50,000·50,000주다.
- D6의 중립 policy v3은 신규 checkpoint 활성화 시 공식 정책 전환
  서비스가 은퇴시킨다. 첫 28,125주를 LP183이 인수하는 역할 수용력은
  자동·기관·LP·수동 모두 PASS이며, 가장 좁은 수동 역할 headroom은
  37,150,173,283.09원이다.
- D7에는 V3 intent 13 한 건이 비정상적으로 남아 있다. 2027-02-09
  deadline의 SELL 5주 intent이고 child 2937824는 이미
  `CANCELLED / filled 0`, intent의 `remaining_quantity=0`인데
  `status=ACTIVE`, `open_quantity=5`다. 이를 SQL로 직접 수정하지 않고
  V4 stale-intent reconciliation·감사 경로로 닫아 active intent 0을
  확인하기 전에는 D7 성숙 전환을 허용하지 않는다.

D6 5%만 다음 단일 레버로 실행한다. 현재 reports gate에서 policy v4와
분배 plan 6을 2027-06-21 효력으로 예약한 뒤, EOD batch를 다시 올려
이미 집계된 reports에서 같은 날 개장까지만 재개한다. regular stopped
상태에서 완료 오케스트레이터의 무변경 검사를 통과한 뒤 실제 체결한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=6 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=183 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=28125 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.05,
    "changeReason": "Directly couple the DEMO006 5 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/6/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 179,
    "targetLiquidityMandateId": 6,
    "fundingSourceAccountId": 164,
    "targetQuantity": 28125,
    "changeReason": "Move the exact DEMO006 5 percent checkpoint from the issue underwriter to LP183"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO006/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-06-21"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/6/schedule

STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --eod-transition >/tmp/stock-v4-d6-5pct-open.log 2>&1 &
eod_pid=$!

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh

kill "${eod_pid}"
wait "${eod_pid}" || true

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=6 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=6 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D6 5% 직접 결합 계획 6 실제 완료

- policy v4와 계획 6은 2027-06-21 효력으로 활성화됐고,
  2027-06-21~22 두 거래일에 15,184주와 12,941주를 체결해 목표
  28,125주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 11체결, 28,125주,
  1,183,502,750원으로 대칭이다. 계획 6은
  `submitted_quantity=filled_quantity=28125`,
  `status=COMPLETED`, `open_slot=NULL`,
  `FILLED_TARGET_REACHED`다.
- LP183의 opening cash 134,053,600원을 먼저 사용했으므로
  `filled_amount=1,183,502,750원`과 달리 LP164→LP183 현금 원장은
  WITHDRAW·DEPOSIT 각각 10건, 1,049,449,150원이다. 두 금액의 차이가
  opening cash와 정확히 같다.
- 인수계정 179는 621,875주에서 593,750주, LP183은 2,903주에서
  31,028주가 됐다. 전체 보유는 발행주식 1,250,000주, 예약수량과 열린
  주문은 0이다. 계약 6은 `ALLOCATED`, policy v4는 `RETIRED`다.
- 다음 10% 신규량 31,250주에 대한 역할 수용력은 네 역할 모두 PASS다.
  적용 후 LP 역할 headroom은 25,809,540,496,694.66원, 수동 역할
  headroom은 37,150,173,283.09원이다.

D6 10%는 policy v5·plan 7·2027-06-23 효력, 신규량 31,250주만
다음 레버로 고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=6 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=183 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=31250 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.10,
    "changeReason": "Directly couple the DEMO006 10 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/6/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 179,
    "targetLiquidityMandateId": 6,
    "fundingSourceAccountId": 164,
    "targetQuantity": 31250,
    "changeReason": "Move the exact DEMO006 10 percent checkpoint from the issue underwriter to LP183"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO006/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-06-23"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/7/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=7 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=7 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D6 10% 직접 결합 계획 7 실제 완료

- policy v5와 계획 7은 2027-06-23 효력으로 활성화됐고,
  2027-06-23~25의 3거래일에 15,184주, 15,184주, 882주를 체결해
  신규량 31,250주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 13체결, 31,250주,
  1,333,122,400원으로 대칭이며 현금 원장의 WITHDRAW·DEPOSIT도 각각
  13건, 같은 금액이다. 계획 7은 `COMPLETED`,
  `open_slot=NULL`, `FILLED_TARGET_REACHED`다.
- 인수계정 179는 562,500주, LP183은 62,278주가 됐고 전체 보유
  1,250,000주, 예약·열린 주문 0이다. 계약 6은 `ALLOCATED`,
  policy v5는 `RETIRED`다.
- 다음 25% 신규량 93,750주에 대한 역할 수용력은 네 역할 모두 PASS다.
  적용 후 LP 역할 headroom은 25,351,086,622,694.66원이며 수동 역할
  headroom은 변함없이 37,150,173,283.09원이다.

D6 25%는 policy v6·plan 8·2027-06-26 효력, 신규량 93,750주만
다음 레버로 고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=6 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=183 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=93750 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.25,
    "changeReason": "Directly couple the DEMO006 25 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/6/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 179,
    "targetLiquidityMandateId": 6,
    "fundingSourceAccountId": 164,
    "targetQuantity": 93750,
    "changeReason": "Move the exact DEMO006 25 percent checkpoint from the issue underwriter to LP183"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO006/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-06-26"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/8/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=8 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=10 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=8 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=10 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D6 25% 직접 결합 계획 8 실제 완료

- policy v6과 계획 8은 2027-06-26 효력으로 활성화됐고,
  2027-06-26~2027-07-02의 7거래일에 최초 6일 15,184주씩,
  마지막 날 2,646주를 체결해 신규량 93,750주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 37체결, 93,750주,
  4,118,142,300원으로 대칭이며 현금 원장도 같은 건수·금액이다.
  계획 8은 `COMPLETED`, `open_slot=NULL`,
  `FILLED_TARGET_REACHED`다.
- 인수계정 179는 468,750주, LP183은 156,028주가 됐고 전체 보유
  1,250,000주, 예약·열린 주문 0이다. 계약 6은 `ALLOCATED`,
  policy v6은 `RETIRED`다.
- 다음 50% 신규량 156,250주의 역할 수용력은 네 역할 모두 PASS다.
  적용 후 LP 역할 headroom은 24,586,996,660,694.66원이고 수동 역할
  headroom은 37,150,173,283.09원이다.

D6 50%는 policy v7·plan 9·2027-07-03 효력, 신규량 156,250주만
다음 레버로 고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=6 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=183 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=156250 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.50,
    "changeReason": "Directly couple the DEMO006 50 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/6/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 179,
    "targetLiquidityMandateId": 6,
    "fundingSourceAccountId": 164,
    "targetQuantity": 156250,
    "changeReason": "Move the exact DEMO006 50 percent checkpoint from the issue underwriter to LP183"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO006/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-07-03"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/9/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=9 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=9 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D6 50% 직접 결합 계획 9 실제 완료

- policy v7과 계획 9는 2027-07-03 효력으로 활성화됐고,
  2027-07-03~13의 11거래일에 최초 10일 15,184주씩, 마지막 날
  3,036주+1,374주로 4,410주를 체결해 신규량 156,250주를 정확히
  채웠다.
- 인수 SELL과 LP BUY는 각각 62체결, 156,250주,
  7,249,097,700원으로 대칭이며 현금 원장도 같은 건수·금액이다.
  계획 9는 `COMPLETED`, `open_slot=NULL`,
  `FILLED_TARGET_REACHED`다.
- 인수계정 179는 312,500주, LP183은 312,278주가 됐고 전체 보유
  1,250,000주, 예약·열린 주문 0이다. 계약 6은 `ALLOCATED`,
  policy v7은 `RETIRED`다.
- 다음 75% 신규량 156,250주의 역할 수용력은 네 역할 모두 PASS다.
  적용 후 LP 역할 headroom은 23,822,906,698,694.66원이고 수동 역할
  headroom은 37,150,173,283.09원이다.

D6 75%는 policy v8·plan 10·2027-07-14 효력, 신규량 156,250주만
다음 레버로 고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=6 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=183 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=156250 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.75,
    "changeReason": "Directly couple the DEMO006 75 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/6/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 179,
    "targetLiquidityMandateId": 6,
    "fundingSourceAccountId": 164,
    "targetQuantity": 156250,
    "changeReason": "Move the exact DEMO006 75 percent checkpoint from the issue underwriter to LP183"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO006/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-07-14"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/10/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=10 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=10 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D6 75% 직접 결합 계획 10 실제 완료

- policy v8과 계획 10은 2027-07-14 효력으로 활성화됐고,
  2027-07-14~24의 11거래일에 최초 10일 15,184주씩, 마지막 날
  3,036주+1,374주로 4,410주를 체결해 신규량 156,250주를 정확히
  채웠다.
- 인수 SELL과 LP BUY는 각각 62체결, 156,250주,
  7,760,729,400원으로 대칭이며 현금 원장도 같은 건수·금액이다.
  계획 10은 `COMPLETED`, `open_slot=NULL`,
  `FILLED_TARGET_REACHED`다.
- 인수계정 179는 156,250주, LP183은 468,528주가 됐고 전체 보유
  1,250,000주, 예약·열린 주문 0이다. 계약 6은 `ALLOCATED`,
  policy v8은 `RETIRED`다.
- 최종 100% 신규량 156,250주의 역할 수용력은 네 역할 모두 PASS다.
  적용 후 LP 역할 headroom은 23,058,816,736,694.66원이고 수동 역할
  headroom은 37,150,173,283.09원이다.

D6 100%는 policy v9·plan 11·2027-07-25 효력, 신규량 156,250주만
마지막 레버로 고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=6 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=183 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=156250 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 1.00,
    "changeReason": "Directly couple the DEMO006 100 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/6/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 179,
    "targetLiquidityMandateId": 6,
    "fundingSourceAccountId": 164,
    "targetQuantity": 156250,
    "changeReason": "Move the exact DEMO006 100 percent checkpoint from the issue underwriter to LP183"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO006/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-07-25"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/11/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=11 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=11 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D6 100% 직접 결합 계획 11 실제 완료

- policy v9과 계획 11은 2027-07-25 효력으로 활성화됐고,
  2027-07-25~2027-08-04의 11거래일에 최초 10일 15,184주씩,
  마지막 날 3,036주+1,374주로 4,410주를 체결해 신규량
  156,250주를 정확히 채웠다.
- 인수 SELL과 LP BUY는 각각 62체결, 156,250주,
  8,623,195,400원으로 대칭이며 현금 원장도 LP164 WITHDRAW와
  LP183 DEPOSIT 각각 62건, 8,623,195,400원이다.
- 계획 11은 `submitted_quantity=filled_quantity=156250`,
  `filled_amount=transferred_cash_amount=8623195400.00`,
  `COMPLETED/FILLED_TARGET_REACHED`, 열린 슬롯 0이다.
- 인수계정 179의 DEMO006은 0주, LP183은 624,778주가 됐고,
  전체 보유 1,250,000주는 발행주식 1,250,000주와 정확히 같다.
  예약수량과 열린 DEMO006 주문은 0이다.
- 계약 6은 `COMPLETED`, policy v9은 `RETIRED`다. 과거 D7 intent
  13도 공식 장마감 reconciliation이 자식 `CANCELLED / filled 0`을
  반영해 `EXPIRED`, `open_quantity=0`, `remaining_quantity=5`,
  자식 연결 없음으로 닫았다. 2027-08-04까지 deadline이 지난
  `ACTIVE` intent는 0건이다.
- 다음 종목부터 장전 인수정책 활성화는 같은 `contract_version`의 전역
  `SCHEDULED` 분산계획 1건과 종목·인수계정·신규수량·기준 거래량·일일
  수량·단일 주문량·source 시작/예약수량·효력일이 모두 정확히 같아야
  한다. 하나라도 다르면 계약·정책 변경 전 전체 rollback한다.
- 분산 source 주문은 주문 row의 `origin_type`뿐 아니라 전략원장의
  `origin_type`과 소유 메타데이터까지 대사한다. 수동 source에 전략원장이
  붙거나 인수 source 전략원장이 `ISSUE_UNDERWRITER`가 아니면 계획을
  활성화하지 않는다.
- 완료 runner의 거래일 상한은 고정 20일 기본값을 제거했다. 현재 거래일
  기체결량, 남은 수량, 일일 한도로 필요한 거래일을 계산하고, 운영자가
  지정한 override가 계산 최소값보다 작으면 실행 전 차단한다. 실행 중에는
  종목·계약 version·목표수량·일일/단일 한도·효력일 불변성도 매일 확인한다.
- 위 방어선과 장마감 stale-intent reconciliation을 함께 검증한 focused
  batch 테스트는 53건, skip/failure/error 0으로 통과했고 runner는
  `bash -n`과 세 저장소 `diff --check`를 통과했다.

D6의 다음 단일 변경값은 lifecycle `STRESS → MATURE`다. 완료 체결일
2027-08-04의 장을 `REPORTS_AGGREGATED`까지 공식 마감하고 다음 장을
열지 않은 상태에서 아래 명령으로 전환한다.

```bash
STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --eod-transition >/tmp/stock-v4-d6-maturity-eod.log 2>&1 &
eod_pid=$!

curl -sS -X PATCH \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"action":"TODAY_MARKET_CLOSE"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/simulation-clock

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh --stop-after-reports

kill "${eod_pid}"
wait "${eod_pid}" || true

STOCK_V4_REPLAY_ALLOW_MATURITY_PROMOTION=YES \
STOCK_V4_REPLAY_SCALED_MARKET_CONTRACT_VERSION=1 \
STOCK_V4_REPLAY_SYMBOL=DEMO006 \
STOCK_V4_REPLAY_MATURITY_REASON='Promote DEMO006 after the exact 100 percent underwriter-to-LP distribution and completed 2027-08-04 close' \
  bash scripts/promote-stock-v4-replay-symbol-mature.sh
```

### 2026-07-31 — D6 MATURE 실제 완료와 D7 5% 실행 계획

- 2027-08-04 장마감 close run 435와 DEMO006 일봉
  `4,410주 / 256,799,400원`을 `REPORTS_AGGREGATED`까지 생성했고,
  다음 장은 열지 않았다.
- D6 성숙 change 3은 source `STRESS / 0.00500000`, observed
  `1.00000000`, source 발행·유통 `1,250,000 / 625,000주`,
  source underwriter 0주, close run 435, source date 2027-08-04,
  effective date 2027-08-05를 기록했다.
- 계약 1의 MATURE 종목은 DEMO001~006, 정확히 6/8개다.
  KOSPI 1/100 목표의 발행주식 577,289,815주, 시총 44.594조원,
  목표 거래량 3,699,844주, 대표계정 150명·대표인구 15,000명은
  그대로 유지된다.
- D7의 과거 intent 13은 직접 SQL 없이 장마감 reconciliation으로
  `EXPIRED`가 됐다. 따라서 D7 첫 checkpoint의 차단 조건은
  `ACTIVE` intent 0, 열린 주문 0, 예약 0으로 해소됐다.

D7 5%는 현재 분산 1,001주에서 절대 목표 10,000주까지의 신규
8,999주만 바꾸는 단일 레버다. policy 활성화와 계획 생성·예약을
2027-08-05 reports gate에서 수행하고, 같은 날 개장 후 실제
ORDER_BOOK 체결로 완료한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=7 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=184 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=8999 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.05,
    "changeReason": "Directly couple the DEMO007 5 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/7/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 180,
    "targetLiquidityMandateId": 7,
    "fundingSourceAccountId": 164,
    "targetQuantity": 8999,
    "changeReason": "Move the exact DEMO007 5 percent checkpoint from the issue underwriter to LP184"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO007/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-08-05"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/12/schedule

STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --eod-transition >/tmp/stock-v4-d7-5-open.log 2>&1 &
eod_pid=$!

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh

kill "${eod_pid}"
wait "${eod_pid}" || true

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=12 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=12 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D7 5% 직접 결합 계획 12 실제 완료

- 2027-08-05~06의 2거래일에 4,859주와 4,140주를 체결해 신규
  8,999주를 정확히 채웠다. 첫날 6개, 마지막 날 5개로 BUY 체결은
  총 11건, 8,999주, 1,107,419,400원이다.
- LP184의 시작 현금 128,025,900원을 먼저 사용했기 때문에
  funding source LP164가 실제 이전한 현금은 979,393,500원이다.
  `filled_amount`와 `transferred_cash_amount`의 차이
  128,025,900원은 누락이 아니라 계획 생성 시 고정한
  `targetOpeningCash`와 정확히 일치한다.
- 인수계정 180은 198,999주에서 190,000주, LP184는 934주에서
  9,933주가 됐다. 전체 보유는 발행 400,000주와 일치하고 예약수량과
  열린 주문은 0이다. 계약 7은 `ALLOCATED`, policy v4는 `RETIRED`,
  계획 12는 `COMPLETED/FILLED_TARGET_REACHED`다.

D7 10%는 누적 절대 목표 20,000주까지 신규 10,000주만 바꾼다.
2027-08-07 효력 policy v5와 계획 13으로 예약하고, 최소 필요
3거래일보다 작은 runner 상한은 허용하지 않는다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=7 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=184 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=10000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.10,
    "changeReason": "Directly couple the DEMO007 10 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/7/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 180,
    "targetLiquidityMandateId": 7,
    "fundingSourceAccountId": 164,
    "targetQuantity": 10000,
    "changeReason": "Move the exact DEMO007 10 percent checkpoint from the issue underwriter to LP184"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO007/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-08-07"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/13/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=13 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=13 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=5 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D7 10% 직접 결합 계획 13 실제 완료

- 2027-08-07~09의 3거래일에 4,859주, 4,859주, 282주를 체결해
  신규 10,000주를 정확히 채웠다. BUY는 총 13체결, 10,000주,
  1,242,199,800원이며 현금 이전액도 동일하다.
- 인수계정 180은 180,000주, LP184는 19,933주가 됐다.
  계약 7은 `ALLOCATED`, policy v5는 `RETIRED`, 계획 13은
  `COMPLETED/FILLED_TARGET_REACHED`이고 예약·열린 주문은 0이다.

D7 25%는 누적 절대 목표 50,000주까지 신규 30,000주만 바꾼다.
2027-08-10 효력 policy v6과 계획 14로 고정하며 계산상 최소
7거래일을 사용한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=7 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=184 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=30000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.25,
    "changeReason": "Directly couple the DEMO007 25 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/7/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 180,
    "targetLiquidityMandateId": 7,
    "fundingSourceAccountId": 164,
    "targetQuantity": 30000,
    "changeReason": "Move the exact DEMO007 25 percent checkpoint from the issue underwriter to LP184"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO007/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-08-10"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/14/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=14 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=10 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=14 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=10 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D7 25% 직접 결합 계획 14 실제 완료

- 2027-08-10~16의 7거래일에 최초 6일 4,859주씩, 마지막 날
  846주를 체결해 신규 30,000주를 정확히 채웠다.
- BUY는 총 37체결, 30,000주, 3,802,614,600원이며 현금 이전액도
  같다. 인수계정 180은 150,000주, LP184는 49,933주가 됐다.
- 계약 7은 `ALLOCATED`, policy v6은 `RETIRED`, 계획 14는
  `COMPLETED/FILLED_TARGET_REACHED`이고 예약·열린 주문은 0이다.

D7 50%는 누적 절대 목표 100,000주까지 신규 50,000주만 바꾼다.
2027-08-17 효력 policy v7과 계획 15, 계산상 최소 11거래일로
고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=7 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=184 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=50000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.50,
    "changeReason": "Directly couple the DEMO007 50 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/7/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 180,
    "targetLiquidityMandateId": 7,
    "fundingSourceAccountId": 164,
    "targetQuantity": 50000,
    "changeReason": "Move the exact DEMO007 50 percent checkpoint from the issue underwriter to LP184"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO007/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-08-17"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/15/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=15 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=15 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D7 50% 직접 결합 계획 15 실제 완료

- 2027-08-17~27의 11거래일에 최초 10일 4,859주씩, 마지막 날
  971주+439주로 1,410주를 체결해 신규 50,000주를 정확히 채웠다.
- BUY는 62체결, 50,000주, 6,584,426,900원이며 현금 이전액도
  같다. 인수계정 180은 100,000주, LP184는 99,933주가 됐다.
- 계약 7은 `ALLOCATED`, policy v7은 `RETIRED`, 계획 15는
  `COMPLETED/FILLED_TARGET_REACHED`이고 예약·열린 주문은 0이다.

D7 75%는 누적 절대 목표 150,000주까지 신규 50,000주만 바꾼다.
2027-08-28 효력 policy v8과 계획 16, 계산상 최소 11거래일로
고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=7 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=184 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=50000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.75,
    "changeReason": "Directly couple the DEMO007 75 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/7/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 180,
    "targetLiquidityMandateId": 7,
    "fundingSourceAccountId": 164,
    "targetQuantity": 50000,
    "changeReason": "Move the exact DEMO007 75 percent checkpoint from the issue underwriter to LP184"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO007/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-08-28"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/16/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=16 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=16 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D7 75% 직접 결합 계획 16 실제 완료

- 2027-08-28~2027-09-07의 11거래일에 최초 10일 4,859주씩,
  마지막 날 971주+439주로 1,410주를 체결해 신규 50,000주를
  정확히 채웠다.
- BUY는 62체결, 50,000주, 6,894,426,900원이며 현금 이전액도
  같다. 인수계정 180은 50,000주, LP184는 149,933주가 됐다.
- 계약 7은 `ALLOCATED`, policy v8은 `RETIRED`, 계획 16은
  `COMPLETED/FILLED_TARGET_REACHED`이고 예약·열린 주문은 0이다.

D7 100%는 인수계정의 마지막 50,000주를 이동하는 최종 수량 레버다.
2027-09-08 효력 policy v9과 계획 17, 계산상 최소 11거래일로
고정한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=7 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=184 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=50000 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 1.00,
    "changeReason": "Directly couple the DEMO007 100 percent underwriting checkpoint to its dedicated LP"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/7/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 180,
    "targetLiquidityMandateId": 7,
    "fundingSourceAccountId": 164,
    "targetQuantity": 50000,
    "changeReason": "Move the exact DEMO007 100 percent checkpoint from the issue underwriter to LP184"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO007/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-09-08"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/17/schedule

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=17 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only

STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=17 \
STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=15 \
  bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

### 2026-07-31 — D7 100% 직접 결합 계획 17 실제 완료

- 2027-09-08~18의 11거래일에 최초 10일 4,859주씩, 마지막 날
  971주+439주로 1,410주를 체결해 마지막 50,000주를 정확히
  이동했다.
- BUY는 62체결, 50,000주, 7,204,426,900원이며 현금 이전액도
  같다. 인수계정 180은 0주, LP184는 199,933주가 됐다.
- DEMO007 전체 보유 400,000주는 발행주식 400,000주와 일치하고
  예약수량·열린 주문·ACTIVE intent는 모두 0이다.
- 계약 7은 `COMPLETED`, policy v9은 `RETIRED`, 계획 17은
  `COMPLETED/FILLED_TARGET_REACHED`다.

D7의 다음 단일 변경값은 lifecycle `STRESS → MATURE`다. 2027-09-18
완료 장을 `REPORTS_AGGREGATED`까지 만들고 다음 장을 열지 않은 상태에서
성숙 전환한다.

```bash
STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --eod-transition >/tmp/stock-v4-d7-maturity-eod.log 2>&1 &
eod_pid=$!

curl -sS -X PATCH \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"action":"TODAY_MARKET_CLOSE"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/simulation-clock

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh --stop-after-reports

kill "${eod_pid}"
wait "${eod_pid}" || true

STOCK_V4_REPLAY_ALLOW_MATURITY_PROMOTION=YES \
STOCK_V4_REPLAY_SCALED_MARKET_CONTRACT_VERSION=1 \
STOCK_V4_REPLAY_SYMBOL=DEMO007 \
STOCK_V4_REPLAY_MATURITY_REASON='Promote DEMO007 after the exact 100 percent underwriter-to-LP distribution and completed 2027-09-18 close' \
  bash scripts/promote-stock-v4-replay-symbol-mature.sh
```

### 2026-07-31 — 기존 7종목 주식수·시총 부족분 검증 강화

- 기존 종목을 유지하고 DEMO008에 부족분을 몰아 합계만 맞추는 구현을
  차단하기 위해 두 MySQL migration verifier의 종목별 계약에
  `target_tradable_shares`를 추가했다.
- DEMO001~007 중간합계를 독립적으로
  `7종목 / 발행 505,128,588주 / 유통 366,289,285주 /
  시총 39,023,153,275,600원 / 목표 거래량 3,237,364주`로 검사한다.
- 8종목 각각에 대해 `유통주식수 <= 발행주식수`와
  `발행주식수 * 기준가격 = 목표 시총`을 검사하며, 산술 불일치 종목은
  각각 0개여야 한다. 산술로 다시 합산한 시총도
  `44,594,000,000,000원`과 정확히 같아야 한다.
- 기준가격과 목표 거래량으로 파생한 일일 거래대금은
  `285,802,591,950원`이며 계약 하한 `256,330,000,000원`과 상한
  `383,210,000,000원` 사이인지 함께 검사한다.
- 격리 replay의 현재 DRAFT 계약 API를 다시 합산해 위 기존 7종목
  중간합계와 8종목 최종합계
  `577,289,815 issued / 402,369,898 tradable /
  44,594,000,000,000원 cap / 3,699,844 volume` 및 파생 거래대금이
  모두 일치함을 확인했다.
- `bash -n` 두 migration verifier, `verify-stock-initial-scope.mjs`,
  루트와 stock-back 저장소 `git diff --check`가 모두 통과했다.

### 2026-07-31 — D7 MATURE 실제 완료와 DEMO008 준비상장 수치 고정

- 2027-09-18 장마감 close run 480과 DEMO007 일봉
  `1,410주 / 207,454,900원`을 `REPORTS_AGGREGATED`까지 생성했다.
- DEMO007은 change id 4로 `STRESS → MATURE` 전환됐고 효력일은
  2027-09-19다. DRAFT 계약의 lifecycle은 DEMO001~007 `MATURE`,
  DEMO008 `PREPARING`이며 reconciliation은 `mature 7 / target 8`이다.
- 시뮬레이션 시계는 2027-09-19 00:00,
  `PRE_OPEN / REPORTS_AGGREGATED / PENDING / running=false`에서 멈췄다.
- DEMO007 인수계정 180은 0주, LP184는 199,933주이고 발행주식
  400,000주와 전체 보유합계가 일치한다. 예약수량·열린 주문·ACTIVE
  intent는 모두 0이다.

DEMO008은 최종 목표치를 한 번에 발행하지 않고 다음 source 계약만
준비 상장한다.

| 항목 | 준비 상장 source | 최종 rebase 목표 | 최종 부족분 |
| --- | ---: | ---: | ---: |
| 발행주식 | 3,807,143주 | 72,161,227주 | +68,354,084주 |
| 유통주식 | 1,903,571주 | 36,080,613주 | +34,177,042주 |
| 기준가격 | 12,530원 | 77,200원 | +64,670원 |
| 시가총액 | 47,703,501,790원 | 5,570,846,724,400원 | +5,523,143,222,610원 |

초도 역할 분리는 유통 1,903,571주와 잠금 1,903,572주로 정확히
발행주식에 대사한다. LP 0.5% seed는 내림 규칙으로 9,517주,
초기 LP 현금은 119,248,010원이다. 인수계정의 나머지 1,894,054주는
실제 ORDER_BOOK 체결로만 이동한다.

| checkpoint | 누적 분산 목표 | 직전 대비 신규 체결 | 일일 46,248주 상한 기준 최소 거래일 |
| --- | ---: | ---: | ---: |
| seed 0.5% | 9,517주 | 9,517주 | 준비배정 |
| 5% | 95,179주 | 85,662주 | 2일 |
| 10% | 190,358주 | 95,179주 | 3일 |
| 25% | 475,893주 | 285,535주 | 7일 |
| 50% | 951,786주 | 475,893주 | 11일 |
| 75% | 1,427,679주 | 475,893주 | 11일 |
| 100% | 1,903,571주 | 475,892주 | 11일 |

준비 상장과 역할 provisioning은 아래 순서로만 수행한다. 각 응답의
종목·계정·계약 식별자는 다음 명령에 하드코딩하지 않고 응답과 canonical
조회 결과를 대사한 뒤 사용한다.

```bash
curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "symbol": "DEMO008",
    "name": "주식8",
    "market": "KOSPI",
    "initialPrice": 12530,
    "issuedShares": 3807143,
    "priceLimitRate": 30,
    "initialIssueAllocation": {
      "mode": "SCALED_ROLE_SEPARATED",
      "tradableShareRate": 0.5
    }
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/order-book-instruments

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "underwritingType": "FIRM_COMMITMENT",
    "changeReason": "Stage DEMO008 for the KOSPI one-hundredth contract"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/DEMO008

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": null,
    "referenceDailyVolumeRate": 0.242954,
    "seedInventoryRate": 0.005,
    "initialCashToInventoryValue": 1.0,
    "changeReason": "Stage DEMO008 with the exact 0.5 percent LP seed"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/liquidity-mandates/DEMO008
```

`referenceDailyVolumeRate=0.242954`는 source 유통주식 1,903,571주에서
최종 종목 목표 거래량 462,480주를 얻는 비율이다. API가 생성한
`reference_daily_volume`이 462,480주와 1주라도
다르면 LP policy 변경 API로 462,480주를 명시하고 다음 장을 열기 전에
재검증한다.

준비 직후에는 아래 불변식을 모두 확인한다.

- 종목 8개지만 활성시장 종목은 아직 7개
- DEMO008 시장 `enabled=false / CLOSED`
- 발행 3,807,143주 = 보유합계 3,807,143주
- 유통 1,903,571주 = 인수 1,894,054주 + LP 9,517주
- 잠금 1,903,572주는 SYSTEM_CUSTODY 한 역할에만 존재
- 인수계약 1건 `ALLOCATED`, LP mandate 1건 `PENDING_ACTIVATION`
- 예약수량·열린 주문·ACTIVE intent 0
- 최종 발행주식 부족 68,354,084주와 최종 시총 부족
  5,523,143,222,610원은 아직 의도적으로 남아 있으며 다음 rebase 단계
  전에는 조기 충족시키지 않음

### 2026-07-31 — DEMO008 준비상장 실제 상태와 장전 lifecycle 결합 보정

- DEMO008은 실제로 source 발행 3,807,143주, 유통 1,903,571주,
  12,530원으로 생성됐다. 시장 설정은 `enabled=false / CLOSED`이므로
  아직 활성시장 종목은 DEMO001~007의 7개다.
- 인수계약 8의 계정 188은 1,894,054주, LP mandate 8의 계정 189는
  seed 9,517주와 현금 119,248,010원을 보유한다. 잠금계정 187의
  1,903,572주를 더하면 발행주식 3,807,143주와 정확히 일치한다.
- 인수계약은 `ALLOCATED`, LP mandate는 `PENDING`, LP transition은
  `PENDING_ACTIVATION`이고 예약수량·열린 주문은 모두 0이다.
- LP 정책의 `referenceDailyVolume`은 목표와 같은 462,480주,
  `maxOrderQuantity`는 3,469주다.
- 인수계약 8의 5% checkpoint policy v2는 2027-09-19 효력으로 이미
  `SCHEDULED`되어 있다. 신규 필요수량은
  `ceil(1,903,571 * 5%) - 9,517 = 85,662주`다.

여기서 장을 열기 전 코드 공백을 확인했다. 기존 LP provisioning 활성화는
시장 `enabled`와 LP 상태만 바꾸고 DRAFT 축소시장 target의
`PREPARING → STRESS`, 실제 seed 분산율, activation date를 원자적으로
바꾸지 않는다. 이 상태로 개장하면 DEMO008은 거래 가능해져도
`ScaledMarketLiquidityDistributionPlanService`가 PREPARING lifecycle을
거절하므로 5% 실제 분산계획을 만들 수 없다.

따라서 다음 단일 코드 변경을 먼저 적용한다.

1. 장전 LP `PROVISION` 트랜잭션에서 동일 symbol의 DRAFT target이 없으면
   기존 일반 종목 동작을 그대로 유지한다.
2. DRAFT target이 있으면 정확히 한 건이어야 하고
   `PREPARING / rate=0 / activation_date=NULL`이어야 한다.
3. target의 pre-rebase 발행·유통·가격과 실 instrument/price를 대사한다.
4. LP seed 수량은 mandate 목표 및 실보유와 같고, transition source는
   인수계정이어야 하며 `인수보유 + LP보유 = 유통주식`이어야 한다.
5. 위 조건을 모두 만족할 때만 실제 `LP보유 / 유통주식`을 소수점
   8자리 반올림한 값으로 기록하고 lifecycle을 `STRESS`,
   activation date를 준비 거래일로 바꾼다.
6. target, 시장, LP mandate, transition, policy 활성화 중 하나라도
   실패하면 같은 트랜잭션 전체를 rollback한다.

구현 후 장 전환 전에 아래 focused 회귀와 격리 상태 재검증을 수행한다.

```bash
./gradlew :stock-batch-service:test \
  --tests stock.batch.service.automarket.biz.LiquidityProviderScheduledPolicyActivationServiceTest \
  --tests stock.batch.service.automarket.biz.MarketRoleScheduledActivationServiceTest

curl -sS \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  'http://127.0.0.1:30490/api/stock/v1/markets/order-book-market?includeConfigs=true&includeTodayExecution=false'

curl -sS \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/overview
```

focused 테스트는 5건을 포함해 모두 통과했다. 정상 경로는 target·시장·LP
mandate·transition·policy가 함께 활성화되고, pre-rebase 가격이 1원이라도
다른 실패 경로는 다섯 상태가 모두 원래 값으로 rollback됨을 검증한다.

현재 5% 인수정책은 LP lifecycle 결합 코드보다 먼저 예약돼 분산계획이
아직 없는 순서 역전 상태다. 이 정책을 그대로 두면 장전 활성화가 fail-close
되므로, 계약은 `ALLOCATED`로 유지한 채 SCHEDULED policy v2만 공식
suspend API로 취소한다. DEMO008 listing/LP/lifecycle만 2027-09-19에
먼저 활성화하고, 9월 19일 완료장 reports gate에서 5% 정책과 분산계획을
같은 다음 개장일에 다시 결합한다.

```bash
curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "changeReason":
      "Cancel the premature DEMO008 5 percent checkpoint before atomic listing lifecycle activation"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/8/supply/suspend

db_password="$(
  awk '/^[[:space:]]+password:/ {
    sub(/^[^:]+:[[:space:]]*/, "");
    print;
    exit
  }' stock-back-service/src/main/resources/application-local.yml
)"
export STOCK_MYSQL_HOST=kimd0.iptime.org
export STOCK_MYSQL_PORT=23306
export STOCK_MYSQL_USER=root
export STOCK_MYSQL_PASSWORD="${db_password}"
export STOCK_MYSQL_BIN=/opt/homebrew/Cellar/mysql-client/9.6.0/bin/mysql
export STOCK_MYSQL_REPLAY_SCHEMA=STOCK_V4_REPLAY_20260731_CODEX4
export STOCK_MYSQL_REPLAY_BATCH_SCHEMA=STOCK_V4_REPLAY_BATCH_20260731_CODEX4
export STOCK_BATCH_INTERNAL_TOKEN=local-stock-batch-internal-token

STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --eod-transition >/tmp/stock-v4-d8-listing-open.log 2>&1 &
eod_pid=$!

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh

kill "${eod_pid}"
wait "${eod_pid}" || true
```

장전 원자 전환 결과는 다음과 같다.

- DEMO008 시장 `enabled=true / CLOSED`
- LP mandate 8 `ACTIVE`, transition `LIVE_ACTIVE`, activation
  `2027-09-19T05:30:00`
- DRAFT target `STRESS`, activation date `2027-09-19`
- 실제 seed 비율 `9,517 / 1,903,571 = 0.00499955`
- 인수계정 1,894,054주, LP 9,517주, 잠금 1,903,572주
- 열린 주문과 예약수량 0

첫 readiness는 `PRICE_SNAPSHOT=1`로 fail-close 됐다. 원인은 결합 코드가
아니라 시간 순서다. 2027-09-18 close snapshot은 당시 활성 7종목만
고정했고, DEMO008은 다음 날 05:30에 처음 활성화됐다. 따라서 새 종목은
의도적으로 과거 close snapshot이 없지만 readiness가 이를 기존 종목의
누락과 구분하지 못했다.

과거 스냅샷을 조작해 만들지 않는다. readiness에서 다음 조건을 모두
만족하는 “당일 최초 활성화 scaled listing”만 이전 close snapshot
예외로 인정한다.

1. 동일 symbol이 DRAFT 축소시장 target에 정확히 존재
2. lifecycle `STRESS`, activation date가 현재 preparing business date
3. pre-rebase 발행·유통·가격이 현재 instrument와 price에 정확히 일치
4. 실제 seed 분산율이 0보다 크고 1보다 작음
5. 기존 fence·share supply·regime·role checks는 예외 없이 그대로 통과

일반 활성 종목의 snapshot 누락, 날짜 불일치, 가격·주식수 불일치는 계속
`PRICE_SNAPSHOT` 실패다. 구현 후 아래 테스트와 공식 EOD phase retry로
중단된 cycle 1104를 이어간다.

```bash
./gradlew :stock-batch-service:test \
  --tests stock.batch.service.marketclose.biz.PostCloseReadinessServiceTest \
  --tests stock.batch.service.automarket.biz.LiquidityProviderScheduledPolicyActivationServiceTest

curl -sS -X POST \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  http://127.0.0.1:30490/api/stock/v1/markets/batch-jobs/eod/cycles/1104/retry
```

구현은 과거 snapshot을 합성하지 않고 readiness의 신규 상장 판정만
좁게 보정했다. 같은 준비일에 처음 활성화된 DRAFT 계약의 `STRESS`
종목이면서 pre-rebase 발행주식·유통주식·초기가·현재가·전일가가 모두
일치할 때만 직전 close snapshot 부재를 허용한다. 이와 함께 직접
재기준화 단계가 반쪽만 적용된 채 개장하지 않도록
`SCALED_MARKET_REBASE` 검사를 추가했다.

2026-07-31 집중 회귀 결과:

```bash
./gradlew :stock-batch-service:test \
  --tests stock.batch.service.marketclose.biz.PostCloseReadinessServiceTest \
  --tests stock.batch.service.automarket.biz.LiquidityProviderScheduledPolicyActivationServiceTest \
  --tests stock.batch.service.automarket.biz.MarketRoleScheduledActivationServiceTest

git -C stock-batch-service diff --check
```

- Gradle `BUILD SUCCESSFUL`
- 관련 테스트 3개 클래스 전체 통과
- 당일 상장 정확 일치 통과, 기준가격 불일치 `PRICE_SNAPSHOT=1`
  fail-close 확인
- 미완료 share/price rebase와 실패한 due plan은
  `SCALED_MARKET_REBASE` fail-close 확인
- `git diff --check` 통과

기존 EOD 배치가 종료돼 `30491` listener가 없는 것을 확인한 뒤, 새
class로 격리 배치만 재기동하고 실패 cycle을 공식 retry한다. 실제
재개 명령은 다음으로 고정한다.

```bash
lsof -nP -iTCP:30491 -sTCP:LISTEN

db_password="$(
  awk '/^[[:space:]]+password:/ {
    sub(/^[^:]+:[[:space:]]*/, "");
    print;
    exit
  }' stock-back-service/src/main/resources/application-local.yml
)"
export STOCK_MYSQL_HOST=kimd0.iptime.org
export STOCK_MYSQL_PORT=23306
export STOCK_MYSQL_USER=root
export STOCK_MYSQL_PASSWORD="${db_password}"
export STOCK_MYSQL_BIN=/opt/homebrew/Cellar/mysql-client/9.6.0/bin/mysql
export STOCK_MYSQL_REPLAY_SCHEMA=STOCK_V4_REPLAY_20260731_CODEX4
export STOCK_MYSQL_REPLAY_BATCH_SCHEMA=STOCK_V4_REPLAY_BATCH_20260731_CODEX4
export STOCK_BATCH_INTERNAL_TOKEN=local-stock-batch-internal-token

STOCK_V4_REPLAY_BATCH_PORT=30491 \
STOCK_V4_REPLAY_ALLOW_EOD_TRANSITION=YES \
  bash scripts/run-stock-v4-replay-batch.sh --eod-transition

curl -sS -X POST \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  http://127.0.0.1:30490/api/stock/v1/markets/batch-jobs/eod/cycles/1104/retry

STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh
```

첫 새-code 재시도에서 `PRICE_SNAPSHOT`과 `SCALED_MARKET_REBASE`는 실제
cycle 1104에서 모두 통과했다. 다음 실패는
`AUTO_MARKET_PROFILE_QUEUE=1`이었다. EOD 격리 모드가 프로필 큐를
in-memory로 두므로 프로세스 재시작 뒤 큐가 비었고, 이미
`AUTO_MARKET_PREPARED`까지 진행한 cycle은 원래 준비 job을 되돌려
실행할 수 없었다.

readiness 직전 bounded DB schedule projection으로 프로필 큐를 다시
채우도록 coordinator를 보강하되, 기존
`reconcileAutoMarketProfileQueueForPreOpen`의
`MARKET_DATA_PREPARED` phase guard는 느슨하게 만들지 않는다. 별도
`recoverAutoMarketProfileQueueForReadiness` launcher가
`AUTO_MARKET_PREPARED`만 허용하고 동일 bounded pre-open task를 새
phase revision으로 실행한다.

이 분리를 하지 않고 기존 launcher를 호출한 첫 시도는 다음 오류로
fail-close 됐다.

```text
Post-close phase job requires MARKET_DATA_PREPARED:
cycleId=1104, phase=AUTO_MARKET_PREPARED
```

phase별 launcher 분리 후 다음 회귀를 고정한다.

```bash
./gradlew :stock-batch-service:test \
  --tests stock.batch.service.batch.common.support.StockBatchJobLauncherTest \
  --tests stock.batch.service.scheduler.PostCloseCoordinatorSchedulerTest \
  --tests stock.batch.service.automarket.biz.AutoMarketProfileQueueReconcileServiceUnitTest \
  --tests stock.batch.service.marketclose.biz.PostCloseReadinessServiceTest
```

- Gradle `BUILD SUCCESSFUL`
- queue 복구 성공 시 readiness 실행 확인
- queue 복구 실패 시 readiness 미실행 확인
- 기존 prepare launcher와 readiness recovery launcher의 phase guard
  분리 확인

runtime에는 이전 class를 읽은 배치가 남아 있으므로, 격리 replay
schema와 `30491` listener를 다시 확인한 뒤 해당 Java 프로세스만
종료하고 위 재기동 명령을 반복한다. cycle 1104가 다시
`AUTO_MARKET_PREPARED / FAILED / owner_id=NULL / RUNNING attempt=0`인
것을 확인한 뒤 official retry를 한 번만 요청한다.

실제 복구 결과 cycle 1104는 attempt 16에서 `COMPLETED`됐고
2027-09-19 06:00 정규장이 열렸다. 활성·OPEN 종목은 8개이며
`activeBusinessDate=2027-09-19`, `marketOpenReady=true`다. 최종
readiness에서 `PRICE_SNAPSHOT`, `SHARE_SUPPLY`,
`SCALED_MARKET_REBASE`, `AUTO_MARKET_PROFILE_QUEUE`를 포함한 모든
검사가 통과했다.

개장 직후 DEMO008 DB 원장을 다시 대사한 결과:

- 시장 `enabled=true / OPEN`, instrument
  `3,807,143 issued / 1,903,571 tradable / 12,530원`
- target `STRESS / activation 2027-09-19 / distributed 0.00499955`
- 인수계약 8 `ALLOCATED / policy v1`, 인수재고 1,894,054주
- LP mandate 8 `ACTIVE / LIVE_ACTIVE`, 재고 9,517주,
  현금 119,248,010원, 예약 0주
- 보관 1,903,572주를 포함한 보유합계 3,807,143주로 발행주식과 일치
- 열린 주문 0, ACTIVE intent 0, SCHEDULED 인수정책 0

따라서 첫 상장일을 완료하고 reports gate에서 5% 공급정책과 실제
역할분산계획을 같은 효력일로 결합한다. 실행 순서는 다음과 같다.

```bash
# 격리 EOD 배치를 위와 동일한 replay schema/env로 --eod-transition 기동

curl -sS -X PATCH \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"action":"TODAY_MARKET_CLOSE"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/simulation-clock

# PORTFOLIO_SETTLED 확인 후
STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh --stop-after-reports
```

성공 조건은 2027-09-20 00:00 `PRE_OPEN / REPORTS_AGGREGATED /
PENDING / running=false`, DEMO008 2027-09-19 일봉 존재, 열린 주문과
예약 0, 발행·보유 대사 일치다.

실제 결과는 위 성공 조건과 일치했다. close run 481의 DEMO008 일봉은
`0건 / 0주 / 0원 / 종가 12,530원`, 발행 3,807,143주, 유통
1,903,571주, 보유합계 3,807,143주다. 2027-09-20 00:00에 cycle
1107은 `REPORTS_AGGREGATED / PENDING`이며 close·정산·보고서가 모두
완료됐다.

5% checkpoint는 정책부터 만들지 않고 아래 explicit forecast를 먼저
통과시킨다. 이번 checkpoint의 required quantity는 누적 목표
`ceil(1,903,571 × 0.05) = 95,179주`에서 이미 LP에 seed된 9,517주를
뺀 85,662주다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=8 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=189 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=85662 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh
```

수용력과 인수재고·예약 0을 통과한 뒤에만 정책·역할분산계획을 다음
순서로 생성한다.

```bash
curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.05,
    "changeReason": "Couple the DEMO008 5 percent underwriting checkpoint to its dedicated LP after the completed listing day"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/8/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 188,
    "targetLiquidityMandateId": 8,
    "fundingSourceAccountId": 164,
    "targetQuantity": 85662,
    "changeReason": "Move the exact DEMO008 5 percent checkpoint from issue underwriter 188 to LP189"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO008/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-09-20"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/<new-plan-id>/schedule
```

정책의 `requiredCheckpointQuantity`, 계획의 `targetQuantity`, 실제 신규
필요량 85,662주는 서로 같아야 하며, 효력일도 모두 2027-09-20이어야
한다. 하나라도 다르면 개장하지 않는다.

실행 직전 동시 상태 검사에서 정책과 계획이 이미 정확히 생성돼 explicit
override 검사가 중단됐다. 중복 생성은 하지 않았다. 실제 상태는
인수계약 8 `STABILIZING / policy v2 ACTIVE / effective 2027-09-20 /
required 85,662 / daily 46,248 / child 9,249`, 분산계획 18
`SCHEDULED / target 85,662 / effective 2027-09-20 / open_slot=1`이다.

따라서 DB의 ACTIVE policy를 source of truth로 사용하는 아래 재검사를
수행한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=8 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=189 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh
```

여기서 최소 여유 33,247,155,367.33원은 수동 참여자 목표 AUM의 1%다.
모든 경제 역할이 이 여유를 보존해야 다음 장을 연다.

실제 ACTIVE policy forecast는 통과했다.

| 역할 | checkpoint 반영 후 목표 주식가치 | 목표 AUM | 잔여 여유 |
| --- | ---: | ---: | ---: |
| 자동참여자 | 6,542,298,595,800원 | 16,006,366,331,295.49원 | 9,464,067,735,495.49원 |
| 기관 | 10,883,706,300원 | 967,583,526,895.36원 | 956,699,820,595.36원 |
| LP | 18,813,486,673,500원 | 38,885,276,544,394.66원 | 20,071,789,870,894.66원 |
| 수동참여자 | 3,287,565,363,450원 | 3,324,715,536,733.09원 | 37,150,173,283.09원 |

가장 작은 수동참여자 여유도 요구한 1% buffer
33,247,155,367.33원을 3,903,017,915.76원 초과한다. 역할별 수치
부족분은 0이다.

계획 18을 활성화하기 위해 reports gate에서 다음 장까지 진행하되 거래
batch는 아직 켜지 않는다.

```bash
# 격리 EOD batch를 --eod-transition으로 기동한 뒤
STOCK_V4_REPLAY_ALLOW_EOD_ADVANCE=YES \
  bash scripts/run-stock-v4-eod-to-next-open.sh
```

성공 조건은 2027-09-20 06:00 정규장, 계획 18 `ACTIVE`,
인수정책 v2 `ACTIVE`, 종목 target 분산율은 아직 seed
0.00499955 그대로, 열린 주문·예약 0이다.

실제 DB는 2027-09-20 06:00 정규장 정지 상태이고 계획 18은
`SCHEDULED / target 85,662 / submitted 0 / filled 0 /
open_slot=1`이다. 계획 18의 숫자를 다른 checkpoint와 섞지 않도록
최대 3거래일 fail-close 상한을 두고 다음 명령을 먼저 읽기 전용으로,
통과한 경우에만 실제로 실행한다.

```bash
db_password="$(
  awk '/^[[:space:]]+password:/ {
    sub(/^[^:]+:[[:space:]]*/, "")
    print
    exit
  }' stock-back-service/src/main/resources/application-local.yml
)"

export STOCK_MYSQL_HOST=kimd0.iptime.org
export STOCK_MYSQL_PORT=23306
export STOCK_MYSQL_USER=root
export STOCK_MYSQL_PASSWORD="${db_password}"
export STOCK_MYSQL_BIN=/opt/homebrew/Cellar/mysql-client/9.6.0/bin/mysql
export STOCK_MYSQL_REPLAY_SCHEMA=STOCK_V4_REPLAY_20260731_CODEX4
export STOCK_MYSQL_REPLAY_BATCH_SCHEMA=STOCK_V4_REPLAY_BATCH_20260731_CODEX4
export STOCK_BATCH_INTERNAL_TOKEN=local-stock-batch-internal-token
export STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES
export STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=18
export STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=3

bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only
bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

계산상 필요한 장 수는 `ceil(85,662 / 46,248) = 2일`이다. 3일은
수량 목표가 아니라 조기 종료 실패를 검출하기 위한 실행 상한이다.
완료 조건은 계획 18 `COMPLETED / submitted=filled=85,662 /
open_slot=0`, 인수계정 1,808,392주, LP 95,179주, LP 누적 분산율
정확히 5%, 열린 주문·예약 0이다.

`--check-only`는 `derivedTradingDays=2 / guard=3`으로 통과했다. 첫 실제
실행은 주문 생성 전에 account 188의 `user_key`가 남아 있음을 발견하고
중단됐다. 이 계정은 현재 코드가 `user_key=NULL`로 만드는 비로그인
인수계정이지만, DEMO008을 해당 코드 보정 직전에 생성해 격리 DB 한 행만
구형 identity를 보유한 상태다. 계획 18은 여전히
`SCHEDULED / submitted=0 / filled=0`, 주문·예약은 0이다.

운영 DB나 다른 계정을 건드리지 않고 정확히 account 188 /
`UW-DEMO008`만 현재 코드 계약으로 맞춘다. 전용 복구 스크립트는 격리
schema 이름, 정지 시계, 계약·참여자·매핑의 정확한 결합, 열린 주문 0,
예약 0을 모두 확인한 뒤 허용된 구형 user key 또는 NULL만 NULL로
갱신한다.

```bash
export STOCK_V4_REPLAY_ALLOW_ISSUE_UNDERWRITER_IDENTITY_REPAIR=YES
export STOCK_V4_REPLAY_ISSUE_UNDERWRITER_ACCOUNT_ID=188
export STOCK_V4_REPLAY_ISSUE_UNDERWRITER_SYMBOL=DEMO008

bash scripts/repair-stock-v4-replay-issue-underwriter-identity.sh
```

성공 후 account 188의 account code, role, participant, self-trade group,
보유수량은 불변이고 `user_key`만 NULL이어야 한다. 그 뒤 위
completion runner의 `--check-only`를 다시 통과시킨 다음 실제 배분을
재개한다.

실제 복구와 5% 배분은 모두 완료됐다. 신규 인수계정 생성 코드는 이제
`account_code`만 시스템 식별자로 사용하고 `user_key=NULL`로 생성하며,
역할분리 통합테스트가 통과했다. 격리 DB account 188도 정지 시계·정확한
계약/역할 매핑·열린 주문 0·예약 0을 확인한 뒤 같은 계약으로 복구했다.

계획 18은 2027-09-20에 46,248주, 2027-09-21에 39,414주를 체결해
2거래일 합계 85,662주를 정확히 채웠다. 결과는 다음과 같다.

- 계획 18: `COMPLETED / submitted=filled=85,662 /
  FILLED_TARGET_REACHED / open_slot 없음`
- 인수정책 v2: `RETIRED`, 인수계약 8: `ALLOCATED`
- 인수계정 188: 1,808,392주, LP 계정 189: 95,179주
- 인수+LP: 1,903,571주로 유통주식과 정확히 일치
- 잠금보관 1,903,572주를 포함한 전체 보유: 3,807,143주로 발행주식과
  정확히 일치
- 실제 계약 API: 누적 분산 95,179주, 분산율 5.0000%, 이번 정책 체결
  85,662주, 주문 11건, 취소 0건
- 열린 주문 0, 예약주식 0, ACTIVE intent 0

`stock_scaled_market_symbol_target.distributed_tradable_share_rate`는
checkpoint별 실제 체결률이 아니라 준비상장 lifecycle 진행값이다. 따라서
5% 완료 뒤에도 seed `0.00499955`를 유지하고, 최종 100% 분산과 MATURE
승격을 같은 트랜잭션으로 확정할 때만 `1.00000000`이 된다. 5·10·25·50·
75% 중간 checkpoint의 권위값은 인수계약 API의
`distributedTradableQuantity`, `distributedTradableShareRate`와 실제
계정별 보유합계다.

다음 단일 수치 레버는 10% checkpoint다. 누적 목표는
`ceil(1,903,571 × 10%) = 190,358주`, 현재 LP 95,179주이므로 신규
필요량은 정확히 95,179주다. 일일 한도 46,248주를 유지하면 예상
3거래일이며, 역할별 target-value/AUM 부족분과 인수재고를 다시 forecast한
뒤에만 정책 v3과 새 분산계획을 예약한다.

10% 정책과 계획에 사용한 명령 계약은 다음과 같다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=8 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=189 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=95179 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "targetDistributedTradableShareRate": 0.10,
    "changeReason": "Advance DEMO008 from the completed 5 percent checkpoint to the exact 10 percent cumulative distribution target"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/underwriting-contracts/8/supply/activate

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{
    "sourceAccountId": 188,
    "targetLiquidityMandateId": 8,
    "fundingSourceAccountId": 164,
    "targetQuantity": 95179,
    "changeReason": "Move the exact DEMO008 10 percent checkpoint increment from issue underwriter 188 to LP189"
  }' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/contracts/1/symbols/DEMO008/liquidity-distribution-plans

curl -sS -X POST \
  -H 'Content-Type: application/json' \
  -H 'X-User-Key: codex-replay-admin' \
  -H 'X-User-Role: ADMIN' \
  --data '{"effectiveBusinessDate":"2027-09-22"}' \
  http://127.0.0.1:30490/api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/19/schedule

export STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES
export STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=19
export STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=4

bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only
bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

정책 v3과 계획 19는 2027-09-22 효력으로 결합됐고 역할 수용력 검사의
모든 역할이 PASS했다. 실제 체결 결과는 다음과 같다.

| 거래일 | BUY 체결량 | 거래대금 | 체결 수 |
| --- | ---: | ---: | ---: |
| 2027-09-22 | 46,248주 | 585,962,250원 | 6 |
| 2027-09-23 | 46,248주 | 588,737,130원 | 6 |
| 2027-09-24 | 2,683주 | 34,261,910원 | 1 |
| 합계 | 95,179주 | 1,208,961,290원 | 13 |

- 계획 19: `COMPLETED / submitted=filled=95,179 /
  FILLED_TARGET_REACHED / open_slot 없음`
- 인수정책 v3: `RETIRED`, 인수계약 8: `ALLOCATED`
- 인수계정 188: 1,713,213주, LP189: 190,358주
- 누적 실제 분산율: 정확히 10%
- 발행·보유 3,807,143주, 유통분 인수+LP 1,903,571주
- 열린 주문 0, 예약주식 0, ACTIVE intent 0

다음 한 수치만 25%로 올린다. 누적 목표
`ceil(1,903,571 × 25%) = 475,893주`이므로 신규 필요량은
285,535주다. 현재 일 한도 46,248주에서 최소 7거래일이다. 정책을
만들기 전 아래 explicit forecast가 인수재고와 역할 AUM 부족분 0을
증명해야 한다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=8 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=189 \
STOCK_V4_REPLAY_REQUIRED_CHECKPOINT_QUANTITY=285535 \
STOCK_V4_REPLAY_FILLED_CHECKPOINT_QUANTITY=0 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh
```

25% 역할 수용력 forecast는 모든 역할에서 PASS했고, 정책 v4와 계획 20을
2027-09-25 효력으로 결합했다. 계획 20은 2027-09-25부터 2027-09-30까지
매일 46,248주씩 6회, 2027-10-01에 잔여 8,047주를 체결해 7거래일 합계
285,535주를 정확히 채웠다.

- 계획 20: `COMPLETED / submitted=filled=285,535 /
  FILLED_TARGET_REACHED / open_slot 없음`
- 인수정책 v4: `RETIRED`, 인수계약 8: `ALLOCATED`
- 인수계정 188: 1,427,678주, LP189: 475,893주
- 누적 실제 분산율: 정확히 25%
- 발행·보유 3,807,143주, 유통분 인수+LP 1,903,571주
- 열린 주문 0, 예약주식 0, ACTIVE intent 0

다음 단일 수치 레버는 50%다. 누적 목표는 951,786주이고, 현재
475,893주에서 필요한 증분도 475,893주다. 역할 수용력 forecast가 다시
모두 PASS한 뒤 정책 v5와 계획 21을 2027-10-02 효력으로 결합했다.
계획 21은 `daily 46,248 / child 9,249 / derived 11일 / guard 13일`이며,
preview가 아니라 실제 ORDER_BOOK 체결 완료를 다음 gate로 사용한다.

계획 21은 2027-10-02부터 2027-10-11까지 매일 46,248주씩 10회,
2027-10-12에 잔여 13,413주를 체결해 11거래일 합계 475,893주를
정확히 채웠다.

| 거래일 | BUY 체결량 | 거래대금 | 체결 수 |
| --- | ---: | ---: | ---: |
| 2027-10-02 | 46,248주 | 609,086,250원 | 6 |
| 2027-10-03 | 46,248주 | 611,861,130원 | 6 |
| 2027-10-04 | 46,248주 | 614,636,010원 | 6 |
| 2027-10-05 | 46,248주 | 617,410,890원 | 6 |
| 2027-10-06 | 46,248주 | 620,185,770원 | 6 |
| 2027-10-07 | 46,248주 | 622,960,650원 | 6 |
| 2027-10-08 | 46,248주 | 625,735,530원 | 6 |
| 2027-10-09 | 46,248주 | 628,510,410원 | 6 |
| 2027-10-10 | 46,248주 | 631,285,290원 | 6 |
| 2027-10-11 | 46,248주 | 634,060,170원 | 6 |
| 2027-10-12 | 13,413주 | 184,470,390원 | 2 |
| 합계 | 475,893주 | 6,400,202,490원 | 62 |

- 계획 21: `COMPLETED / submitted=filled=475,893 /
  FILLED_TARGET_REACHED / open_slot 없음`
- 인수정책 v5: `RETIRED`, 인수계정 188: 951,785주,
  LP189: 951,786주
- DEMO008 전체 보유 3,807,143주 = 발행주식 3,807,143주
- 인수+LP 1,903,571주 = 유통주식 1,903,571주
- 열린 주문 0, 예약 현금·주식 0, ACTIVE intent 0

다음 단일 레버는 누적 75%다. 목표 누적 LP 수량은 1,427,679주,
이번 증분은 475,893주다. 실제로 예약된 공급정책 v6과 분산계획 22는
2027-10-13 효력이고, plan numeric contract는 다시
`target 475,893 / daily 46,248 / child 9,249 / guard 13일`이다.
실행 전 다음 명령으로 예약 정책과 모든 역할 AUM headroom을 재검증했다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=8 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=189 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh

export STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES
export STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=22
export STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=13

bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh --check-only
bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

forecast 결과는 자동참여자 9.464조원, 기관 9,566.998억원,
LP 18.122조원, 수동참여자 371.502억원의 양수 headroom으로 모두
PASS했다. 다음 gate는 75% 계획의 실제 체결 완료와 인수·LP 합계의
유통주식 완전 대사다.

계획 22는 2027-10-13부터 2027-10-22까지 매일 46,248주씩 10회,
2027-10-23에 잔여 13,413주를 체결해 11거래일 합계 475,893주를
정확히 채웠다.

| 거래일 | BUY 체결량 | 거래대금 | 체결 수 |
| --- | ---: | ---: | ---: |
| 2027-10-13 | 46,248주 | 637,760,010원 | 6 |
| 2027-10-14 | 46,248주 | 640,534,890원 | 6 |
| 2027-10-15 | 46,248주 | 643,309,770원 | 6 |
| 2027-10-16 | 46,248주 | 646,084,650원 | 6 |
| 2027-10-17 | 46,248주 | 648,859,530원 | 6 |
| 2027-10-18 | 46,248주 | 651,634,410원 | 6 |
| 2027-10-19 | 46,248주 | 654,409,290원 | 6 |
| 2027-10-20 | 46,248주 | 657,184,170원 | 6 |
| 2027-10-21 | 46,248주 | 659,959,050원 | 6 |
| 2027-10-22 | 46,248주 | 662,733,930원 | 6 |
| 2027-10-23 | 13,413주 | 192,786,450원 | 2 |
| 합계 | 475,893주 | 6,695,256,150원 | 62 |

- 계획 22: `COMPLETED / submitted=filled=475,893 /
  FILLED_TARGET_REACHED / open_slot 없음`
- 인수정책 v6: `RETIRED`, 인수계정 188: 475,892주,
  LP189: 1,427,679주
- DEMO008 전체 보유 3,807,143주 = 발행주식 3,807,143주
- 인수+LP 1,903,571주 = 유통주식 1,903,571주
- 열린 주문 0, 예약 현금·주식 0, ACTIVE intent 0

다음 단일 레버는 누적 100%다. 최종 LP 목표 1,903,571주에서 현재
1,427,679주를 뺀 신규 필요량은 475,892주다. 인수정책 v7과 분산계획
23은 2027-10-24 효력으로 예약됐고 plan 수치는
`target 475,892 / daily 46,248 / child 9,249 / guard 13일`이다.

예약 뒤 역할 수용력을 다음 명령으로 다시 계산했다.

```bash
STOCK_V4_REPLAY_CONTRACT_ID=8 \
STOCK_V4_REPLAY_COUNTERPARTY_ACCOUNT_ID=189 \
STOCK_V4_ROLE_CAPACITY_MIN_HEADROOM_AMOUNT=33247155367.33 \
  bash scripts/check-stock-v4-replay-role-capacity.sh
```

결과는 자동참여자 9.464조원, 기관 9,566.998억원,
LP 17.426조원, 수동참여자 371.502억원 headroom으로 모두 PASS했다.
계획 23 완료 실행은 다음 계약으로 시작했다.

```bash
export STOCK_V4_REPLAY_ALLOW_LIQUIDITY_DISTRIBUTION_COMPLETION=YES
export STOCK_V4_REPLAY_LIQUIDITY_DISTRIBUTION_PLAN_ID=23
export STOCK_V4_REPLAY_MAX_DISTRIBUTION_DAYS=13

bash scripts/run-stock-v4-liquidity-distribution-to-completion.sh
```

별도 셸에서 같은 계획의 `--check-only`를 중복 호출한 시도는 이미 실행
중인 계획 23 lock을 감지해 다음처럼 fail-close했다.

```text
FAIL another liquidity-distribution completion runner owns
/tmp/stock-v4-liquidity-distribution-completion-STOCK_V4_REPLAY_20260731_CODEX4-23.lock
```

따라서 두 번째 실행기는 시작하지 않았고, 기존 PID 42897 한 개만 계획
23을 소유했다.

계획 23은 2027-10-24부터 2027-11-02까지 매일 46,248주씩 10회,
2027-11-03에 잔여 13,412주를 체결해 11거래일 합계 475,892주를
정확히 채웠다.

| 거래일 | BUY 체결량 | 거래대금 | 체결 수 |
| --- | ---: | ---: | ---: |
| 2027-10-24 | 46,248주 | 666,433,770원 | 6 |
| 2027-10-25 | 46,248주 | 669,208,650원 | 6 |
| 2027-10-26 | 46,248주 | 671,983,530원 | 6 |
| 2027-10-27 | 46,248주 | 674,758,410원 | 6 |
| 2027-10-28 | 46,248주 | 677,533,290원 | 6 |
| 2027-10-29 | 46,248주 | 680,308,170원 | 6 |
| 2027-10-30 | 46,248주 | 683,083,050원 | 6 |
| 2027-10-31 | 46,248주 | 685,857,930원 | 6 |
| 2027-11-01 | 46,248주 | 688,632,810원 | 6 |
| 2027-11-02 | 46,248주 | 691,407,690원 | 6 |
| 2027-11-03 | 13,412주 | 201,087,510원 | 2 |
| 합계 | 475,892주 | 6,990,294,810원 | 62 |

완료 직후 실제 원장을 다음처럼 다시 조회했다.

```bash
mysql ... -D STOCK_V4_REPLAY_20260731_CODEX4 --batch --raw -e "
SELECT DATE(execution.executed_at), SUM(execution.quantity),
       SUM(execution.quantity * execution.price), COUNT(*)
  FROM stock_order_strategy_origin origin
  JOIN stock_execution execution
    ON execution.order_id = origin.order_id
   AND execution.side = 'BUY'
   AND execution.source = 'INTERNAL_ORDER_BOOK'
 WHERE origin.role_transfer_plan_id = 23
 GROUP BY DATE(execution.executed_at)
 ORDER BY DATE(execution.executed_at);
"
```

- 계획 23: `COMPLETED / submitted=filled=475,892 /
  FILLED_TARGET_REACHED / open_slot 없음`
- 인수계약 8: `COMPLETED`, 정책 버전 7
- 인수계정 188: 0주, LP189: 1,903,571주
- DEMO008 전체 보유 3,807,143주 = 발행주식 3,807,143주
- LP 보유 1,903,571주 = 유통주식 1,903,571주
- 열린 주문 0, 전체 예약주식 0, ACTIVE intent 0

이후 2027-11-03 EOD도 중복 없이 완료됐다.

- close run 526: `COMPLETED`, cancelled order 0, holding snapshot 394,
  price rollover 1
- DEMO008 daily snapshot: BUY 13,412주, 거래대금 201,087,510원,
  open order 0, reserved buy cash 0
- maturity change 5:
  `STRESS → MATURE / observed rate 1.00000000 /
  source underwriter 0 / source close run 526`
- 효력일: 2027-11-04
- 변경 사유:
  `Promote DEMO008 after exact 100 percent real-fill distribution and
  completed 2027-11-03 close`

현재 시계는 정지된 `2027-11-04 REGULAR`이고 8개 종목 모두
`MATURE / distributed rate 1.0`이다. 따라서 DEMO008 단계는 완료됐으며
다음 단일 수치 레버는 기존 7종목을 포함한 8종목 발행·유통주식수 직접
리베이스다.

### 주식수 리베이스 실행 경로와 150명 계약 재점검

기존 7종목과 DEMO008의 발행·유통주식수를 직접 목표값으로 바꾸는
`SHARE_STRUCTURE`는 일반 `/corporate-actions/run` 호출로 실행하지 않는다.
해당 호출은 `CorporateActionJob.OPERATION_ALL`만 선택하므로
`PREOPEN_SECURITY_TRANSFORMS` 흐름의 share/price/role/contract 단계를
통과하지 않는다. 실제 적용은 장마감 full-market cycle을 소유한
`PostCloseCoordinatorScheduler`가
`StockBatchJobLauncher.applyPreOpenSecurityTransforms`를 호출하는 경로만
사용한다.

첫 coordinator 시도에서는 share plan만 `APPLIED`되고 가격·역할 plan과
활성 계약이 없으므로 최종 scaled-market validation이 의도적으로
fail-close한다. 같은 Spring Batch JobInstance를 재시작해도 모든 단계가
`allowStartIfComplete=true`라 다시 실행되므로, share 적용 뒤 가격·현금과
역할 plan을 생성·예약하고 계약에 고정한 다음 coordinator가 재시도해야
한다. share 적용만 확인하고 일반 corporate-action endpoint를 호출하거나
DB에서 가격·현금을 직접 수정하지 않는다.

share 적용 뒤 남는 `REPORTS_AGGREGATED / DEFERRED` 상태도 계획 작성
가드가 허용하는지 코드와 테스트로 고정했다. 가드는 장부 동결 전
`OPEN`, `CLOSE_REQUESTED`, `ORDER_ENTRY_CLOSED`, `EXECUTION_DRAINED`
단계만 거부하며, 다음 영업일이 정확히 준비된 `REPORTS_AGGREGATED /
DEFERRED`에서는 price-capital·role 계획 예약 permit을 반환한다.
`MarketLedgerFreezeGuardTest`의 해당 회귀 테스트를 포함한 10개 테스트가
2026-08-01에 통과했다.

실제 share plan을 만든 뒤에는 다음 전용 실행기만 사용한다. 계획 ID는
API가 반환한 실제 값으로 고정하며, 나머지 네 목표값은 계약 v1의
불변 숫자다.

```bash
export STOCK_V4_REPLAY_ALLOW_SHARE_REBASE_GATE=YES
export STOCK_V4_REPLAY_SHARE_REBASE_PLAN_ID='<actual-share-plan-id>'
export STOCK_V4_REPLAY_SCALED_MARKET_CONTRACT_VERSION=1
export STOCK_V4_REPLAY_EXPECTED_SYMBOL_COUNT=8
export STOCK_V4_REPLAY_EXPECTED_ISSUED_SHARES=577289815
export STOCK_V4_REPLAY_EXPECTED_TRADABLE_SHARES=402369898
export STOCK_V4_REPLAY_EXPECTED_MARKET_CAPITALIZATION=44594000000000

bash scripts/run-stock-v4-share-rebase-gate.sh --check-only
bash scripts/run-stock-v4-share-rebase-gate.sh
```

이 실행기는 격리 schema 이름, 분리 batch schema, 정지 REGULAR 시계,
다음 영업일 효력일, 열린 주문·예약·ACTIVE intent·열린 분산계획 0을
먼저 검사한다. coordinator의 첫 share 적용 뒤 동일 plan의 `APPLIED`,
8종목 실제 발행·유통 합계, 계좌별 holding plan, 종목별 보유합계를
대사하고 배치를 정지한다. 이 gate가 통과하기 전에는 가격이나 현금
수치를 바꾸지 않는다.

그 상태에서 price-capital과 role-capacity plan을 작성·예약하고 계약 v1에
세 plan ID를 고정한 뒤에는 다음 두 번째 실행기로만 장전 재시도를
완료한다.

```bash
export STOCK_V4_REPLAY_ALLOW_CONTRACT_ACTIVATION_GATE=YES
export STOCK_V4_REPLAY_SCALED_MARKET_CONTRACT_VERSION=1
export STOCK_V4_REPLAY_SHARE_REBASE_PLAN_ID='<actual-share-plan-id>'
export STOCK_V4_REPLAY_PRICE_CAPITAL_PLAN_ID='<actual-price-plan-id>'
export STOCK_V4_REPLAY_ROLE_CAPACITY_PLAN_ID='<actual-role-plan-id>'
export STOCK_V4_REPLAY_EXPECTED_SYMBOL_COUNT=8
export STOCK_V4_REPLAY_EXPECTED_ISSUED_SHARES=577289815
export STOCK_V4_REPLAY_EXPECTED_TRADABLE_SHARES=402369898
export STOCK_V4_REPLAY_EXPECTED_MARKET_CAPITALIZATION=44594000000000
export STOCK_V4_REPLAY_EXPECTED_DAILY_VOLUME=3699844
export STOCK_V4_REPLAY_EXPECTED_DAILY_TURNOVER_LOWER=256330000000
export STOCK_V4_REPLAY_EXPECTED_DAILY_TURNOVER_UPPER=383210000000
export STOCK_V4_REPLAY_EXPECTED_AUTO_MARKET_MAX_ORDER_TOTAL=1086933
export STOCK_V4_REPLAY_EXPECTED_ENGINE_PARTICIPANTS=150
export STOCK_V4_REPLAY_EXPECTED_REPRESENTED_PARTICIPANTS=15000
export STOCK_V4_REPLAY_EXPECTED_POPULATION_WEIGHT=100

bash scripts/run-stock-v4-contract-activation-gate.sh --check-only
bash scripts/run-stock-v4-contract-activation-gate.sh
```

두 번째 실행기는 share `APPLIED`, price/role `SCHEDULED`, 계약
`SCHEDULED`, 동일 효력일, 거래대금 목표 2,563.3억~3,832.1억원,
8개 LP·4개 기관 포트폴리오·32개 기관 종목 mandate, 150/15,000 인구
계약을 먼저 검사한다. 적용 후에는 세 plan `APPLIED`, 계약 `ACTIVE`,
각 종목별 발행·유통주식·가격·시총, 전체 시총 44.594조원, 계좌별 목표
현금·보유평단, LP·기관 정책값, V3 실행정책 0/V4 활성정책 1을 다시
대사한다.

인구 계약은 DB에서 다음 값으로 정확히 고정돼 있다.

- engine participant: 150명
- represented participant: 15,000명
- population weight: 100
- 활성·미탈퇴 자동참여자: 150명
- 활성 V4 프로필 설정: 27개
- 실행 가능 정책: V4 1개, V3 0개

`stock_account.participant_category='AUTO_PARTICIPANT'` 행은 151개지만,
추가 1개인 account 45는 2026-07-01에 탈퇴한 과거 참여자의 빈 계좌다.
현재 현금·보유주식이 모두 0이고 활성 프로필도 없으므로 실행 인원에는
포함되지 않는다. 가격·현금 리베이스의 전체 계좌 감사 계획에는 이 행도
누락 없이 남기되 baseline-cash 가중치 0, target cash 0으로 유지한다.
150명 계약의 권위값은 계좌 category 행 수가 아니라
`stock_auto_participant_population_contract.engine_participant_count`와
`enabled=true and withdrawn_at is null`인 실제 참여자 수의 대사다.

계획 21이 신규 138,744주를 체결해 DEMO008 LP 누적 보유가
614,637주인 진행 중 snapshot에서 역할별 target-price 평가를 사전
계산하면 다음과 같다. 이는 최대나머지 정수 배분 전 소수 근사치이며
DEMO008 100% 분산 전이라 인수계정과 LP 사이의 값은 최종값이 아니다.
100% 완료 후 share DRAFT를 만들기 직전에 같은 계산을 다시 실행하고,
실제 완료 증거는 plan의 정수 보유수량과 원장 적용 결과로 대사한다.

| 역할 | 현재 현금 | 목표가격 기준 예상 보유액 | 목표 AUM | 적용할 목표 현금 |
| --- | ---: | ---: | ---: | ---: |
| 자동참여자 | 638.52억원 | 6.542조원 | 16.006조원 | 9.464조원 |
| 기관 | 71.50억원 | 108.84억원 | 9,675.84억원 | 9,566.997억원 |
| LP | 1,111.16억원 | 19.574조원 | 38.885조원 | 19.312조원 |
| 수동참여자 | 287.25억원 | 3.288조원 | 3.325조원 | 371.50억원 |
| 인수계정 | 1,089.06억원 | 1.886조원 | 1.995조원 | 1,089.06억원 |
| 시스템 보관 | 0원 | 13.294조원 | 13.294조원 | 0원 |

따라서 주식수만 21.66배 늘리는 것으로 끝내지 않는다. share plan이
기존 8종목 보유를 목표 발행·유통주식수에 맞춘 뒤, price-capital plan이
역할별 목표 AUM에서 목표 보유액을 차감한 현금을 실제 계좌별
largest-remainder로 배분하고 cash-flow 감사 원장을 남겨야 한다.

### 2026-08-01 — 기존 7종목 직접 리베이스의 종목별 fail-close 강화

총 발행주식·유통주식·시총 합계만 맞으면 서로 다른 종목의 부족과 초과가
상쇄될 수 있다. 따라서 기존 DEMO001~007의 작은 수치를 보존하지 않고
종목별 목표로 직접 바꾼다는 계약을 share 실행 게이트에도 추가했다.

- 계획의 8개 종목별 발행주식·유통주식·기준가격·시총이 계약 v1의
  `stock_scaled_market_symbol_target`과 하나씩 같은지 검사한다.
- 8개 종목 모두 `MATURE / distributed rate 1.0`인지 검사한 뒤에만
  share 리베이스를 시작한다.
- 적용 뒤 `stock_order_book_instrument`의 발행·유통주식이 각 symbol
  plan과 하나씩 같은지 검사한다.
- 종목별 보유합계와 목표 발행주식 대사 및 전체 합계 검사는 별도로
  유지한다.
- price/capital 적용 뒤에는 계좌별 목표 보유평가액, 역할군별
  현금·보유액·AUM, 현금 증감 계좌별 감사 원장이 각각 정확히 한 행인지도
  검사한다. 총 현금만 맞아 다른 계좌의 부족분과 초과분이 상쇄되는 경우를
  허용하지 않는다.

검증 명령과 결과는 다음과 같다.

```bash
bash -n scripts/run-stock-v4-share-rebase-gate.sh
node scripts/verify-stock-initial-scope.mjs
git diff --check -- \
  scripts/run-stock-v4-share-rebase-gate.sh \
  scripts/verify-stock-initial-scope.mjs
```

세 명령 모두 통과했다. 이 검사는 preview가 아니라 실제 적용 뒤
DEMO001~008 각각의 부족 주식수가 0인지 확인하므로, 한 종목의 초과분으로
다른 종목의 부족분을 숨길 수 없다.

처음에는 back·batch 구조 테스트를 한 Gradle 호출에 함께 넣었으나 테스트
완료 뒤 `Gradle Test Executor`가 `MessageHub.stop` 종료 대기에서 3분
이상 멈췄다. 스레드 덤프에서 실행 중인 테스트가 없음을 확인한 뒤 해당
검증 프로세스 PID 31611·31643만 종료했고, replay 실행기는 건드리지
않았다. 이후 모듈별 단일 워커로 다음처럼 분리 실행했다.

```bash
./gradlew :stock-back-service:test --no-daemon --max-workers=1 \
  --tests stock.back.service.market.biz.MarketLedgerFreezeGuardTest \
  --tests stock.back.service.market.biz.ScaledMarketShareRebasePlanServiceTest \
  --tests stock.back.service.market.biz.ScaledMarketPriceCapitalRebasePlanServiceTest \
  --tests stock.back.service.market.biz.ScaledMarketRoleCapacityPlanServiceTest \
  --tests stock.back.service.market.biz.ScaledMarketContractScheduleServiceTest \
  --tests stock.back.service.database.StockMysqlDdlContractTest

./gradlew :stock-batch-service:test --no-daemon --max-workers=1 \
  --tests stock.batch.service.automarket.v4.AutoParticipantV4KernelTest \
  --tests stock.batch.service.automarket.v4.AutoParticipantV4PolicyTest \
  --tests stock.batch.service.automarket.v4.SafeQuantityCalculatorTest \
  --tests stock.batch.service.automarket.v4.profile.V4ProfileRegistryContractTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketShareRebaseApplicationServiceTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketPriceCapitalRebaseApplicationServiceTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketRoleCapacityApplicationServiceTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketContractActivationServiceTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketRebasePreOpenValidationServiceTest \
  --tests stock.batch.service.marketclose.biz.PostClosePhaseExecutionServiceTest \
  --tests stock.batch.service.batch.corporateaction.job.CorporateActionJobStructureTest \
  --tests stock.batch.service.scheduler.PostCloseCoordinatorSchedulerTest
```

XML 결과 기준 back 91건, batch 73건, 합계 164건이
`failures=0 / errors=0 / skipped=0`으로 통과했다. 따라서 앞선 정지는
코드 테스트 실패가 아니라 복합 Gradle 호출의 종료 문제였고, 분리
실행에서는 재현되지 않았다.

같은 변경점의 관리자 V4/scaled-market 화면은 다음 명령으로 다시
검증했다.

```bash
cd stock-front-service
npm run lint
npm run build
```

ESLint 오류 없이 통과했고 Next.js 16.2.9 production build도 TypeScript,
15개 static page 생성, 동적 admin route까지 성공했다.

V3 삭제는 과거 원장 label 삭제와 런타임 삭제를 구분한다. 다음 정적
검증을 추가하고 실행했다.

```bash
node scripts/verify-stock-auto-profiles.mjs
node scripts/verify-stock-front-contract.mjs
git diff --check -- scripts/verify-stock-auto-profiles.mjs
```

batch `automarket/v3`의 Java 파일, back V3 operations DTO/service, front V3
관리자 패널이 다시 생성되면 실패한다. 현재는 `PASS V3 runtime sources
are removed`이고, 과거 주문·정책의 `V3` 문자열은 감사 이력으로만 남는다.
27개 프로필의 back/batch/front/DDL/default policy 계약과 관리자
scaled-market/V4 calibration API 계약도 모두 통과했다.

관리자 재구성 표도 합계만 보여주지 않도록 바꿨다. DEMO001~008 각 행에
현재/준비계약→목표 발행주식, 유통주식, 가격, 시총과 기준일→목표
거래량을 표시하고, 주식수·시총 부족분 및 필요한 배수를 함께 노출한다.
따라서 기존 7종목의 부족분이 DEMO008 또는 총합에 가려지지 않는다.

```bash
cd stock-front-service
npm run lint
npm run build
cd ..
node scripts/verify-stock-front-contract.mjs
git diff --check -- scripts/verify-stock-front-contract.mjs
git -C stock-front-service diff --check -- \
  app/supply-demand/admin/AdminScaledMarketReconstructionPanel.tsx
```

수정 뒤 ESLint, Next.js production build, front contract verifier,
`git diff --check`가 모두 통과했다.

### 2026-08-01 — 주식수 확대 뒤 숨은 주문용량 축소 제거

기존 7종목과 DEMO008의 주식수·시총만 확대하고
`stock_auto_market_config.max_order_quantity`를 2027-02-09 절대값으로
두면, 한 주문이 유통주식에서 차지하는 비율은 약 1/19로 축소된다. 이는
150개 엔진 계정이 15,000명을 대표한다는 표시와 무관한 실제 주문
상한 부족이다. 대표인구 100을 일괄 곱하지 않고, 2월 9일 종목별
`최대 주문수량 / 유통주식수`를 보존해 다음 정수 목표를 계산한다.

`targetMaxOrderQuantity =
ceil(sourceMaxOrderQuantity × targetTradableShares /
resolvedSourceTradableShares)`

| 종목 | 2월 9일 유통주식 | 기존 최대주문 | 기존 float 비율 | 목표 유통주식 | 목표 최대주문 |
| --- | ---: | ---: | ---: | ---: | ---: |
| DEMO001 | 1,000,000주 | 5,000주 | 0.5000% | 18,945,251주 | 94,727주 |
| DEMO002 | 10,000,000주 | 50,000주 | 0.5000% | 189,550,602주 | 947,754주 |
| DEMO003 | 1,000,000주 | 500주 | 0.0500% | 18,954,126주 | 9,478주 |
| DEMO004 | 5,000,000주 | 1,000주 | 0.0200% | 94,770,863주 | 18,955주 |
| DEMO005 | 1,500,000주 | 300주 | 0.0200% | 28,431,253주 | 5,687주 |
| DEMO006 | 625,000주 | 125주 | 0.0200% | 11,846,356주 | 2,370주 |
| DEMO007 | 200,000주 | 40주 | 0.0200% | 3,790,834주 | 759주 |
| DEMO008 | 1,903,571주 | 380주 | 약 0.01996% | 36,080,613주 | 7,203주 |
| 합계 | 21,228,571주 | 57,345주 | 종목별 보존 | 402,369,898주 | 1,086,933주 |

이 값은 별도 수동 UPDATE가 아니라 `MARKET_ROLE_CAPACITY` 계획의
종목별 감사 row로 저장한다.

- `stock_scaled_market_auto_market_capacity_plan`은 source enabled,
  source/target 최대주문, TTL, 2월 9일 유통주식, 목표 유통주식,
  보존 float 비율과 목표 거래량을 고정한다.
- header는 자동시장 8개, LP 8개, 기관 4포트폴리오/32 mandate가 모두
  있어야 한다.
- 적용 서비스는 source config·TTL과 목표 share를 다시 잠그고
  `BigInteger` 정수 나눗셈의 올림값을 재계산한 뒤 8개 config를 한
  트랜잭션에서 갱신한다.
- 계약 활성화는 live config 8개가 plan의 목표값과 같지 않으면
  fail-close한다.
- 최종 실행 게이트는 8개 목표 합계 `1,086,933주`, 종목별 source
  유통주식, 위 올림식과 적용 후 live config를 모두 독립 대사한다.
  합계가 우연히 맞아도 종목 간 부족·초과 상쇄는 허용하지 않는다.

단계 순서를 추적하면서 분모 선택 오류도 함께 제거했다. share plan은
role plan보다 먼저 적용되므로 role draft 시점의 live 유통주식은 이미
목표값이다. 이를 source 분모로 사용하면 목표 최대주문과 LP 재고밴드가
기존 절대값 그대로 남는다. 따라서:

- 자동시장과 LP의 source 분모는
  `coalesce(target.pre_rebase_tradable_shares,
  baseline_snapshot.tradable_shares)`로 결정한다.
- 기존 DEMO001~007은 준비상장용 `pre_rebase_*`가 `NULL`인 것이
  정상 계약이므로 계약의 `baseline_close_run_id=259`, 즉
  2027-02-09 장마감 스냅샷 유통주식수를 사용한다.
- DEMO008은 기준선 이후 준비상장 종목이므로
  `pre_rebase_tradable_shares=1,903,571주`를 사용한다.
- LP inventory-band 비율도 같은 resolved source float를 분모로
  계산한다.
- LP 일손실 비율은 share 적용 뒤 일시적으로 부풀 수 있는 live NAV가
  아니라 price-capital plan의 2월 9일 `baseline_aum`을 사용한다.
- 적용 시점에는 반대로 live 유통주식·보유량·NAV가 각각
  target share·target inventory·target AUM인지 검사한다.

즉 과거 분모와 적용 후 목표값을 섞지 않는다. 이 회귀는 테스트에서 live
유통주식을 source의 10배로 두고도 자동시장 최대주문이 2→20,
LP band가 5→50, 손실한도가 baseline AUM 비율대로 계산되는 것으로
고정했다.

변경 검증 명령은 다음과 같다.

```bash
./gradlew :stock-back-service:test --no-daemon --max-workers=1 \
  --tests stock.back.service.market.biz.ScaledMarketRoleCapacityPlanServiceTest \
  --tests stock.back.service.market.biz.ScaledMarketContractScheduleServiceTest \
  --tests stock.back.service.common.config.StockSchemaReadinessValidatorTest \
  --tests stock.back.service.database.StockMysqlDdlContractTest

./gradlew :stock-batch-service:test --no-daemon --max-workers=1 \
  --tests stock.batch.service.marketclose.biz.ScaledMarketRoleCapacityApplicationServiceTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketContractActivationServiceTest \
  --tests stock.batch.service.common.config.StockSchemaReadinessValidatorTest \
  --tests stock.batch.service.database.StockDdlContractTest

bash -n scripts/run-stock-v4-contract-activation-gate.sh \
  scripts/verify-stock-v4-mysql-migration.sh \
  scripts/verify-stock-v4-replay-migration.sh
node scripts/verify-stock-initial-scope.mjs
node scripts/verify-stock-front-contract.mjs
```

back·batch 집중 테스트와 셸 문법·두 정적 contract 검증은 모두
통과했다. 기준 float가 없는 경우를 허용하지 않도록 role plan 생성,
적용, 계약 활성화 세 지점과 외부 gate가 같은 resolver를 검사한다.
batch 회귀에서는 DEMO001~007 방식의 baseline snapshot fallback과
DEMO008 방식의 `pre_rebase` 경로를 한 테스트에 함께 고정했다.

### 2026-07-31 — 8종목 구조·자본·역할 계약 실제 적용

- 쓰기 대상은 운영 `STOCK_SERVICE`가 아니라 2027-02-09 close run 259를
  불변 source로 만든 격리 schema
  `STOCK_V4_REPLAY_20260731_CODEX4`로 제한했다.
- lifecycle checkpoint를 모두 끝낸 뒤 DEMO001~008이 `MATURE`이고 열린
  유동성 분산 계획이 0건인 상태에서 구조 적용을 시작했다.
- share plan 1, price-capital plan 2, role-capacity plan 3을 같은
  `2027-11-05` PRE_OPEN에서 원자 적용하고 scaled-market contract 1을
  `ACTIVE`로 전환했다. 11월 5일은 신규상장 checkpoint를 실제 거래일로
  순차 통과한 replay 적용일이며, 산정 source는 계속 2월 9일이다.
- 기존 DEMO001~007 실제 row를 모두 수정한 뒤 중간합계가 발행
  505,128,588주, 유통 366,289,285주, 시총 39,023,153,275,600원,
  목표 일일 거래량 3,237,364주인지 독립 대사했다.
- DEMO008 몫 72,161,227주, 유통 36,080,613주,
  시총 5,570,846,724,400원, 목표 일일 거래량 462,480주를 더한 8종목
  최종합계가 577,289,815주, 402,369,898주, 44.594조원,
  3,699,844주와 정확히 일치한다.
- 181계좌의 실제 현금은 28,010,712,206,798.60원, 실제 보유평가액은
  44,594,000,000,000원이고 계획 대비 현금·보유가치·cohort AUM·보유수량
  불일치는 모두 0건이다. 자본조정 cash-flow 162건도 계획과 1:1 대사됐다.
- 자동시장 8개, LP 8개, 기관 4포트폴리오×8종목 32 mandate를 적용했고
  실제 정책과 role plan의 불일치는 모두 0건이다.
- 실행 참여자 150명, 대표 참여자 15,000명, 가중치 100을 적용했지만
  이 가중치를 실제 주문수량이나 거래량에 곱하지 않는다.
- 적용 직후 열린 주문 0건, 예약주식 0주, active intent 0건,
  실행 가능한 V3 정책 0개, 활성 V4 정책 1개를 확인하고 안전 개장했다.

canonical MySQL 이중 적용은 다음 격리 schema에서 실행했다.

```bash
export STOCK_MYSQL_VERIFY_SCHEMA=\
STOCK_V4_VERIFY_CODEX4_AUTOCAP_20260801
bash scripts/verify-stock-v4-mysql-migration.sh
```

결과는 V4 migration 1·2회 적용, 주문·체결 index fingerprint 불변,
자동시장 용량 plan table/header column 존재, 8종목
`577,289,815주 / 402,369,898주 / 44.594조원 / 3,699,844주`,
기존 7종목 중간합계, V3 비활성·V4 DRAFT 계약을 모두 통과했다.
검증 schema는 성공 직후 자동 삭제됐다. 운영 `STOCK_SERVICE`에는
쓰기 작업을 하지 않았다.

다음 작업:

1. 진행 중: LP 밴드 상한 초과 137,598,560주와 수신 역할의 최소 자본
   부족 1,986,815,613,826.06원을 종목별 source/target 원장으로 계획한다.
2. 역할자본을 감사 현금흐름으로 보정한 뒤
   DEMO004→005→006→007→008 순서로 실제 ORDER_BOOK 체결 재분배를
   실행한다. 한 종목의 잔여 부족분이 0이 된 뒤에만 다음 종목으로 이동한다.
3. 재분배 완료 시점의 LP 보유·예약·NAV로 role-capacity plan을 새로
   만들고 가격 선행계획과 분리된 다음 PRE_OPEN에 예약·적용한다.
4. 활성 V4 중립 정책으로 8종목 첫 정규장 하루를 실행하고 주문·체결·BUY
   한쪽 거래량·거래대금·취소·intent·TPS/latency의 불변 결과 snapshot을
   만든다. 구조 목표를 실제 결과로 간주하지 않는다.
5. 종목별 실제 거래량을 목표와 비교해 `현재값`, `목표값`, `절대 부족분`,
   `필요 배수`, `적용 후 잔여 부족분`을 다시 계산하고 미달·과집중 종목군
   전체를 다음 정책의 관찰 대상으로 고정한다.
6. policy 4 원복 대사 뒤 실행확률·가격 교차성·주문금액·attention 중
   상호 의존하는 calibration 값을 한 묶음으로 조정한다. kernel·TTL·worker
   변경은 별도 코드/운영 변경으로 구분하고 정책 JSON에 실제 변경 필드
   전체를 기록한다.
7. 장마감 snapshot에서 거래량 3,699,844주와 거래대금
   256,330,000,000~383,210,000,000원의 부족분을 각각 판정한다. 거래량이
   맞아도 거래대금이 부족하거나 반대인 경우 단계를 통과시키지 않는다.
8. 정책 묶음의 개선이 실제 체결보다 미체결·취소·lock wait 또는 단일종목
   집중을 더 크게 늘리면 그 revision을 기각하고 직전 활성 revision으로
   되돌린다.
9. 완료 장 보정 basis를 canonical API/관리자 브라우저에서 실데이터로
   검증하고 V3 화면·실행 경로가 남지 않았는지 다시 확인한다.
10. 동일 2월 9일 입력의 MySQL 동시성 A/B와 주문/체결 TPS, commit latency,
    p50/p95/p99, lock wait, deadlock을 측정한다.
11. 다음 EOD에서 stale active child 0을 확인하고 back·batch 전체 테스트,
    front lint/build, canonical MySQL migration NO-OP 회귀를 수행한다.

### 2026-08-01 — 8종목 직접 리베이스 적용 결과와 역할재고 누락 발견

격리 원장 `STOCK_V4_REPLAY_20260731_CODEX4`을 읽기 전용으로 다시
측정했다. 다른 실행 흐름이 2027-11-05 장전 변환을 완료하면서 다음 상태가
이미 적용돼 있었다.

- share plan 1: `APPLIED`
- price-capital plan 2: `APPLIED`
- market-role-capacity plan 3: `APPLIED`
- contract 1: `ACTIVE`
- active business date: 2027-11-05
- 8종목 시장상태: 전부 `OPEN`
- 발행주식: 577,289,815주
- 유통주식: 402,369,898주
- 시가총액: 44,594,000,000,000원
- 자동시장 종목별 최대주문 합계: 1,086,933주
- 활성 자동참여자/엔진계정: 150명/150개
- 과거 탈퇴 빈 계정을 포함한 category row: 151개

즉 기존 DEMO001~007의 작은 발행주식수·가격·시총을 보존하지 않고
DEMO008과 함께 종목별 목표로 직접 바꾸는 절대규모 단계는 실제 원장에서도
완료됐다. 그러나 계약 활성화 경로가 LP의 실제 보유량을 새
`target_inventory ± inventory_band`와 비교하지 않아 다음 과다재고를
그대로 둔 채 개장했다.

| 종목 | LP 실제 보유 | 목표 재고 | 밴드 | 밴드 상한 초과 |
| --- | ---: | ---: | ---: | ---: |
| DEMO001 | 6,386,046주 | 6,291,321주 | 94,727주 | 0주 |
| DEMO002 | 41,837,040주 | 41,194,426주 | 947,754주 | 0주 |
| DEMO003 | 12,812,364주 | 12,717,594주 | 94,771주 | 0주 |
| DEMO004 | 59,214,750주 | 473,855주 | 473,855주 | 58,267,040주 |
| DEMO005 | 28,420,676주 | 142,157주 | 142,157주 | 28,136,362주 |
| DEMO006 | 11,842,148주 | 59,232주 | 59,232주 | 11,723,684주 |
| DEMO007 | 3,789,564주 | 18,955주 | 18,955주 | 3,751,654주 |
| DEMO008 | 36,080,613주 | 180,387주 | 180,406주 | 35,719,820주 |
| 합계 | - | - | - | **137,598,560주** |

목표가격으로 계산한 밴드 상한 초과분은
`12,444,733,343,200원`이다. 반면 이를 받을 수 있는 자동참여자·기관·
수동참여자의 현재 현금 합계는 `10,457,917,729,373.94원`으로,
거래 후 현금 버퍼를 0원으로 잡아도 `1,986,815,613,826.06원`이 부족하다.
따라서 기존 종목의 발행주식·시총 부족은 0이 됐지만, 역할별 유통재고와
매수자 자본 부족은 아직 0이 아니다. 총합이 맞았다는 이유로 이 단계를
완료 처리하지 않는다.

다음 재생에서는 가격·자본 적용, 실제 재고분산, 역할용량 적용을 같은 날
강제로 묶지 않는다.

1. share plan을 적용해 종목별 발행·유통주식수를 맞춘다.
2. price-capital plan을 먼저 적용해 가격·시총과 감사 현금을 맞춘다.
3. LP 초과재고와 수신 역할의 자본 부족을 종목 하나씩 계산한다.
4. 감사 현금흐름으로 필요한 역할자본만 옮긴 뒤 실제 ORDER_BOOK
   BUY/SELL 체결로 주식을 재분배한다.
5. LP가 종목별 목표±밴드 안이고 예약수량이 0인 시점의 보유량·NAV를
   새 role-capacity plan source로 고정한다.
6. role plan과 최종 contract를 다음 PRE_OPEN에 예약·적용한다.

이를 강제하도록 다음 코드 계약을 추가했다.

- role 계획은 같은 날 `SCHEDULED` 가격계획뿐 아니라 이전 준비일에
  `APPLIED`된 고정 가격계획도 참조할 수 있다.
- 가격계획이 이미 적용됐다면 role plan의
  `source_state_version`은 과거 가격계획 버전이 아니라 재고분산 완료 뒤
  현재 business-state 버전이다.
- LP별 `source_holding_quantity`와 `source_reserved_quantity`를 role plan
  감사 row에 새로 저장한다.
- role 예약·적용은 live 보유량/예약량/NAV가 그 source와 다르면
  fail-close한다.
- role 예약·적용과 계약 활성화는 LP 실제 보유가
  `target_inventory ± inventory_band` 밖이면 거부한다.
- batch의 가격 선행조건은 같은 날짜가 아니라
  `APPLIED effective_business_date <= role effective date`로 검사한다.
- 최종 contract 예약도 같은 날 가격계획 또는 이전에 적용된 가격계획을
  허용하되 role 계획은 현재 준비일의 `SCHEDULED` 상태여야 한다.

회귀 검증 명령은 다음과 같다.

```bash
./gradlew :stock-back-service:test --no-daemon --max-workers=1 \
  --tests stock.back.service.market.biz.ScaledMarketRoleCapacityPlanServiceTest \
  --tests stock.back.service.market.biz.ScaledMarketContractScheduleServiceTest \
  --tests stock.back.service.database.StockMysqlDdlContractTest

./gradlew :stock-batch-service:test --no-daemon --max-workers=1 \
  --tests stock.batch.service.marketclose.biz.ScaledMarketRoleCapacityApplicationServiceTest \
  --tests stock.batch.service.marketclose.biz.ScaledMarketContractActivationServiceTest \
  --tests stock.batch.service.database.StockDdlContractTest

export STOCK_MYSQL_VERIFY_SCHEMA=\
STOCK_V4_VERIFY_CODEX4_ROLESEQ_20260801
bash scripts/verify-stock-v4-mysql-migration.sh
```

두 focused 테스트 묶음은 모두 통과했다. MySQL 검증은 격리 schema에서
canonical DDL과 V4 migration을 각각 2회 적용했고, 신규 source 보유량
컬럼 백필, hot index fingerprint 불변,
`8 / 577,289,815 / 402,369,898 / 44.594조 / 3,699,844`,
기존 7종목 중간합계, V3 비활성/V4 DRAFT를 모두 통과한 뒤 schema를
자동 삭제했다. 운영 `STOCK_SERVICE`에는 쓰지 않았다.

### 2026-08-01 — LP 과잉재고·수취자본 재분배 계획 원장

가격·자본 리베이스 코드를 다시 추적한 결과,
`ScaledMarketPriceCapitalRebasePlanService`는 보유주식 수량을 보존하고
평균단가와 계정 현금만 새 가격·시총에 맞춘다. 따라서 과거 LP 보유비율이
44.594조원 시장에도 그대로 확대된 것이 과잉재고의 직접 원인이다.
기존 `stock_scaled_market_liquidity_distribution_plan`은
수동/인수계정이 매도하고 LP가 매수하는 상장 초기 분산 전용이라,
LP 매도 재분배에 재사용하지 않는다.

재분배 수취자는 다음 두 실제 엔진 코호트로 제한한다.

- `AUTO_PARTICIPANT`: population contract와 일치하는 enabled,
  non-withdrawn 150계정
- `INSTITUTIONAL_INVESTOR`: role contract와 일치하는 ACTIVE/LIVE
  4계정

수동 사용자의 계정이나 D4 상장 보정용 수동 counterparty는 관리자
재구성 작업이 임의로 매수시키지 않는다. 이 규칙 때문에 기존에
수동계정까지 포함해 계산한 최소 부족액
`1,986,815,613,826.06원`은 실행 계약의 수치로 사용하지 않는다.
price-capital 적용 직후 snapshot 기준으로 자동참여자와 기관만 계산하면:

- 수취계정 기존 현금:
  `10,420,767,556,090.85원`
- 수취계정 기존 AUM:
  `16,973,949,858,190.85원`
- LP 밴드 상한 초과 매입금액:
  `12,444,733,343,200원`
- 한 장의 현금 버퍼:
  contract 거래대금 상한 `383,210,000,000원`
- 이론상 최소 역할자본 이전:
  `12,444,733,343,200 + 383,210,000,000
  - 10,420,767,556,090.85
  = 2,407,175,787,109.15원`
- LP 기존 현금:
  `17,425,638,358,094.66원`으로 최소 이전액을 충당 가능

버퍼는 새 임의 상수가 아니라
`stock_scaled_market_contract.target_daily_turnover_upper`를 그대로 쓴다.
계정별 산식은 다음과 같다.

1. 각 수취계정 AUM 비중으로 총 현금 버퍼를 센트 단위 largest-remainder
   방식으로 배분한다.
2. `기존 현금 - 계정 버퍼`의 양수 부분을 먼저 매입 가능액으로 사용한다.
3. 전체 초과재고 매입금액에 부족한 부분만 AUM 비중으로 추가 배분한다.
4. 종목별 초과수량은 계정별 매입예산 비중으로 주 단위 largest-remainder
   배분하며 종목별 합계가 LP 초과수량과 정확히 같아야 한다.
5. 실제 배분 주수×기준가격을 다시 합쳐 계정별 정확한 매입금액을 만든다.
6. 계정별 자본이전액은
   `max(매입금액 + 현금버퍼 - 기존현금, 0)`이다.
7. 계정별 반올림 때문에 최소액보다 늘어난 금액은
   `capital_rounding_excess`로 숨기지 않고 따로 저장한다.
8. 수취계정 총 입금액과 LP 8계정 총 출금액이 정확히 같아 총시장 현금은
   변하지 않아야 한다.

이를 다음 네 원장으로 구현했다.

- `stock_scaled_market_role_redistribution_plan`
- `stock_scaled_market_role_redistribution_symbol_plan`
- `stock_scaled_market_role_redistribution_recipient_plan`
- `stock_scaled_market_role_redistribution_allocation_plan`

초안 API는 다음과 같다.

```text
POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/role-redistribution-plans
GET  /api/stock/v1/markets/admin/scaled-market/role-redistribution-plans/{planId}
```

초안 생성은 contract가 `DRAFT`, role-capacity plan이 정확히 하나
`APPLIED`, 장전 ledger mutation permit 보유, 열린 주문 0건, 열린 기존
liquidity distribution 0건일 때만 허용한다. 또한 다음 snapshot이 하나라도
바뀌면 전체 transaction을 rollback한다.

- LP 계정/참여자/mandate/policy/self-trade group
- LP 보유량과 예약량
- LP 목표재고와 밴드
- 8종목 기준가격
- 150 자동참여자와 4 기관 수취계정 identity
- 수취계정 현금·보유·예약·AUM

새 원장은 아직 현금이나 주식을 바꾸지 않는다. `DRAFT` 계산과 감사
snapshot만 저장한다. 자본 이전과 실제 주문은 다음 숫자 단계에서 별도
schedule/application으로 구현한다.

검증 명령:

```bash
./gradlew :stock-back-service:test --no-daemon --max-workers=1 \
  --tests stock.back.service.market.biz.ScaledMarketRoleRedistributionPlanServiceTest \
  --tests stock.back.service.database.StockMysqlDdlContractTest

./gradlew :stock-batch-service:compileJava --no-daemon --max-workers=1

export STOCK_MYSQL_VERIFY_SCHEMA=\
STOCK_V4_VERIFY_CODEX4_REDIST_20260801
bash scripts/verify-stock-v4-mysql-migration.sh
```

H2 회귀에서는 LP 초과 1,200주, 매입금액 16,000원, 버퍼 1,000원,
기존 수취현금 6,000원으로 이론 최소 자본이전 11,000원을 고정했고,
종목·계정 allocation 합계와 header가 모두 일치했다. LP source 보유량을
1주 바꾼 stale-snapshot 테스트는 plan row를 남기지 않고 rollback했다.

MySQL 8 격리 schema에서는 canonical DDL과 모든 V4 migration을 2회
적용했고 hot `stock_order`/`stock_execution` index fingerprint
`105|cfc92d74a9c80f243a003cd1a09957f6954cdd0dbb0400a6156038c834bdad83`
가 불변이었다. 8종목 절대 목표, 기존 7종목 중간합계, 인구계약,
V3 retired/V4-only 계약도 통과했고 검증 schema는 자동 삭제했다.
운영 `STOCK_SERVICE`와 현재 replay schema에는 이 단계에서 쓰지 않았다.

다음 숫자 단계:

1. role redistribution draft의 source snapshot을 schedule 시점에 다시
   완전 대사한다.
2. `planned_capital_transfer` 한 수치만 LP 출금/수취계정 입금으로
   원자 적용하고 `MARKET_ROLE_TRANSFER` cash-flow를 1:1 대사한다.
3. 현금 단계가 완료된 뒤에만 `MARKET_RECONSTRUCTION` 전용 주문 origin을
   도입한다. 이 주문은 자동참여자 V4 행동 주문이나 기관 판단 주문으로
   위장하지 않는다.
4. 각 거래일은 DEMO004→005→006→007→008 순서로 실제
   ORDER_BOOK에서 체결한다. 한 종목의 당일 한도가 소진되면 같은
   날 다음 종목으로 이동하고, 미완료 종목은 다음 거래일에 다시
   DEMO004부터 처리한다.
5. 최종 LP 보유가 목표±밴드, 예약 0, 총현금 보존, 계정별 계획 매입수량
   일치를 모두 만족한 뒤에만 redistribution plan을 `COMPLETED`로 만든다.

### 2026-08-01 — 첫 8종목 중립 정규장·마감 캘리브레이션

구조 계약을 실제 적용한 격리 원장
`STOCK_V4_REPLAY_20260731_CODEX4`에서 활성 V4 policy revision 2의 주문
금액·directional urgency·attention 추가 보정을 모두 0으로 둔 중립 정규장
하루를 실행했다. 정책·worker·TTL을 장중에 바꾸지 않았고, 정규장 종료 후
공식 EOD 흐름으로 close run 528과 calibration snapshot을 생성했다.

마감 직후 제어 원장의 권위 상태는 다음과 같다.

- 거래일: `2027-11-05`
- 상태: `PRE_OPEN / REPORTS_AGGREGATED / PENDING`
- 다음 준비일: `2027-11-06`
- 시뮬레이션 시계: 정지
- 미체결 주문: 0건/0주
- 예약 보유: 0계정/0주
- active V4 intent: 0건
- 발행·유통주식 불일치: 0종목
- 기준가격·용량 불일치: 0종목
- 참여자 식별 불일치: 0건
- basis 주문 계약 위반: 0건
- 다음 revision 허용: true, blocker 없음

시장 BUY 한쪽 기준 실제값은 다음과 같다.

| 지표 | 목표 | 실제 | 부족 | 달성률 |
| --- | ---: | ---: | ---: | ---: |
| 일일 거래량 | 3,699,844주 | 684,135주 | 3,015,709주 | 18.490915% |
| 일일 거래대금 하한 | 256,330,000,000원 | 20,773,725,750원 | 235,556,274,250원 | 8.10429% |
| 일일 거래대금 상한 | 383,210,000,000원 | 20,773,725,750원 | 362,436,274,250원 | 5.42095% |

주문은 754건, 시장 체결은 106건이었다. 제출수량 7,164,559주 중
양방향 체결수량은 1,368,270주이고 BUY 한쪽 시장 거래량은 684,135주다.
장마감 취소는 645건이며 그중 session-close 취소가 19건이다. 자동참여자
주문은 173건, 취소는 132건이다. 배치 로그에는 ERROR, deadlock,
lock-wait timeout, OOM이 없었다.

종목별 부족은 다음 순서로 고정한다. 구조 수치는 모두 목표와 일치하므로
이 표의 부족분을 발행주식이나 시총 부족으로 다시 해석하지 않는다.

| 우선순위 | 종목 | 목표 거래량 | 실제 거래량 | 부족 | 달성률 | 실제 거래대금 |
| ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 1 | DEMO004 | 1,214,771 | 9,569 | 1,205,202 | 0.7877% | 191,501,400원 |
| 2 | DEMO005 | 364,431 | 1,226 | 363,205 | 0.3364% | 115,667,900원 |
| 3 | DEMO006 | 151,846 | 786 | 151,060 | 0.5176% | 202,347,500원 |
| 4 | DEMO007 | 48,591 | 405 | 48,186 | 0.8335% | 302,913,000원 |
| 5 | DEMO008 | 462,480 | 3,983 | 458,497 | 0.8612% | 305,808,100원 |
| 6 | DEMO003 | 121,477 | 8,316 | 113,161 | 6.8457% | 4,280,946,000원 |
| 7 | DEMO002 | 1,214,828 | 658,809 | 556,019 | 54.2306% | 15,168,664,850원 |
| 8 | DEMO001 | 121,420 | 1,041 | 120,379 | 0.8574% | 205,877,000원 |

이 첫날은 구조 적용 결과와 무보정 V4 흐름의 기준선으로 보존한다. 다만
역할재고 재분배 전에 정규장을 열었기 때문에 role redistribution의 source
snapshot으로 재사용하지 않는다. 중립 장 뒤 LP 밴드 상한 초과는
137,584,027주, 기준가 평가 12,443,834,482,350원이고 AUTO 150계정과
기관 4계정의 현재 현금은 10,418,602,799,240.85원이다. 거래대금 상한
383,210,000,000원을 현금 버퍼로 유지할 때 현재 사후값의 최소 자본이전은
2,408,441,683,109.15원이다. 최초 가격·자본 적용 직후의 권위 source 값
137,598,560주, 12,444,733,343,200원,
2,407,175,787,109.15원과 달라졌으므로 둘을 섞지 않는다.

### 역할재고 보정의 최신 권위 실행 순서

다음 적용은 2027-02-09 close run 259 artifact에서 만든 새 격리 replay로
다시 시작한다. CODEX4의 중립 장은 비교 기준으로 보존하고 되감거나 직접
보정하지 않는다.

1. 기존 DEMO001~007과 DEMO008의 share plan을 먼저 적용해 발행
   577,289,815주, 유통 402,369,898주를 맞춘다.
2. price-capital plan만 적용해 종목별 가격·시총, 전체 44.594조원,
   계좌별 현금·평균단가를 맞춘다.
3. role-capacity plan을 적용하되 scaled-market contract는 계속 `DRAFT`로
   유지하고 일반 정규장을 열지 않는다.
4. 그 즉시 source LP 8계정과 AUTO 150계정·기관 4계정의 snapshot으로
   role redistribution draft를 만든다. 최초 권위 부족값은
   137,598,560주, 12,444,733,343,200원,
   2,407,175,787,109.15원이다.
5. 첫 수치 레버는 `planned_capital_transfer` 하나뿐이다. LP 총출금과
   수취계정 총입금, `MARKET_ROLE_TRANSFER` cash-flow, 총시장 현금 보존을
   같은 transaction에서 대사한다.
6. 자본 단계 완료 뒤 `MARKET_RECONSTRUCTION` 전용 origin으로 매 거래일
   DEMO004→005→006→007→008 순서의 실제 ORDER_BOOK BUY/SELL pair를
   처리한다. 일반 V4 행동 주문, LP 운영 호가, 기관 판단 주문은 이 단계의
   재분배 주문으로 위장하지 않는다.
7. 한 pair는 계획수량=SELL 제출=BUY 제출=양측 체결, 열린 쌍 0이 된 뒤에만
   다음 allocation으로 이동한다. 한 종목이 당일 거래량 한도에 도달하면
   같은 날의 다음 종목으로 이동하고, 미완료 종목은 다음 거래일에 다시
   DEMO004부터 처리한다. 종목 하나를 78일간 완전히 끝낸 뒤 다음 종목으로
   이동하는 직렬 방식은 전체 360거래일이 걸리므로 사용하지 않는다.
8. LP 8계정이 모두 `target_inventory ± inventory_band`, 예약 0이고,
   수취계정별 실제 매입수량·최종현금이 계획과 일치한 뒤 redistribution을
   `COMPLETED`로 만든다.
9. 열린 redistribution plan 0을 확인한 다음에만 contract를 활성화하고
   첫 정규장을 연다.
10. 그 새 중립 장을 구조·역할 보정 후 기준선으로 삼는다. 이후 calibration
    값은 상호 의존성을 설명할 수 있는 묶음으로 변경할 수 있고, 변경 목록과
    8종목별 결과를 같은 revision 감사자료로 남긴다. kernel·TTL·worker는
    calibration 정책과 다른 적용 경로이므로 여전히 별도 변경으로 관리한다.

### 운영 schema DDL 오적용 사고 기록

role redistribution canonical DDL을 격리 schema에 추가하는 과정에서 파일
내부의 `USE STOCK_SERVICE`를 replay schema로 치환하지 않은 채 한 번
실행했다. 그 결과 운영 `STOCK_SERVICE`에 다음 빈 테이블 4개가 생성됐다.

- `stock_scaled_market_role_redistribution_plan`
- `stock_scaled_market_role_redistribution_symbol_plan`
- `stock_scaled_market_role_redistribution_recipient_plan`
- `stock_scaled_market_role_redistribution_allocation_plan`

확인 시 네 테이블의 business row는 모두 0건이며 기존 주문·체결·계좌·보유
data는 수정되지 않았다. 그러나 SELECT-only 원칙을 위반한 실제 운영 DDL
쓰기이므로 숨기지 않는다. 사용자 승인 없는 DROP은 복구가 어려운 파괴적
행위이므로 수행하지 않는다. 이후 격리 적용은 반드시 다음처럼 schema명을
치환하고, 실행 전후 `SELECT DATABASE()`와 경제 원장 fingerprint를
대사한다.

```bash
sed "s/STOCK_SERVICE/${STOCK_MYSQL_REPLAY_SCHEMA}/g" \
  stock-back-service/src/main/resources/db/ddl/stock_scaled_market_role_redistribution_alter.sql \
  | mysql ...
```

### 2026-08-01 — 기존 종목 직접 보정과 역할재고 실제 체결 경로 확정

사용자 추가 지시에 따라 기존 DEMO001~007의 현재 시총과 주식수는 보존
대상이 아니다. 신규 DEMO008만 더해 합계를 맞추는 방법도 금지한다. 다음
두 조건을 동시에 만족하도록 기존 종목까지 직접 수정한다.

1. 종목별 `target_issued_shares`, `target_tradable_shares`,
   `target_reference_price`, `target_market_capitalization`이 3.1의 고정
   계약과 각각 일치한다.
2. 8종목 합계가 발행 577,289,815주, 유통 402,369,898주, 시총
   44,594,000,000,000원과 각각 일치한다.

이 규칙은 합계만 맞고 종목별로 초과·부족한 상태를 허용하지 않는다.
기존 7종목 중간합계도 발행 505,128,588주, 유통 366,289,285주, 시총
39,023,153,275,600원으로 독립 대사한다. 구조 적용 순서는 계속
`share rebase -> price/capital rebase -> role capacity -> role
redistribution`이며, 뒤 단계의 거래량을 앞 단계의 발행주식·시총 부족을
감추는 용도로 사용하지 않는다.

수치 부족을 다음 네 층으로 분리해 검사한다.

| 층 | 현재 권위 부족값 | 해소 수단 | 다음 단계 진입 조건 |
| --- | ---: | --- | --- |
| 종목 구조 | replay 적용 전 종목별 주식수·시총 차이 | 기존 7종목 포함 share/price 직접 rebase | 종목별·합계 차이 0 |
| 역할 재고 | LP 초과 137,598,560주 / 12,444,733,343,200원 | 감사 가능한 실제 SELL/BUY 체결 | LP·수령계정 수량 차이 0 |
| 역할 자본 | 최소 2,407,175,787,109.15원 | LP 출금=수령계정 입금 | 총현금 변화 0, buffer 충족 |
| 정상장 흐름 | 새 구조 완료장의 거래량·거래대금 부족 | V4 단일 레버 보정 | 앞의 세 층 완료 후에만 시작 |

역할재고 계획은 이제 수령계정의 평가액 합계만 고정하지 않는다.
`stock_scaled_market_role_redistribution_recipient_holding_plan`에
150개 AUTO 계정과 4개 기관 계정의 8종목 전체 행렬을 저장한다. 각 행은
시작 수량, 예약수량, 평균단가, 기준가격, 평가액을 고정한다. 평가액 합계가
같더라도 종목 구성이 바뀌면 schedule과 capital application이 실패한다.

실제 주식 이전은 다음 원장으로만 수행한다.

- `stock_scaled_market_role_redistribution_order_link`
- 주문 origin `MARKET_RECONSTRUCTION`
- 동일 `pair_id`의 LP `SELL` 1건과 수령계정 `BUY` 1건
- 동일 종목·수량·기준가격·source/target 계정

재구성 origin은 AUTO, 기관, LP의 자발적 행동 통계에 포함시키지 않는다.
활성 redistribution plan의 LP·AUTO·기관 계정은 일반 자동주문을 제출할
수 없으며 `MARKET_RECONSTRUCTION_ACTIVE`로 탈락시킨다. 체결 리더는
같은 pair를 일반 주문보다 우선하고, 한쪽만 열린 불완전 pair가 있으면 그
종목의 일반 매칭을 중단한다.

한 번의 재분배 실행이 제출하는 수량은 다음 값의 최솟값이다.

```text
allocation 남은 수량
LP 종목별 남은 초과재고
종목 목표 일일거래량 - 당일 실제 BUY 한쪽 시장거래량
role-capacity target_max_order_quantity
```

따라서 137,598,560주를 한 번에 직접 UPDATE하거나 한 장에 무제한으로
체결하지 않는다. 매 pair마다 BUY/SELL 체결수량과 거래금액이 같고
fee/tax가 0이어야 한다. 역할재고 구축기간은 정상장 기준선으로 사용하지
않으며, 정상장 거래량·거래대금 보정은 redistribution 완료 뒤 별도 장에서
시작한다.

자본 적용과 거래 적용 사이의 현금 식은 다음과 같다.

```text
LP 현재현금
= source_target_cash + 해당 종목 누적 SELL gross

수령계정 현재현금
= source_cash + target_capital_transfer
 - 해당 계정 전체 종목 누적 BUY gross

완료 수령계정 현금
= target_final_cash >= target_cash_buffer
```

현재 분배계획은 거래세·수수료를 포함하지 않고 gross 금액으로 자본을
계산했으므로 `stock.batch.execution.fee-rate=0`과
`stock.batch.execution.sell-tax-rate=0`이 아니면 제출과 완료를 모두
fail-close한다. 향후 비용을 켤 때는 자본계획의 최소이전액과 최종현금 식을
먼저 비용 포함 식으로 바꾸는 별도 단일 레버가 필요하다.

수동 실행 job은 기본 비활성이다.

```text
stock.batch.scaled-market-role-redistribution.enabled=false
POST /internal/stock-batch/v1/jobs/scaled-market-role-redistribution/run
POST /internal/stock-batch/v1/jobs/order-book-execution/run
```

운영 절차에서는 첫 endpoint로 최대 한 pair를 제출하고, 두 번째 endpoint로
그 pair를 체결한 뒤 다시 반복한다. 종목 당일 목표 거래량이 소진되면 다음
거래일까지 기다린다. 모든 allocation이 채워지고 열린 pair가 0이면 마지막
실행이 다음을 전부 검사한 뒤 plan을 `COMPLETED`로 바꾼다.

- 계획수량 = allocation 합계 = BUY 체결 = SELL 체결
- 계획금액 = BUY gross = SELL gross
- fee/tax = 0, 잘못 연결된 order/execution = 0
- LP 8계정 수량 = `target_final_quantity`, 예약 = 0
- AUTO 150계정·기관 4계정의 8종목 수량 = 시작수량 + 배정수량
- LP 현금과 수령계정 최종현금이 위 식과 일치
- 일반 주문이 capital activation 뒤 영향계정에 생성된 건수 = 0
- `open_slot = NULL`, `state_reason = DISTRIBUTION_COMPLETED`

이번 구현 검증 명령은 다음과 같다.

```bash
./gradlew :stock-back-service:test \
  --tests stock.back.service.market.biz.ScaledMarketRoleRedistributionPlanServiceTest

./gradlew :stock-batch-service:test \
  --tests stock.batch.service.marketclose.biz.ScaledMarketRoleRedistributionCapitalApplicationServiceTest \
  --tests stock.batch.service.automarket.biz.ScaledMarketRoleRedistributionProcessorIntegrationTest \
  --tests stock.batch.service.automarket.biz.AutoMarketOrderExecutorTest \
  --tests stock.batch.service.batch.execution.reader.OrderBookExecutionReaderTest \
  --tests stock.batch.service.batch.common.policy.BatchJobRuntimeCatalogContractTest \
  --tests stock.batch.service.batch.common.support.StockBatchJobLauncherTest \
  --tests stock.batch.service.common.act.StockBatchJobControllerTest
```

focused 검증은 모두 통과했다. 통합 테스트는 최대주문 100주인 pair 두 건의
전용 origin/link 생성과 현금·예약 반영, 전체 800주 체결 원장의 최종
LP 200주/수령계정 900주, LP 12,500원/수령계정 1,000원, plan 완료를
각각 확인한다. 아직 완료로 보지 않는 증거는 canonical MySQL migration
2회, 154×8 실제 replay snapshot, 78거래일 분할 이전, 동일 데이터
동시성 A/B이다.

역할재고 137,598,560주의 일수는 전체시장 목표 거래량 3,699,844주로
나누지 않는다. 과잉재고가 실제로 존재하는 DEMO004~008의 종목별 목표와
각 부족분을 독립 계산한다.

| 종목 | 이전 대상 | 일일 BUY 한쪽 상한 | 최소 거래일 |
| --- | ---: | ---: | ---: |
| DEMO004 | 58,267,040주 | 1,214,771주 | 48일 |
| DEMO005 | 28,136,362주 | 364,431주 | 78일 |
| DEMO006 | 11,723,684주 | 151,846주 | 78일 |
| DEMO007 | 3,751,654주 | 48,591주 | 78일 |
| DEMO008 | 35,719,820주 | 462,480주 | 78일 |

대상 종목의 일일 상한 합계는 2,242,119주다. 합계만 나눈 값도 약
61.37일이지만, 종목 간 남는 한도를 전용 재분배로 서로 전용할 수 없으므로
권위 최소기간은 `max(ceil(종목 부족/종목 일일상한)) = 78거래일`이다.
완료 runner도 같은 식으로 현재일 잔여 한도를 포함해 실행일 수를
동적으로 계산한다.

### 2026-08-01 — role redistribution canonical MySQL 8 재검증

실제 이전을 시작하기 전 canonical DDL과 V3→V4 scoped migration을
새 격리 schema `STOCK_V4_VERIFY_CODEX5_ROLE_20260801`에 2회 적용했다.
검증은 연결 정보를 출력하지 않고 MySQL 8 서버에서 실행했으며,
종료 후 schema를 자동 제거했다. 결과는 다음과 같다.

- canonical DDL, V3 fixture, scoped migration 1·2회 통과
- hot `stock_order`/`stock_execution` index fingerprint 불변
- role redistribution 6개 테이블과 recipient 전체 보유 snapshot,
  BUY/SELL pair link 원장, `MARKET_RECONSTRUCTION` 제약 통과
- 종목별 고정 tuple과 8종목 합계
  `8 / 577,289,815 / 402,369,898 / 44,594,000,000,000 / 3,699,844`
  정확 일치
- 기존 7종목 중간합계와 DEMO008 분리 대사 통과
- 검증용 거래대금 `285,802,591,950원`이
  `256,330,000,000~383,210,000,000원` 밴드 내임을 확인
- 인구계약 `150 / 15,000 / 100`, V3 retired, V4-only,
  calibration 제약 통과

이 결과는 migration과 숫자 계약이 MySQL 8에서 실제 적용 가능하다는
게이트일 뿐이다. 154계정×8종목 실제 role redistribution과
78거래일 분할 체결은 아직 완료 증거가 아니므로 별도로 실행한다.

격리 replay 수동 실행 명령은 다음 두 층으로 고정했다.

```bash
# 한 거래일: pair 생성과 체결을 한 번씩 교대하며 종목별 당일 한도까지 실행
STOCK_V4_REPLAY_ALLOW_ROLE_REDISTRIBUTION=YES \
  bash scripts/run-stock-v4-replay-batch.sh \
    --role-redistribution-trading

STOCK_V4_REPLAY_ALLOW_ROLE_REDISTRIBUTION_DAY=YES \
STOCK_V4_REPLAY_ROLE_REDISTRIBUTION_PLAN_ID=<plan-id> \
STOCK_V4_REPLAY_BATCH_URL=http://127.0.0.1:<batch-port> \
  bash scripts/run-stock-v4-role-redistribution-day.sh

# 전체: 일일 실행과 통제된 EOD 전환을 반복하고 최종 8종목 수치까지 대사
STOCK_V4_REPLAY_ALLOW_ROLE_REDISTRIBUTION_COMPLETION=YES \
STOCK_V4_REPLAY_ROLE_REDISTRIBUTION_PLAN_ID=<plan-id> \
  bash scripts/run-stock-v4-role-redistribution-to-completion.sh
```

batch 실행 모드는 simulation clock heartbeat 이외의 일반 V4, LP, 기관,
인수, recurring cash-flow, market-data, EOD, signal scheduler를 모두 끈다.
fee/tax도 명시적으로 0으로 고정한다. 완료 gate는 합계 외에
DEMO001~008 각각의 발행주식·유통주식·가격·시총 고정 tuple, 전체
577,289,815주/402,369,898주/44.594조원, 종목별 보유합계=발행주식까지
다시 검사한다.

### 2026-08-01 — CODEX5 신규 replay 초기화

권위 `CODEX8` artifact에서 새 업무 schema
`STOCK_V4_REPLAY_20260801_CODEX5`와 별도 batch schema
`STOCK_V4_REPLAY_BATCH_20260801_CODEX5`를 생성했다. 기존 schema는
덮어쓰지 않았고 운영 `STOCK_SERVICE`/
`STOCK_BATCH_METADATA`는 조회·수정하지 않았다.

- MySQL `8.0.32`, artifact `7,370행 / 29 section`, close run
  `259 / 2027-02-09` 통과
- 물질화 원장:
  `7종목 / 26,650,000주 / 19,325,000주 / 333,820,000,000원`,
  BUY `24,108주 / 282,128,590원`, `799주문 / 130체결`
- `179`계정, 자동참여자 `151`명 중 활성 `150`명,
  current holding `26,650,000주 / 예약 0주` 통과
- V4 migration 1·2회, 경제원장 불변,
  hot-order index fingerprint
  `105|cfc92d74a9c80f243a003cd1a09957f6954cdd0dbb0400a6156038c834bdad83`
  불변
- 기존 7종목 중간합계와 8종목 목표 tuple, role redistribution
  6개 테이블, 인구계약, V3 비실행/V4 DRAFT 계약 통과
- batch metadata 10개 표와 sequence `0|0|0` 통과

이 단계의 숫자는 아직 2월 9일 현재값이다. 다음 단계는 D4∼D8의
실제 인수·유동성 lifecycle을 완료해 8종목을 모두 `MATURE`로
만드는 것이며, 그 전에 share/price를 적용하지 않는다.

### 2026-08-01 — CODEX9 최신 replay와 완료 cycle 재개 계약

권위 `CODEX8` artifact를 다시 사용해 업무 schema
`STOCK_V4_REPLAY_20260801_CODEX9`, batch schema
`STOCK_V4_REPLAY_BATCH_20260801_CODEX9`를 새로 만들었다. 운영
`STOCK_SERVICE`와 `STOCK_BATCH_METADATA`는 변경하지 않았다.

- artifact checksum, `7,370행 / 29 section`, close run
  `259 / 2027-02-09`를 다시 확인
- 물질화 직후 `7종목 / 발행 26,650,000주 / 유통 19,325,000주 /
  시총 333,820,000,000원`, BUY `24,108주 / 282,128,590원`,
  `799주문 / 130체결 / 16 intent` 확인
- canonical V4 migration을 2회 적용하고 hot-order index 지문
  `105|cfc92d74a9c80f243a003cd1a09957f6954cdd0dbb0400a6156038c834bdad83`
  불변 확인
- role redistribution 6개 테이블, recipient 보유 snapshot 7개 컬럼,
  pair ledger 9개 컬럼, `MARKET_RECONSTRUCTION` origin 제약 확인
- 전체 백엔드 `681` 테스트, 전체 배치 `1,038` 테스트 중 `1` skipped를
  제외하고 통과. 두 모듈의 전체 suite는 `Test.maxHeapSize=1536m`로
  고정해 기본 512m fork OOM과 코드 실패를 분리

2월 9일 artifact의 post-close cycle은 이미 다음날 준비까지
`COMPLETED`인 스냅샷이다. 이 상태를 2월 10일
`MARKET_DATA_PREPARED`로 소급 실행하려 하면 phase가 바뀌지 않고
timeout되는 것을 실제로 확인했다. 따라서
`run-stock-v4-eod-to-next-open.sh`는 다음 계약을 갖는다.

1. 완료 cycle에서는 `--stop-after-reports`와
   `--stop-after-market-data`를 즉시 거부한다.
2. 완료 cycle의 이미 준비된 04:30·05:30 gate는 경제 원장을 다시
   실행하지 않고 안전 jump만 사용해 준비된 날짜를 개장한다.
3. 그 날짜를 공식 장마감한 새 cycle에서만 reports와 market-data
   stop point를 사용한다.

실제 CODEX9에서는 이 경로로 2027-02-10을 먼저 개장·마감하고,
2027-02-11 `MARKET_DATA_PREPARED`에서 중립 V4 policy version 2를
예약했다. 장전 readiness 뒤 version 2는 `ACTIVE`, 실행 가능한 V3는
0건인 상태로 2월 11일 정규장을 열었다. V3 문자열은 과거 감사 원장과
멱등 migration 호환에만 남기며 신규 실행 경로로 사용하지 않는다.

### 2026-08-01 — CODEX9 D4 레거시 중단과 LP 결합 5%·10% 완료

2월 11일 정지 정규장에서 DEMO004∼007의 레거시 인수 공급정책을
종목별로 하나씩 `STABILIZING → ALLOCATED`로 중단했다. 네 계약 모두
열린 인수주문·예약수량 0, 발행주식=보유합계, allocation ledger
일치를 유지했다.

DEMO004만 다음 두 누적 checkpoint를 전용 LP181과 직접 결합했다.
다른 종목, 발행주식, 가격, 시총은 바꾸지 않았다.

| 계획 | 누적 분산율 | 증분 목표 | 일일/단일 상한 | 실제 거래일 | 결과 |
| ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 5% | 224,998주 | 121,477 / 24,295주 | 2일 | `COMPLETED` |
| 2 | 10% | 250,000주 | 121,477 / 24,295주 | 3일 | `COMPLETED` |

- 계획 1은 `121,477 + 103,521 = 224,998주`, BUY/SELL 제출·체결
  각각 224,998주, 체결금액 737,544,590원이다.
- 계획 1의 LP 시작현금 77,819,505원을 먼저 사용했으므로
  funding-source 현금이전은 659,725,085원이다. 체결금액과 자본이전액을
  같은 값으로 잘못 비교하지 않는다.
- 계획 2는 `121,477 + 121,477 + 7,046 = 250,000주`, BUY/SELL
  제출·체결 각각 250,000주, 체결금액과 자본이전액은 모두
  833,996,670원이다.
- 매일 마지막에 열린 주문·보유예약은 0이고 두 계획 모두
  `FILLED_TARGET_REACHED`, `open_slot=NULL`이다.
- D4 인수계정은 4,974,998주에서 4,500,000주가 됐고 계약 누적
  분산수량은 정확히 500,000주, 누적 분산율은 10%다.
- D4 계약은 policy version 5 `RETIRED`, 계약 `ALLOCATED`,
  인수계정 예약 0주, allocation reconciliation issue 0건이다.

이 증거는 D4 10%까지만 완료했다는 뜻이다. D4의 25·50·75·100%,
D5∼D8 전체 lifecycle, 기존 7종목을 포함한 share/price 직접 rebase,
역할 자본·재고 재분배, 정상장 거래량·거래대금 보정은 아직 남아 있다.
후속 작업도 매 checkpoint 하나만 예약·체결·마감·대사한 뒤 다음
누적률로 진행한다.

### 2026-08-01 — CODEX9 D4 LP 결합 25%·50% 완료

기존 DEMO004의 발행주식·유통주식·가격·시총 부족분은 최종 share/price
rebase에서 3.1의 종목별 목표로 직접 수정한다. 현재 lifecycle 단계는 그
직접 수정의 선행조건인 기존 인수재고 분산만 수행하며, 이 체결량을 최종
주식수 또는 시총 보정으로 잘못 간주하지 않는다. 수치 부족을 숨기기 위해
DEMO008이나 LP·보관계정 한 곳에 잔여를 몰지 않으며, 각 후속 적용은
`현재값-목표값-부족분-적용량-잔여 부족분`을 다시 계산해 잔여 0을
검증해야 한다.

DEMO004 10% 완료 원장에서 다음 두 누적 checkpoint를 계획 하나씩
예약하고 실제 ORDER_BOOK BUY/SELL 쌍으로 완료했다.

| 계획 | 누적 분산율 | 증분 목표 | 일일/단일 상한 | 실제 거래일 | 체결금액 | 결과 |
| ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 3 | 25% | 750,000주 | 121,477 / 24,295주 | 7일 | 2,597,008,290원 | `COMPLETED` |
| 4 | 50% | 1,250,000주 | 121,477 / 24,295주 | 11일 | 4,636,765,625원 | `COMPLETED` |

- 계획 3은 2027-02-17∼23에
  `121,477주 × 6일 + 21,138주`로 완료했다. BUY/SELL 각각
  37주문·750,000주·2,597,008,290원이며 수수료·세금·취소·열린 주문·
  예약수량·예약현금은 모두 0이다.
- 계획 4는 2027-02-24∼03-06에
  `121,477주 × 10일 + 35,230주`로 완료했다. BUY/SELL 각각
  62주문·1,250,000주·4,636,765,625원이며 같은 비용·잔류 원장 0
  조건을 통과했다.
- 계획 4 완료 뒤 인수계정 177은 2,500,000주, LP181은
  2,499,099주, 양쪽 예약수량 0이다. 종목 전체 보유합계는 기존
  발행주식 10,000,000주와 계속 일치한다.
- 정책 v6·v7은 각 계획 완료와 함께 `RETIRED`, 계약 4는 다음
  checkpoint를 받을 수 있는 `ALLOCATED`로 복귀했다.
- API 응답뿐 아니라 계획 row, source/target 주문 링크, BUY/SELL
  execution, 세금·수수료, 현재 보유·현금, 종목 열린 주문을 독립 SQL로
  다시 합산해 같은 결과를 확인했다.

계속해서 75%와 100%도 각각 별도 계획으로 완료했다.

| 계획 | 누적 분산율 | 증분 목표 | 실제 거래일 | 체결금액 | 완료 후 인수재고 |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 5 | 75% | 1,250,000주 | 11일 | 5,024,265,625원 | 1,250,000주 |
| 6 | 100% | 1,250,000주 | 11일 | 5,411,765,625원 | 0주 |

- 두 계획 모두 `121,477주 × 10일 + 35,230주`이며 BUY/SELL 각각
  62주문·1,250,000주다. 비용·취소·열린 주문·예약수량·예약현금은
  모두 0이고 계획 금액과 자본이전액이 일치한다.
- 계획 6 완료 뒤 LP181은 4,999,099주, 인수계정 177은 0주다.
  다른 보유자를 포함한 DEMO004 총보유는 10,000,000주, 총예약은
  0주로 현재 발행주식과 정확히 일치한다.
- 계약 4는 `COMPLETED`, 최종 policy v9은 `RETIRED`, 누적
  분산유통수량은 5,000,000주, 분산율은 `1.000000`이다.
- 계획 6의 BUY/SELL execution을 서로 잘못 연결한 임시 검증식을
  `order_id` 기준으로 바로잡아 다시 집계했고, 양쪽 각각 62체결·
  1,250,000주·5,411,765,625원임을 확인했다.

2027-03-28을 공식 장마감해 close run과 일별 snapshot을 만들고
`2027-03-29 00:00 / PRE_OPEN / REPORTS_AGGREGATED / PENDING`에서
다음 장을 열지 않았다. 성숙 전환 스크립트는 발행주식=보유합계,
인수재고·예약·열린 주문·active intent·활성 인수정책 0, 최신 완료
close `2027-03-28`을 다시 확인했다. 그 뒤 maturity change 1을 남기며
DEMO004를 source `STRESS / 0.00500040`에서 target `MATURE /
1.00000000`으로, 효력일 `2027-03-29`에 승격했다.

따라서 CODEX9의 D4 lifecycle은 완료됐다. 이 완료는 현재 소형
10,000,000주 구조의 인수 lifecycle 완료이며, 최종
189,541,726 발행주식·94,770,863 유통주식·20,050원·
3,800,312,606,300원 시총 직접 rebase가 끝났다는 뜻은 아니다.
다음 단일 수치는 D5 5% checkpoint다.

### 2026-08-01 — CODEX5 독립 재현과 D5 5% 완료

권위 CODEX8 artifact를 별도 업무 schema
`STOCK_V4_REPLAY_20260801_CODEX5`, batch schema
`STOCK_V4_REPLAY_BATCH_20260801_CODEX5`에 다시 물질화해 같은 경로를
독립 재현했다. 운영 `STOCK_SERVICE`와 `STOCK_BATCH_METADATA`는 대상에서
제외했다.

- DEMO004 계획 1∼6의 목표·제출·BUY 실체결은 모두
  `4,974,998주`로 일치했고, 체결금액 합계는
  `19,241,346,425원`, 자본이전 합계는 `19,163,526,920원`이다.
  최초 LP 현금 `77,819,505원`을 더하면 두 금액이 정확히 일치한다.
- DEMO004 인수계정 177은 `0주`, LP181은 `4,999,099주`, 다른
  자동·기관 보유자는 합계 `901주`, 시스템 보관은 `5,000,000주`다.
  총보유 `10,000,000주`, 총예약 `0주`, 열린 주문 `0건`, 계약 4
  `COMPLETED / policy v9`를 독립 SQL로 확인했다.
- 2027-03-28을 공식 마감하고
  `2027-03-29 00:00 / PRE_OPEN / REPORTS_AGGREGATED`에서 maturity
  change 1을 생성했다. DEMO004는 `MATURE / 1.00000000`, 효력일
  `2027-03-29`이며 감사행은 정확히 1건이다.

그 다음 장을 실제 개장한 뒤 DEMO005 현재값을 다시 읽었다. 인수계정
178은 `1,492,500주`, 계약 누적 분산은 `7,500주 / 0.5%`, LP182는
`6,942주`, 종목 총보유는 `3,000,000주`, 예약·열린 주문은 0이었다.
따라서 5% 절대 checkpoint의 증분은 추정이 아니라
`75,000 - 7,500 = 67,500주`다.

| 계획 | 종목 | 누적 분산율 | 증분 목표 | 일일/단일 상한 | 실제 거래일 | 결과 |
| ---: | --- | ---: | ---: | ---: | ---: | --- |
| 7 | DEMO005 | 5% | 67,500주 | 36,443 / 7,288주 | 2일 | `COMPLETED` |

- 2027-03-30에는 36,443주, 03-31에는 31,057주를 체결했다. 마지막
  날 child는 `7,288주 × 4 + 1,905주`다.
- BUY/SELL은 각각 11건·67,500주·1,039,230,850원이며 수수료·세금·
  취소·열린 주문·예약수량·예약현금은 모두 0이다.
- LP182의 시작현금 `120,961,420원`을 먼저 사용해 funding-source
  이전액은 `918,269,430원`이다. 계획 금액과 자본이전액을 같은 값으로
  잘못 비교하지 않는다.
- 완료 뒤 인수계정은 `1,425,000주`, LP182는 `74,442주`, 계약 누적
  분산은 `75,000주 / 5%`, 계약 5는 `ALLOCATED / policy v4`다.

이어 DEMO005도 checkpoint를 섞지 않고 10%와 25%를 각각 별도 계획으로
완료했다.

| 계획 | 누적 분산율 | 증분 목표 | 실제 거래일 | 체결금액 | 결과 |
| ---: | ---: | ---: | ---: | ---: | --- |
| 8 | 10% | 75,000주 | 3일 | 1,163,398,160원 | `COMPLETED` |
| 9 | 25% | 225,000주 | 7일 | 3,547,205,520원 | `COMPLETED` |

- 계획 8은 2027-04-01~03, 계획 9는 2027-04-04~10에 실행했다.
  두 계획 모두 목표·제출·BUY/SELL 체결수량이 일치하며, 체결금액과
  funding-source 이전액도 각각 일치한다.
- 계획 9의 일별 체결은 `36,443주 × 6일 + 6,342주`다. 일일 상한
  `36,443주`, 단일 상한 `7,288주`를 넘지 않았다.
- 완료 뒤 인수계정 178은 `1,125,000주`, LP182는 `374,442주`,
  계약 누적 분산은 `375,000주 / 25%`다. DEMO005 총보유는
  `3,000,000주`, 총예약·열린 주문은 0이다.
- policy v6은 `RETIRED`, 계약 5는 `ALLOCATED`로 복귀했다.

DEMO005 50% checkpoint의 증분 `375,000주`도 별도 plan 10으로
완료했다. policy v7과 plan 10의 효력일은 2027-04-11이며 source 178,
target LP182/mandate 5, funding source 164만 결합했다.

- 2027-04-11~21의 11거래일에
  `36,443주 × 10일 + 10,570주 = 375,000주`를 체결했다.
- 목표·제출·BUY/SELL 체결은 모두 `375,000주`, 체결대금과
  funding-source 이전액은 모두 `6,097,060,420원`이다.
- 완료 뒤 인수계정 178은 `750,000주`, LP182는 `749,442주`,
  D5 누적 분산은 `750,000주 / 50%`다.
- DEMO005 총보유 `3,000,000주`, 총예약·열린 주문·예약현금 0,
  plan `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v7
  `RETIRED`, 계약 5 `ALLOCATED`를 독립 SQL로 확인했다.

DEMO005 75% checkpoint 증분 `375,000주`는 별도 plan 11로
완료했다. policy v8과 plan 11의 효력일은 2027-04-22다.

- 2027-04-22~05-02의 11거래일에
  `36,443주 × 10일 + 10,570주 = 375,000주`를 체결했다.
- 목표·제출·BUY/SELL 체결은 모두 `375,000주`, 체결대금과
  funding-source 이전액은 모두 `6,329,560,420원`이다.
- 완료 뒤 인수계정 178은 `375,000주`, LP182는 `1,124,442주`,
  D5 누적 분산은 `1,125,000주 / 75%`다.
- DEMO005 총보유 `3,000,000주`, 총예약·열린 주문·예약현금 0,
  plan `COMPLETED / open_slot=NULL`, policy v8 `RETIRED`, 계약 5
  `ALLOCATED`를 독립 SQL로 대사했다.

DEMO005 100% checkpoint 증분 `375,000주`는 별도 plan 12로
완료했다. policy v9과 plan 12의 효력일은 2027-05-03이다.

- DB의 target BUY execution을 날짜별로 다시 합산한 실제 거래일은
  2027-05-03~13의 11일이다. 일별 수량은
  `36,443주 × 10일 + 10,570주 = 375,000주`다.
- 목표·제출·BUY/SELL 체결은 모두 `375,000주`, 체결대금과
  funding-source 이전액은 모두 `6,562,060,420원`이다.
- 완료 뒤 인수계정 178은 `0주`, LP182는 `1,499,442주`, D5 누적
  분산은 `1,500,000주 / 100%`다. 시스템 잠금보관 1,500,000주와
  다른 보유자를 포함한 종목 총보유는 발행주식 `3,000,000주`와 같다.
- 총예약·열린 주문·예약현금 0, plan
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v9
  `RETIRED`, 계약 5 `COMPLETED`를 독립 SQL로 대사했다.

2027-05-04와 05-07에는 외부 MySQL 연결이 초기 handshake 단계에서
각각 한 번 끊겼다. 두 번 모두 실행기가 fail-close했고, 당일 체결
21,864주와 다음 대기 SELL 7,288주·예약 7,288주만 남은 상태를 SQL로
확인했다. 동일 계획 재개는 대기 SELL을 먼저 결합한 뒤
`7,288 + 3주`만 추가해 당일 총량 36,443주를 맞췄으며 중복 체결은
0이었다.

이 실측에 따라 liquidity-distribution day runner는 오류 문자열이
`waiting for initial communication packet`인 연결 성립 전 실패에만
최대 3회 재시도한다. 서버 적용 여부가 불명확한 다른 SQL 오류는
재시도하지 않고 계속 즉시 중단한다. 2027-05-08 실제 실행에서 같은
handshake 오류가 발생한 뒤 2번째 연결로 복구돼 그날 36,443주와
열린 주문·예약수량 0을 완결함으로써 보강 경로를 검증했다.

2027-05-13을 공식 마감했다. close cycle 720에서 rollover 394건,
포트폴리오 정산 151건, reports aggregation 1,027건을 완료하고
2027-05-14 00:00 `PRE_OPEN / REPORTS_AGGREGATED`에서 다음 장을 열지
않았다. 성숙 gate는 인수재고·예약·열린 주문·active intent·활성정책 0과
최신 완료 close를 다시 검사한 뒤 maturity change id 2를 생성했다.
DEMO005는 source `STRESS / 0.00500000`에서 target
`MATURE / 1.00000000`으로, 효력일 2027-05-14에 전환됐다.

그 뒤 2027-05-14 정규장을 실제 개장하고 다음 단일 종목 DEMO006을
다시 측정했다.

- 계약 6은 `ALLOCATED / policy v3`, 발행 `1,250,000주`, 유통
  `625,000주`, 인수계정 179 보유 `621,875주`, 예약 0주다.
- 기존 분산유통은 `3,125주 / 0.5%`이므로 5% 절대 checkpoint 증분은
  `31,250 - 3,125 = 28,125주`다.
- 전용 LP183/mandate 6의 시작보유는 `2,903주`, 시작현금은
  `134,053,600원`이다. 다른 보유자를 포함한 DEMO006 총보유는
  발행주식 `1,250,000주`, 총예약은 0주다.

DEMO006 5% checkpoint 증분 `28,125주`는 plan 13으로 완료했다.

- 기준거래량 `151,846주`, 일일상한 `15,184주`, 단일상한
  `3,036주`를 고정하고 2027-05-15~16 이틀에
  `15,184 + 12,941 = 28,125주`를 체결했다.
- 목표·제출·BUY/SELL 체결은 모두 `28,125주`, 체결대금은
  `1,183,502,750원`이다. LP183 시작현금 `134,053,600원`을 먼저
  사용해 funding-source 이전액은 `1,049,449,150원`이다.
- 완료 뒤 인수계정 179는 `593,750주`, LP183은 `31,028주`, 계약
  누적 분산은 `31,250주 / 5%`다. 종목 총보유 `1,250,000주`,
  예약·열린 주문·예약현금 0, policy v4 `RETIRED`, 계약 6
  `ALLOCATED`를 확인했다.

DEMO006 10% checkpoint 증분 `31,250주`는 plan 14로 완료했다.

- 2027-05-17~19의 3거래일에
  `15,184 + 15,184 + 882 = 31,250주`를 체결했다. 마지막 장은
  단일상한보다 작은 `882주` 한 주문만 생성했다.
- 목표·제출·BUY/SELL 체결은 모두 `31,250주`, 체결대금과
  funding-source 이전액은 모두 `1,333,122,400원`이다.
- 완료 뒤 인수계정 179는 `562,500주`, LP183은 `62,278주`, 누적
  분산은 `62,500주 / 10%`다. 종목 총보유 `1,250,000주`,
  예약·열린 주문·예약현금 0, policy v5 `RETIRED`, 계약 6
  `ALLOCATED`를 확인했다.

다음 단일 수치는 DEMO006 25% checkpoint 증분 `93,750주`다. D6의
50% 정책이나 D7, share/price rebase는 이 계획 완료 전 예약하지 않는다.

DEMO006 25% checkpoint 증분 `93,750주`는 plan 15로 완료했다.

- 기준거래량 `151,846주`, 일일상한 `15,184주`, 단일상한
  `3,036주`를 그대로 고정하고 2027-05-20~26의 7거래일에
  `15,184주 × 6일 + 2,646주 = 93,750주`를 체결했다.
- 인수계정 179의 SELL과 LP183의 BUY는 각각 `93,750주 / 37체결 /
  4,118,142,300원`이다. 계획의 목표·제출·체결수량과
  funding-source 이전액도 모두 같은 수량·금액으로 대사됐다.
- 완료 뒤 인수계정 179는 `468,750주`, LP183은 `156,028주`, 계약
  누적 분산은 `156,250주 / 25%`다. 종목 총보유 `1,250,000주`,
  총예약·열린 주문·예약현금 0, plan 15
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v6
  `RETIRED`, 계약 6 `ALLOCATED`를 확인했다.

다음 단일 수치 레버는 DEMO006 50% checkpoint 증분 `156,250주`다.
25% 완료값을 source로 다시 측정한 뒤에만 policy v7과 새 분산계획을
예약하며, 75% 이후 수치는 50% 완료 전 생성하지 않는다.

DEMO006 50% checkpoint 증분 `156,250주`는 plan 16으로 완료했다.

- 2027-05-27~06-06의 11거래일에
  `15,184주 × 10일 + 4,410주 = 156,250주`를 체결했다. 마지막 날은
  단일상한에 맞춰 `3,036주 + 1,374주` 두 주문만 생성했다.
- 인수계정 179의 SELL과 LP183의 BUY는 각각 `156,250주 / 62체결 /
  7,249,097,700원`이다. 계획의 목표·제출·체결수량과
  funding-source 이전액도 모두 같은 수량·금액이다.
- 완료 뒤 인수계정 179는 `312,500주`, LP183은 `312,278주`, 계약
  누적 분산은 `312,500주 / 50%`다. 종목 총보유 `1,250,000주`,
  총예약·열린 주문·예약현금 0, plan 16
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v7
  `RETIRED`, 계약 6 `ALLOCATED`를 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO006 75% checkpoint 증분 `156,250주`다.
50% 완료값을 source로 다시 측정한 뒤 policy v8과 새 분산계획 하나만
생성한다.

DEMO006 75% checkpoint 증분 `156,250주`는 plan 17로 완료했다.

- 2027-06-07~17의 11거래일에
  `15,184주 × 10일 + 4,410주 = 156,250주`를 체결했고, 마지막 날은
  `3,036주 + 1,374주` 두 주문으로 마감했다.
- 인수계정 179의 SELL과 LP183의 BUY는 각각 `156,250주 / 62체결 /
  7,760,729,400원`이다. 계획의 목표·제출·체결수량과
  funding-source 이전액도 동일하다.
- 완료 뒤 인수계정 179는 `156,250주`, LP183은 `468,528주`, 계약
  누적 분산은 `468,750주 / 75%`다. 종목 총보유 `1,250,000주`,
  총예약·열린 주문·예약현금 0, plan 17
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v8
  `RETIRED`, 계약 6 `ALLOCATED`를 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO006 100% checkpoint의 마지막
`156,250주`다. 완료 뒤 인수계정이 정확히 0주가 되지 않으면 장마감과
MATURE 전환을 금지한다.

DEMO006 100% checkpoint의 마지막 `156,250주`는 plan 18로 완료했다.

- 2027-06-18~28의 11거래일에
  `15,184주 × 10일 + 4,410주 = 156,250주`를 체결했고, 마지막 날은
  `3,036주 + 1,374주` 두 주문으로 마감했다.
- 인수계정 179의 SELL과 LP183의 BUY는 각각 `156,250주 / 62체결 /
  8,623,195,400원`이다. 계획의 목표·제출·체결수량과
  funding-source 이전액도 동일하다.
- 마지막 날의 MySQL 초기 handshake가 한 번 끊겼지만, 연결 성립 전
  오류에만 허용한 제한 재시도 2회차로 복구됐다. 재개 후 당일 체결은
  마지막 `4,410주`뿐이며 중복 체결은 0이다.
- 완료 뒤 인수계정 179는 정확히 `0주`, LP183은 `624,778주`, 계약
  누적 분산은 `625,000주 / 100%`다. 종목 총보유 `1,250,000주`,
  총예약·열린 주문·예약현금 0, plan 18
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v9
  `RETIRED`, 계약 6 `COMPLETED`를 독립 SQL과 check-only로 확인했다.

다음 단일 작업은 2027-06-28 장을 공식 마감하고 모든 사후 원장을
완료한 뒤 DEMO006만 `MATURE / 1.00000000`으로 승격하는 것이다.
DEMO007의 5% checkpoint는 이 승격이 끝난 뒤에만 시작한다.

2027-06-28 장을 공식 마감해 close cycle 858과 reports aggregation을
완료하고, 2027-06-29 00:00 `PRE_OPEN / REPORTS_AGGREGATED`에서
DEMO006 성숙 gate를 실행했다. 인수재고·예약·열린 주문·active intent·
활성정책이 모두 0이고 최신 close가 완료된 것을 다시 확인한 뒤 maturity
change id 3을 생성했다. DEMO006은 source `STRESS / 0.00500000`에서
target `MATURE / 1.00000000`으로, 효력일 2027-06-29에 전환됐다.

2027-06-29 정규장을 연 뒤 DEMO007 시작값을 다시 측정했다.

- 계약 7은 `ALLOCATED / policy v3`, 발행 `400,000주`, 유통
  `200,000주`, 인수계정 180 보유 `198,999주`, 예약 0주다.
- 기존 분산유통은 `1,001주 / 0.5005%`이므로 5% 절대 checkpoint
  증분은 `10,000 - 1,001 = 8,999주`다.
- 전용 LP184의 시작보유는 `934주`, 시작현금은 `128,025,900원`,
  funding source 164 현금은 `37,218,029,260원`이다. DEMO007
  현재가는 `122,500원`, 기준거래량은 `48,591주`이며, 다른 보유자를
  포함한 종목 총보유는 발행주식 `400,000주`, 총예약은 0주다.

다음 단일 수치 레버는 DEMO007 5% checkpoint 증분 `8,999주`다.
역할 수용력과 인수 가용재고를 다시 통과한 뒤에만 policy v4와 새
분산계획을 생성한다.

DEMO007 5% checkpoint 증분 `8,999주`는 plan 19로 완료했다.

- 기준거래량 `48,591주`, 일일상한 `4,859주`, 단일상한 `971주`를
  고정하고 2027-06-30~07-01 이틀에 `4,859 + 4,140 = 8,999주`를
  체결했다. 마지막 날은 `971주 × 4 + 256주`로 잔여를 닫았다.
- 인수계정 180의 SELL과 LP184의 BUY는 각각 `8,999주 / 11체결 /
  1,107,419,400원`이다. LP184 시작현금 `128,025,900원`을 먼저
  사용해 funding-source 이전액은 `979,393,500원`이다.
- 완료 뒤 인수계정 180은 `190,000주`, LP184는 `9,933주`, 계약
  누적 분산은 `10,000주 / 5%`다. 종목 총보유 `400,000주`,
  총예약·열린 주문·예약현금 0, plan 19
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v4
  `RETIRED`, 계약 7 `ALLOCATED`를 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO007 10% checkpoint 증분 `10,000주`다.
5% 완료값을 source로 다시 측정한 뒤 policy v5와 새 분산계획을 생성한다.

DEMO007 10% checkpoint 증분 `10,000주`는 plan 20으로 완료했다.

- 2027-07-02~04의 3거래일에
  `4,859 + 4,859 + 282 = 10,000주`를 체결했다. 마지막 날은 단일상한
  아래의 `282주` 한 주문만 생성했다.
- 인수계정 180의 SELL과 LP184의 BUY는 각각 `10,000주 / 13체결 /
  1,242,199,800원`이며, funding-source 이전액도 같은 금액이다.
- 완료 뒤 인수계정 180은 `180,000주`, LP184는 `19,933주`, 계약
  누적 분산은 `20,000주 / 10%`다. 종목 총보유 `400,000주`,
  총예약·열린 주문·예약현금 0, plan 20
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v5
  `RETIRED`, 계약 7 `ALLOCATED`를 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO007 25% checkpoint 증분 `30,000주`다.
10% 완료값을 source로 다시 측정한 뒤 policy v6과 새 분산계획을 생성한다.

DEMO007 25% checkpoint 증분 `30,000주`는 plan 21로 완료했다.

- 2027-07-05~11의 7거래일에
  `4,859주 × 6일 + 846주 = 30,000주`를 체결했고, 마지막 날은
  `846주` 한 주문으로 잔여를 닫았다.
- 인수계정 180의 SELL과 LP184의 BUY는 각각 `30,000주 / 37체결 /
  3,802,614,600원`이며, funding-source 이전액도 같은 금액이다.
- 완료 뒤 인수계정 180은 `150,000주`, LP184는 `49,933주`, 계약
  누적 분산은 `50,000주 / 25%`다. 종목 총보유 `400,000주`,
  총예약·열린 주문·예약현금 0, plan 21
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, policy v6
  `RETIRED`, 계약 7 `ALLOCATED`를 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO007 50% checkpoint 증분 `50,000주`다.
25% 완료값을 source로 다시 측정한 뒤 policy v7과 새 분산계획을 생성한다.

DEMO007 50% checkpoint 증분 `50,000주`는 plan 22로 완료했다.

- 2027-07-12~22의 11거래일에
  `4,859주 × 10일 + 1,410주 = 50,000주`를 체결했고, 마지막 날은
  `971주 + 439주` 두 주문으로 잔여를 닫았다.
- LP184의 BUY는 `50,000주 / 62체결 / 6,584,426,900원`이며,
  계획의 제출·체결수량·체결금액·funding-source 이전액이 모두 같다.
  2027-07-16 네 번째 tranche 직전 MySQL 초기 handshake가 한 번
  끊겼지만 초기 연결 오류 전용 제한 재시도 2회차로 복구됐고, 중복
  주문·중복 체결은 0이다.
- 완료 뒤 인수계정 180은 `100,000주`, LP184는 `99,933주`, 계약
  누적 분산은 `100,000주 / 50%`다. 종목 총보유 `400,000주`,
  총예약·열린 주문·예약현금 0, plan 22
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, 계약 7
  `ALLOCATED / policy v7`을 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO007 75% checkpoint 증분 `50,000주`다.
50% 완료값을 source로 다시 측정한 뒤 policy v8과 새 분산계획 하나만
생성한다. 이 단계가 완료되기 전에는 100% 정책이나 직접 주식수 보정을
예약하지 않는다.

DEMO007 75% checkpoint 증분 `50,000주`는 plan 23으로 완료했다.

- 2027-07-23~08-02의 11거래일에
  `4,859주 × 10일 + 1,410주 = 50,000주`를 체결했고, 마지막 날은
  `971주 + 439주` 두 주문으로 잔여를 닫았다.
- LP184의 BUY는 `50,000주 / 62체결 / 6,894,426,900원`이며,
  계획의 제출·체결수량·체결금액·funding-source 이전액이 모두 같다.
- 완료 뒤 인수계정 180은 `50,000주`, LP184는 `149,933주`, 계약
  누적 분산은 `150,000주 / 75%`다. 종목 총보유 `400,000주`,
  총예약·열린 주문·예약현금 0, plan 23
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, 계약 7
  `ALLOCATED / policy v8`을 독립 SQL과 check-only로 확인했다.

다음 단일 수치 레버는 DEMO007 100% checkpoint의 마지막
`50,000주`다. 75% 완료값을 source로 다시 측정한 뒤 policy v9과 새
분산계획 하나만 생성한다. 완료 뒤 인수계정이 정확히 0주가 아니면
장마감·MATURE 전환·직접 주식수 보정을 모두 금지한다.

DEMO007 100% checkpoint의 마지막 `50,000주`는 plan 24로 완료했다.

- 2027-08-03~13의 11거래일에
  `4,859주 × 10일 + 1,410주 = 50,000주`를 체결했고, 마지막 날은
  `971주 + 439주` 두 주문으로 잔여를 닫았다.
- LP184의 BUY는 `50,000주 / 62체결 / 7,204,426,900원`이며,
  계획의 제출·체결수량·체결금액·funding-source 이전액이 모두 같다.
- 완료 뒤 인수계정 180은 정확히 `0주`, LP184는 `199,933주`, 계약
  누적 분산은 `200,000주 / 100%`다. 종목 총보유 `400,000주`,
  총예약·열린 주문·예약현금 0, plan 24
  `COMPLETED / open_slot=NULL / FILLED_TARGET_REACHED`, 계약 7
  `COMPLETED / policy v9`을 독립 SQL과 check-only로 확인했다.

다음 단일 작업은 2027-08-13 장을 공식 마감하고 모든 사후 원장을
완료한 뒤 DEMO007만 `MATURE / 1.00000000`으로 승격하는 것이다.
DEMO008 생애주기는 이 승격이 끝난 뒤 현재 상태를 다시 측정해서 시작한다.

2027-08-13 장을 공식 마감해 close cycle 996과 reports aggregation을
완료하고, 2027-08-14 00:00 `PRE_OPEN / REPORTS_AGGREGATED`에서
DEMO007 성숙 gate를 실행했다. 인수재고·예약·열린 주문·ACTIVE intent·
활성정책이 모두 0이고 최신 close가 완료된 것을 다시 확인한 뒤 maturity
change id 4를 생성했다. DEMO007은 source `STRESS / 0.00500500`에서
target `MATURE / 1.00000000`으로, 효력일 2027-08-14에 전환됐다.

2027-08-14 정규장을 연 뒤 DEMO008 시작값을 다시 측정했다.

- DRAFT 목표 원장에는 DEMO008이 `PREPARING / 0.00000000 /
  activation=NULL`로 정확히 한 행 존재한다.
- 실제 instrument·price·market config·인수계약·보유행은 모두 아직
  존재하지 않는다. 따라서 기존 종목이나 계정의 수치를 재사용하지 않고
  준비상장 source `3,807,143 issued / 1,903,571 tradable / 12,530원`을
  신규상장 API로 생성하는 것이 다음 단일 작업이다.
- 최종 목표와의 부족분 `+68,354,084 issued / +34,177,042 tradable /
  +64,670원 / +5,523,143,222,610원 cap`은 의도적으로 그대로 남기고,
  DEMO008 생애주기 완료 뒤 기존 7종목과 함께 직접 rebase한다.

DEMO008 준비상장 source와 역할 원장을 2027-08-14 정규장에서 생성했다.

- instrument는 `3,807,143 issued / 1,903,571 tradable / 12,530원`,
  시장은 아직 `enabled=false / CLOSED`다.
- 인수계약 8의 계정 187은 `1,894,054주`, LP mandate 8의 계정 188은
  seed `9,517주`와 현금 `119,248,010원`, 잠금계정 186은
  `1,903,572주`를 보유한다. 전체 보유합계는 발행주식과 일치하고
  모든 예약수량은 0이다.
- LP mandate는 `PENDING`, transition은 `PENDING_ACTIVATION`, 효력일은
  `2027-08-15`다. reference volume `462,480주`, max order
  `3,469주`가 source 계약과 일치한다.
- 인수계약은 `ALLOCATED / policy v1`이며 quantity limit 0의 초기
  passive 정책만 ACTIVE다. 5% 추가 공급정책이나 분산계획은 아직
  생성하지 않았으므로 listing과 checkpoint 순서가 뒤집히지 않는다.
- 열린 주문·ACTIVE intent는 0이다. 다음 단일 작업은 2027-08-14 장을
  공식 마감하고 장전 LP provisioning으로 시장과 target을 원자 활성화해
  2027-08-15 첫 정규장을 여는 것이다.

2027-08-14 장마감 close cycle 999를 완료하고 2027-08-15 장전 LP
provisioning과 readiness를 실행했다.

- DEMO008 시장은 `enabled=true / OPEN`, target은
  `STRESS / 0.00499955 / activation=2027-08-15`로 원자 전환됐다.
- LP mandate 8은 `ACTIVE`, transition은 `LIVE_ACTIVE`, 활성시각은
  `2027-08-15 05:30:00`이다. seed 보유·현금은 각각 `9,517주 /
  119,248,010원`이고 인수재고는 `1,894,054주`다.
- 전체 보유 `3,807,143주`, 총예약·열린 주문·ACTIVE intent 0을
  개장 직후 독립 SQL로 확인했다.
- 다음 단일 작업은 첫 상장일 2027-08-15를 공식 마감하고 일봉·정산·
  reports를 확정하는 것이다. 그 reports gate 전에는 5% 정책과
  유동성 분산계획을 만들지 않는다.

첫 상장일 close run 446은 `0체결 / 0주 / 0원 / 종가 12,530원`으로
완료됐고, 2027-08-16 00:00 reports gate에서 5% 증분 계획을 결합했다.

- 역할 수용력 forecast는 증분 `85,662주`와 최소 headroom
  `33,247,155,367.33원`을 적용해 네 경제 역할이 모두 PASS했다.
- policy v2와 plan 25는 같은 효력일 2027-08-16, 기준거래량
  `462,480주`, 일일상한 `46,248주`, 단일상한 `9,249주`로 고정했다.
- 2027-08-16~17 이틀에 `46,248 + 39,414 = 85,662주`를 실제
  체결했다. LP188 BUY는 `11체결 / 1,078,143,030원`이고 LP 시작현금
  `119,248,010원`을 먼저 사용해 funding-source 이전액은
  `958,895,020원`이다.
- 완료 뒤 인수계정 187은 `1,808,392주`, LP188은 `95,179주`로 누적
  5% 목표와 일치한다. 전체 보유 `3,807,143주`, 총예약·열린 주문 0,
  plan 25 `COMPLETED`, 계약 8 `ALLOCATED / policy v2`를 check-only와
  독립 SQL로 확인했다.

다음 단일 수치 레버는 DEMO008 10% checkpoint 증분 `95,179주`다.
5% 완료값에서 역할 수용력을 다시 계산한 뒤 policy v3과 새 계획 하나만
생성한다.

DEMO008 10% checkpoint 증분 `95,179주`는 plan 26으로 완료했다.

- 역할 수용력 forecast는 증분 `95,179주`와 최소 headroom
  `33,247,155,367.33원`을 적용해 네 경제 역할이 모두 PASS했다.
- policy v3과 plan 26은 효력일 2027-08-18, 기준거래량 `462,480주`,
  일일상한 `46,248주`, 단일상한 `9,249주`로 고정했다.
- 2027-08-18~20의 3거래일에 `46,248 + 46,248 + 2,683 =
  95,179주`를 실제 체결했다. LP188 BUY는 `13체결 /
  1,208,961,290원`이며 계획의 제출수량·체결수량·체결금액·
  funding-source 이전액이 모두 일치한다.
- 완료 뒤 인수계정 187은 `1,713,213주`, LP188은 `190,358주`로 누적
  10% 목표와 일치한다. 자금계정 164의 잔액은
  `8,342,684,350원`, 전체 보유는 `3,807,143주`, 총예약·열린 주문 0,
  plan 26 `COMPLETED / FILLED_TARGET_REACHED`, 계약 8
  `ALLOCATED / policy v3`임을 check-only와 독립 SQL로 확인했다.

다음 단일 수치 레버는 DEMO008 25% checkpoint 증분 `285,535주`다.
누적 목표는 `ceil(1,903,571 × 25%) = 475,893주`이며, 일일상한 기준
예상 최소기간은 7거래일이다. 역할별 AUM 수용력뿐 아니라 계획 전체의
상한가격 기준 필요현금과 자금계정의 예약 차감 후 가용현금을 함께
검사한다. 현재 잔액으로 25%가 가능하더라도 뒤의 50% 증분 `475,893주`는
약 64억원 규모라 부족할 수 있으므로, 계획 생성 전에
`현재값 / 전체 checkpoint 필요액 / 부족액 / 공식 보충액 / 보충 후 잔여
부족액`을 기록하고 잔여 부족액이 0일 때만 실행한다. 이미 매매로 인수계정에
들어온 현금은 임의 SQL로 자금계정에 되돌리지 않는다.

DEMO008 25% checkpoint 증분 `285,535주`는 policy v4·plan 27로
완료했다.

- 실행 전 가격은 `12,770원`, 가격제한율은 `30%`였다. 전체 계획을
  상한가로 모두 사는 보수적 필요현금은 `4,740,166,535원`, LP188과
  자금계정 164의 합산 가용현금은 `8,342,684,350원`, 부족액은 0원이었다.
  열린 주문·예약현금도 0이었다.
- 역할 수용력 forecast는 증분 `285,535주`와 최소 headroom
  `33,247,155,367.33원`을 적용해 네 경제 역할이 모두 PASS했다.
- 2027-08-21~27의 7거래일에
  `46,248주 × 6일 + 8,047주 = 285,535주`를 실제 체결했다. LP188 BUY는
  `37체결 / 3,699,207,720원`이고 계획의 제출·체결수량·체결금액·
  funding-source 이전액이 모두 일치한다.
- 완료 뒤 인수계정 187은 `1,427,678주`, LP188은 `475,893주`로 누적
  25% 목표와 일치한다. 자금계정 164 잔액은 `4,643,476,630원`, 종목
  전체 보유는 `3,807,143주`, 총예약·열린 주문·예약현금 0, plan 27
  `COMPLETED / FILLED_TARGET_REACHED`, 계약 8 `ALLOCATED / policy v4`를
  check-only와 독립 SQL로 확인했다.

다음 단일 수치 레버는 DEMO008 50% checkpoint 증분 `475,893주`다.
25% 완료 뒤 실제 가격 `13,140원`과 가격제한율 `30%`를 다시 읽은 결과,
전체 계획 필요현금은 `8,129,204,226원`, 실제 가용현금은
`4,643,476,630원`, 절대 부족액은 `3,485,727,596원`이다. 역할별 AUM
수용력은 같은 증분과 최소 headroom으로 네 역할 모두 PASS했다. 따라서
공식 LP 관리자 현금조정 API로 LP188에 부족액만 `ADMIN_DEPOSIT`하고,
보충 후 합산 가용현금이 필요현금과 정확히 같으며 원장 1건이 생성됐는지
대사한 뒤 policy v5와 다음 계획을 만든다. 직접 SQL 현금 수정이나 다음
checkpoint 자금의 선입금은 금지한다.

DEMO008 50% checkpoint 증분 `475,893주`는 policy v5·plan 28로
완료했다.

- 공식 LP 관리자 현금조정 API로 절대 부족액 `3,485,727,596원`만
  LP188에 입금했다. `ADMIN_DEPOSIT / DEPOSIT` 원장은 정확히 1건이고,
  보충 후 LP188 `3,485,727,596원` + 자금계정 164
  `4,643,476,630원` = 필요현금 `8,129,204,226원`으로 잔여 부족액은
  0원이었다.
- 2027-08-28~09-07의 11거래일에
  `46,248주 × 10일 + 13,413주 = 475,893주`를 실제 체결했다. 마지막
  날은 `9,249주 + 4,164주` 두 주문으로 잔여를 닫았다.
- LP188 BUY는 `62체결 / 6,400,202,490원`이다. 시작 LP 현금
  `3,485,727,596원`을 먼저 사용했으므로 funding-source 이전액은
  `2,914,474,894원`이고, 계획의 제출·체결수량·체결금액과 독립 체결
  합계가 모두 같다.
- 완료 뒤 인수계정 187은 `951,785주`, LP188은 `951,786주`로 누적
  50% 목표와 일치한다. 자금계정 164 잔액은 `1,729,001,736원`, 종목
  전체 보유는 `3,807,143주`, 총예약·열린 주문·예약현금 0, plan 28
  `COMPLETED / FILLED_TARGET_REACHED`, 계약 8 `ALLOCATED / policy v5`를
  check-only와 독립 SQL로 확인했다.

다음 단일 수치 레버는 DEMO008 75% checkpoint 증분 `475,893주`다.
50% 완료 뒤 실제 가격 `13,760원`과 가격제한율 `30%`를 다시 읽은
상한가 기준 필요현금은 `8,512,773,984원`, 실제 가용현금은
`1,729,001,736원`, 절대 부족액은 `6,783,772,248원`이다. 역할별 AUM
수용력을 다시 forecast한 뒤 같은 공식 LP 관리자 API로 이 부족액만
입금하고, 원장 1건·잔여 부족액 0을 확인한 뒤 policy v6과 다음 계획을
만든다.

DEMO008 75% checkpoint 증분 `475,893주`는 policy v6·plan 29로
완료했다.

- 공식 LP 관리자 현금조정 API로 절대 부족액 `6,783,772,248원`만
  LP188에 입금했다. `ADMIN_DEPOSIT / DEPOSIT` 원장은 정확히 1건이고,
  보충 후 LP188 `6,783,772,248원` + 자금계정 164
  `1,729,001,736원` = 필요현금 `8,512,773,984원`으로 잔여 부족액은
  0원이었다. 역할별 AUM 수용력도 네 역할 모두 PASS했다.
- 2027-09-08~18의 11거래일에
  `46,248주 × 10일 + 13,413주 = 475,893주`를 실제 체결했다. 마지막
  날은 `9,249주 + 4,164주` 두 주문으로 잔여를 닫았다.
- LP188 BUY는 `62체결 / 6,695,256,150원`이다. LP 시작현금으로 전액
  충당돼 funding-source 이전액은 0원이며, 완료 후 LP 현금은
  `88,516,098원`, 자금계정 164는 `1,729,001,736원`으로 불변이다.
- 완료 뒤 인수계정 187은 `475,892주`, LP188은 `1,427,679주`로 누적
  75% 목표와 일치한다. 종목 전체 보유 `3,807,143주`, 총예약·열린
  주문·예약현금 0, plan 29 `COMPLETED / FILLED_TARGET_REACHED`, 계약 8
  `ALLOCATED / policy v6`를 check-only와 독립 SQL로 확인했다.

다음 마지막 수치 레버는 DEMO008 100% checkpoint 증분 `475,892주`다.
75% 완료 뒤 실제 가격 `14,380원`과 가격제한율 `30%`를 다시 읽은
상한가 기준 필요현금은 `8,896,325,048원`, LP와 자금계정 합산
가용현금은 `1,817,517,834원`, 절대 부족액은 `7,078,807,214원`이다.
역할별 AUM 수용력을 이 마지막 증분으로 다시 forecast하고, 공식 LP 관리자
API로 이 부족액만 입금해 원장 1건·잔여 부족액 0을 확인한 뒤 policy v7과
마지막 계획을 만든다. 완료 뒤 인수계정이 정확히 0주가 아니면 장마감·
MATURE 전환·기존 7종목 직접 rebase를 모두 금지한다.

DEMO008 100% checkpoint 증분 `475,892주`는 policy v7·plan 30으로
완료했다.

- 공식 LP 관리자 현금조정 API로 부족액 `7,078,807,214원`만
  LP188에 입금했다. `ADMIN_DEPOSIT / DEPOSIT` 원장은 정확히 1건이고,
  보충 후 LP188과 자금계정 164의 합산 가용현금은 보수적 필요현금
  `8,896,325,048원`과 같아 잔여 부족액이 0원이었다.
- 2027-09-19~29의 11거래일에
  `46,248주 × 10일 + 13,412주 = 475,892주`를 실제 체결했다.
  LP188 BUY는 `62체결 / 6,990,294,810원`이고, LP 시작현금으로 전액
  충당돼 funding-source 이전액은 0원이다.
- 완료 뒤 인수계정 187은 0주·현금 `26,072,065,490원`, LP188은
  `1,903,571주`·현금 `177,028,502원`, 자금계정 164 현금은
  `1,729,001,736원`이다. DEMO008 전체 보유는 발행주식과 같은
  `3,807,143주`, 열린 주문·예약주식·예약현금·ACTIVE intent는 모두
  0이다.
- plan 30은 `COMPLETED / submitted=filled=475,892 /
  FILLED_TARGET_REACHED`, 인수계약 8은 `COMPLETED / policy v7`이고
  이전 공급정책은 모두 `RETIRED`다.
- 실행기의 마지막 검증용 MySQL 조회에서 일시적인 SSL 읽기 오류가
  발생했지만, 그 전에 모든 mutation은 성공했다. 같은 mutation을
  재실행하지 않고 `--check-only`와 독립 SQL을 실행해 위 terminal
  상태를 다시 확인했다.

2027-09-29 장마감도 완료했다. full-market close run 491과 post-close
cycle 1137은 모두 `COMPLETED`이고, 취소 주문 0·holding snapshot 393·
price rollover 1이다. maturity change 5는 DEMO008을
`STRESS / 0.00499955 → MATURE / 1.00000000`으로 바꾸며 효력일을
2027-09-30으로 기록했다. 현재 시계는 정지된 `2027-09-30 REGULAR`이고
DEMO001~008 모두 `MATURE / distributed rate 1.0`이다.

### 기존 7종목 직접 수치 보정 강제 계약

인수 lifecycle 완료는 현재 소형 주식구조의 유통재고를 정리하는
선행조건일 뿐이다. 최종 단계에서는 DEMO008 추가만으로 총합을 맞추지
않고, 기존 DEMO001~007 각각의 발행주식수·유통주식수·기준가격을 3.1의
종목별 목표값으로 직접 수정해 시총을 맞춘다. 2027-02-09는 재현을 위한
불변 baseline이며 다음 표를 사후 변경하지 않는다.

| 수치 | 2027-02-09 기존 7종목 baseline | 기존 7종목 목표 | baseline 부족분 |
| --- | ---: | ---: | ---: |
| 발행주식 | 26,650,000주 | 505,128,588주 | +478,478,588주 |
| 유통주식 | 19,325,000주 | 366,289,285주 | +346,964,285주 |
| 시가총액 | 333,820,000,000원 | 39,023,153,275,600원 | +38,689,333,275,600원 |

실제 적용은 가장 최근 정지 장인 2027-09-30 live source를 잠근다.
신규상장 lifecycle 동안 가격이 바뀌었으므로 시총 부족액은 baseline과
다르며, 다음 값이 share 계획 생성 직전의 권위 있는 적용 원장이다.

| 범위 | 현재 발행주식 | 목표 발행주식 | 현재 유통주식 | 목표 유통주식 | 현재 시총 | 목표 시총 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 기존 DEMO001~007 | 26,650,000주 | 505,128,588주 | 19,325,000주 | 366,289,285주 | 384,085,000,000원 | 39,023,153,275,600원 |
| DEMO008 | 3,807,143주 | 72,161,227주 | 1,903,571주 | 36,080,613주 | 57,107,145,000원 | 5,570,846,724,400원 |
| 전체 | 30,457,143주 | 577,289,815주 | 21,228,571주 | 402,369,898주 | 441,192,145,000원 | 44,594,000,000,000원 |

따라서 live source 기준 직접 보정 부족분은 발행주식 `546,832,672주`,
유통주식 `381,141,327주`, 시가총액 `44,152,807,855,000원`이다. 기존
7종목만의 live 시총 부족분도 `38,639,068,275,600원`, DEMO008 부족분도
`5,513,739,579,400원`으로 따로 닫는다.

| 종목 | 현재 발행 → 목표 | 현재 유통 → 목표 | 현재가 → 목표가 | 현재 시총 → 목표 시총 |
| --- | ---: | ---: | ---: | ---: |
| DEMO001 | 1,000,000 → 18,945,251주 | 1,000,000 → 18,945,251주 | 32,200 → 198,600원 | 32,200,000,000 → 3,762,526,848,600원 |
| DEMO002 | 10,000,000 → 189,550,602주 | 10,000,000 → 189,550,602주 | 3,785 → 23,350원 | 37,850,000,000 → 4,426,006,556,700원 |
| DEMO003 | 1,000,000 → 18,954,126주 | 1,000,000 → 18,954,126주 | 84,000 → 518,000원 | 84,000,000,000 → 9,818,237,268,000원 |
| DEMO004 | 10,000,000 → 189,541,726주 | 5,000,000 → 94,770,863주 | 4,485 → 20,050원 | 44,850,000,000 → 3,800,311,606,300원 |
| DEMO005 | 3,000,000 → 56,862,505주 | 1,500,000 → 28,431,253주 | 17,810 → 94,600원 | 53,430,000,000 → 5,379,192,973,000원 |
| DEMO006 | 1,250,000 → 23,692,711주 | 625,000 → 11,846,356주 | 58,300 → 258,000원 | 72,875,000,000 → 6,112,719,438,000원 |
| DEMO007 | 400,000 → 7,581,667주 | 200,000 → 3,790,834주 | 147,200 → 755,000원 | 58,880,000,000 → 5,724,158,585,000원 |
| DEMO008 | 3,807,143 → 72,161,227주 | 1,903,571 → 36,080,613주 | 15,000 → 77,200원 | 57,107,145,000 → 5,570,846,724,400원 |

2027-10-01 효력의 share plan 1을 공식 장전 변환 경로로 적용했다.

- source는 2027-02-09 close run 259와 business-state version 467에
  고정했고, 실제 적용 직전 2027-09-30 live instrument·holding 값을 다시
  잠갔다.
- 8개 symbol plan과 393개 account-symbol holding plan을 만들었다.
  적용 전 보유합계 `30,457,143주`, 목표·적용 후 보유합계
  `577,289,815주`이고 계좌별 계획 불일치는 0건이다.
- 발행주식은 `30,457,143 → 577,289,815주`, 이번 적용량
  `+546,832,672주`, 적용 후 잔여 부족분 0주다.
- 유통주식은 `21,228,571 → 402,369,898주`, 이번 적용량
  `+381,141,327주`, 적용 후 잔여 부족분 0주다.
- DEMO001~008 각각에서 instrument 발행·유통주식과 계약 목표가 같고,
  종목별 보유합계와 발행주식도 같다. 종목별·전체 불일치는 모두 0건이다.
- 열린 주문·예약주식·예약현금·ACTIVE intent·열린 유동성 분산 계획은
  적용 전후 모두 0이다.
- plan 1은 `APPLIED / 2027-10-01 04:30:00`이고 coordinator는 가격·시총
  단계가 아직 없으므로 `PRE_OPEN / REPORTS_AGGREGATED / DEFERRED`에서
  의도대로 정지했다.

주식수 적용 직후 가격은 아직 바꾸지 않았다. 따라서 현재 시총은
`8,362,173,388,630원`, 목표 시총은 `44,594,000,000,000원`, 다음
가격·시총 단계의 절대 부족액은 `36,231,826,611,370원`이다. 이 차이를
주식수 단계의 실패로 보지 않고 다음 단일 레버로 명시적으로 넘긴다.

보정 순서는 `종목별 발행·유통주식 → 종목별 기준가격·시총 → 역할별
보유·현금 → 거래량 → 거래대금`으로 고정한다. 모든 단일 단계는
`적용 전 실제값 / 목표값 / 부족분 / 이번 적용량 / 적용 후 잔여 부족분`을
원장과 문서에 기록하고, 잔여 부족분이 0이 아니면 다음 단계로 넘어가지
않는다. 한 종목의 초과분, DEMO008, LP, 인수계정, 보관계정 또는 표시용
population multiplier로 다른 종목의 부족분을 상쇄하지 않는다. 가격과
주식수는 반드시 함께 검증해 `발행주식수 × 기준가격 = 종목별 목표 시총`을
각 종목에서 만족시킨다.

### 2026-08-02 — CODEX5 가격·시총·현금과 역할자본 단일 레버 실제 적용

쓰기 대상은 계속 격리 business schema
`STOCK_V4_REPLAY_20260801_CODEX5`와 격리 batch metadata schema
`STOCK_V4_REPLAY_BATCH_20260801_CODEX5`뿐이다. 운영 `STOCK_SERVICE`는
읽기 기준선 외에 수정하지 않았다.

2027-10-01 PRE_OPEN에서 price-capital plan 2와
market-role-capacity plan 3을 실제 적용했다.

- 8종목 현재가·전일종가·최초가격은 각각의 목표 tick 가격과 같고,
  종목별 `발행주식수 × 현재가`가 목표 시총과 모두 같다.
- 적용 전 시총은 `8,362,173,388,630원`, 목표·적용 후 시총은
  `44,594,000,000,000원`, 이번 적용량은
  `+36,231,826,611,370원`, 적용 후 잔여 부족분은 0원이다.
- 180개 계좌 현금은 `306,004,937,552.00원`에서
  `28,010,711,446,263.60원`으로 바뀌었다. 이번 적용량은
  `+27,704,706,508,711.60원`, 적용 후 잔여 부족분은 0원이다.
- 계좌별 목표 현금, 보유평가액, 평균단가, cohort AUM 불일치는 모두
  0건이며 `SCALED_MARKET_REBASE:2` 현금흐름 162건이 계획과 1:1이다.
- 자동시장 8개 최대주문수량 합계는 `1,086,933주`, LP 기준거래량 합계는
  `3,699,844주`, 기관 4개 포트폴리오 × 8종목 mandate는 32개다.
  auto·LP·기관의 실제 정책과 role plan 3의 불일치는 모두 0건이다.
- 실행 가능한 V3 정책은 0개, 활성 V4 정책은 1개다.

role plan 예약·적용 중 두 개의 fail-close를 실제로 확인하고 source와
target의 의미를 분리했다. role-capacity 계획은 LP가 아직 목표 밴드 밖에
있는 source를 보존한 채 재분배를 준비해야 하므로 계획 예약·적용 시에는
`현재 보유 = 계획 source 보유`, 예약수량 0만 강제한다. 목표 밴드는 실제
재분배 완료와 최종 계약 활성화 때 검사한다. 또한 역할자본 이전 전 계약은
의도적으로 `DRAFT`이므로 capital 준비 경로는 `DRAFT + role plan APPLIED`
조합을 허용한다. 실패한 role plan 3은 새 감사 ID를 만들지 않고 전체 source를
재검증한 뒤 같은 ID로 재예약했다. focused 회귀는 다음 네 경우를 고정한다.

- LP source가 목표 밴드 밖이어도 role-capacity DRAFT와 적용은 가능하다.
- LP live 보유가 계획 source와 다르면 예약·적용이 실패한다.
- `DRAFT` 계약에서도 역할재분배를 위한 role-capacity 적용이 가능하다.
- `FAILED` role plan은 source 재검증 뒤 같은 감사 ID로만 재예약한다.

price-capital과 role-capacity 적용 뒤 현재 원장에서
role-redistribution plan 1을 새로 계산했다. 과거 CODEX4 수치를 재사용하지
않았으며, CODEX5의 DEMO004 LP 보유가 더 크기 때문에 이전 총량도 새로
산출됐다.

| 종목 | LP source 보유 | 허용 밴드 상한 | 실제 이전 목표 | 이전금액 |
| --- | ---: | ---: | ---: | ---: |
| DEMO001 | 6,386,046주 | 6,386,048주 | 0주 | 0원 |
| DEMO002 | 41,837,040주 | 42,142,180주 | 0주 | 0원 |
| DEMO003 | 12,812,364주 | 12,812,365주 | 0주 | 0원 |
| DEMO004 | 94,753,785주 | 947,710주 | 93,806,075주 | 1,880,811,803,750원 |
| DEMO005 | 28,420,676주 | 284,314주 | 28,136,362주 | 2,661,699,845,200원 |
| DEMO006 | 11,842,148주 | 118,464주 | 11,723,684주 | 3,024,710,472,000원 |
| DEMO007 | 3,789,564주 | 37,910주 | 3,751,654주 | 2,832,498,770,000원 |
| DEMO008 | 36,080,613주 | 360,793주 | 35,719,820주 | 2,757,570,104,000원 |
| 합계 | - | - | **173,137,595주** | **13,157,290,994,950원** |

수취자는 활성 자동참여자 150계정과 기관 4계정만 사용한다. 154계정의
기존 현금 `10,420,767,536,040.85원`, 이전주식 매입금액
`13,157,290,994,950원`, 한 장 현금버퍼 `383,210,000,000원`에서 계산한
이론 최소 역할자본 이전은 `3,119,733,458,909.15원`이다. largest-remainder
배분 결과도 같은 금액이고 반올림 초과는 0원이다. allocation 770건의
수량·금액은 종목계획 및 계정예산과 각각 오차 0이다.

계획 1을 2027-10-01로 예약한 뒤 기업행동 장전 단계에서 자본 한 수치만
원자 적용했다.

- LP 8계정 `WITHDRAW`: 8건, 합계 `3,119,733,458,909.15원`
- 수취 154계정 `DEPOSIT`: 154건, 합계 `3,119,733,458,909.15원`
- reason/creator: `MARKET_ROLE_TRANSFER` /
  `SCALED_ROLE_REDISTRIBUTION:1`
- source·recipient 계좌 현금 불일치: 각각 0건
- 시장 총현금: 적용 전후 `28,010,711,446,263.60원`, 변화 0원
- 계획 상태: `ACTIVE / CAPITAL_TRANSFERRED`
- 열린 주문 0건, 전체 예약주식 0주

최종 PRE_OPEN 검증은 계약이 아직 `DRAFT`라 의도대로
`partialContractCount=1`로 닫혔다. 자본 적용은 성공했고 개장만 금지된
상태다. 다음 단일 레버는 plan 1의 173,137,595주를
`MARKET_RECONSTRUCTION` origin의 실제 SELL/BUY 쌍과
`INTERNAL_ORDER_BOOK` 체결로 옮기는 것이다. 종목별 일일 목표거래량을
상한으로 사용하며, 완결 전 거래일은 정상시장 거래량 기준선에서 제외한다.

### 2026-07-31 — LP 장기 소진 폐기, 격리 일괄 실체결과 첫 중립장

LP 초과분을 정상 일일한도만으로 계속 소진하는 방식은 중단했다. 요구한
경제 원장까지 생략하지는 않고, `STOCK_V4_REPLAY_*` 격리 schema와 명시적
이중 승인에서만 실행되는 bulk completion을 추가했다. bulk도 보유수량을
직접 바꾸지 않고 기존 `MARKET_RECONSTRUCTION` BUY/SELL 주문, order link,
양쪽 execution, 현금·보유 원장을 같은 트랜잭션으로 생성한다.

- 2027-10-01~14 일반 경로: `31,389,666주`
- 2027-10-15 격리 bulk 경로: `141,747,929주`
- 전체: `173,137,595주`, BUY/SELL pair `5,530개`, 주문 `11,060건`
- BUY와 SELL 각각 `173,137,595주`, 전 주문 `FILLED`, 취소 0건
- redistribution plan 1:
  `COMPLETED / DISTRIBUTION_COMPLETED / open_slot=NULL`
- 종목별 LP 최종 보유는 목표 band 안이고 열린 주문·예약주식·예약현금은
  모두 0이다.

따라서 느린 일별 경로는 운영 시뮬레이션의 정상 기능으로 남기되, 시장
재구성 자체의 장시간 bootstrap에는 사용하지 않는다. bulk 승인 없이 일반
schema나 정상 거래일에서 같은 우회가 실행될 수 없게 유지한다.

역할 재분배 완료 뒤 계약 활성화에서 세 가지 source/target 의미를 바로잡았다.

- 합법적인 재분배 실체결 뒤 price provider가 `INTERNAL_ORDER_BOOK`으로
  바뀐 것은 정상 상태이므로 provider 문자열 동일성만 활성화 조건에서 제외
- 가격·현금 계획의 source 계좌값 대신 적용 원장·현금흐름·현재 목표합계를
  활성화 evidence로 사용
- 역할자본 이전액을 자동참여자 population AUM에 함께 반영

계약 1은 2027-10-16 04:30에 `ACTIVE`가 됐고 다음 값이 정확히 일치했다.

```text
symbols|issued|tradable|marketCap|targetVolume
8|577289815|402369898|44594000000000|3699844
engine|represented|weight
150|15000|100
```

2027-10-16 V4 policy 2 중립 장의 raw 집계와 close run 508 공식 snapshot은
동일했다.

| 지표 | 실제 | 목표/판정 |
| --- | ---: | ---: |
| 제출 주문 | 1,146건 / 8,887,559주 | 목표 거래량의 240.22% |
| 시장 체결 | 90 pair / 59,174주 | 3,699,844주의 1.599365% |
| 거래대금 | 6,998,365,440원 | 2,563.3억~3,832.1억원 미달 |
| 취소 | 1,056건, 장마감 취소 103건 | EOD 뒤 열린 주문 0 |
| BUY 제출 | 260건 / 322,783주 | - |
| SELL 제출 | 886건 / 8,564,776주 | BUY 수량의 26.53배 |
| 구조 blocker | 0 | 다음 revision 허용 |

목표보다 많은 주문수량을 만들고도 체결이 부족했으므로 수량 배수는 첫
정책 레버가 아니다. 역할 재분배 계획이 수취계정 기존 현금
`10.420767조원`을 주식 매입에 사용하고 한 장 상한 거래대금
`0.383210조원`만 남긴 것이 직접 원인이었다. 그 결과 자동참여자와 기관의
주식비중이 모두 약 98%가 되어 중립 프로필도 강제 매도 상태로 시작했다.

당시 검증 가설은 수취계정의 `target_capital_transfer`를 실제
`target_purchase_amount`와 같게 만들어 기존 현금을 보존하는 것이었다.
하루 현금버퍼는 하한으로 유지했다. focused back/batch 테스트는 예제에서 계획자본
`11,000 → 16,000원`, 수취현금 합계 `6,000원` 보존, population AUM
`13,000원`을 고정하고 통과했다.

이미 완료된 CODEX5 plan 1은 주식 BUY/SELL을 되돌리지 않고 아래
격리·정지·무예약·무미체결 검증형 보정만 적용했다.

```bash
export STOCK_V4_REPLAY_SCALED_MARKET_CONTRACT_VERSION=1
export STOCK_V4_REPLAY_ROLE_REDISTRIBUTION_PLAN_ID=1
bash scripts/reconcile-stock-v4-replay-role-capital-preservation.sh \
  --check-only

export STOCK_V4_REPLAY_ALLOW_ROLE_CAPITAL_PRESERVATION=YES
bash scripts/reconcile-stock-v4-replay-role-capital-preservation.sh
unset STOCK_V4_REPLAY_ALLOW_ROLE_CAPITAL_PRESERVATION
```

- 기존 계획자본: `3,119,733,458,909.15원`
- 전액 매입대금: `13,157,290,994,950.00원`
- 순 추가 자본이전: `10,037,557,536,040.85원`
- 수취계정: 124개 DEPOSIT `10,108,817,581,399.27원`, 30개 WITHDRAW
  `71,260,045,358.42원`
- LP 8개 추가 WITHDRAW와 수취계정 조정을 합친 양쪽 gross:
  `10,108,817,581,399.27원`
- 감사 현금흐름: 162건, reason `MARKET_ROLE_TRANSFER`, 전용 creator
- 시장 총현금: 적용 전후 `28,010,711,446,263.60원`
- 자동참여자 계약 AUM:
  `18,952,324,109,916.11 → 28,055,026,339,245.49원`
- 자동참여자 전체 주식비중: 약 98.0% → `65.718008%`
- 기관 4개 주식비중: `53.085579~54.015188%`, 모두 개별 min/max 안
- 열린 주문·예약주식·ACTIVE intent: 모두 0
- 같은 명령 재실행: 이미 적용됨을 확인하고 NO-OP

이 보정은 수취 현금 보존이라는 구조 수치 하나만 바꿨고 V4 policy 2의
14개 숫자는 그대로 뒀다. 2027-10-17 A/B 결과와 최종 기각 판단은 다음
절에 기록한다.

### 2026-07-31 — 두 번째 중립장 판정과 기관 전용 재분배 전환

2027-10-17 중립 장을 같은 `realSecondsPerSimulationDay=7200`으로
장마감했다. close run 509의 공식 결과는 다음과 같다.

| 지표 | 2027-10-16 | 2027-10-17 | 2차 판정 |
| --- | ---: | ---: | ---: |
| 제출 주문수량 | 8,887,559주 | 9,738,183주 | 1.096배 |
| 시장 BUY 거래량 | 59,174주 | 191,916주 | 3.243배, 목표의 5.187138% |
| 거래대금 | 6,998,365,440원 | 39,521,881,730원 | 5.648배, 목표 band의 10.31~15.42% |
| 체결 | 90 pair | 228 pair / execution row 456건 | 2.533배 |
| 취소 | 1,056건 | 1,620건 | EOD 뒤 열린 주문 0 |

2차의 거래량 잔여 부족은 `3,507,928주`다. 주문·체결은 늘었지만 종목별
달성률은 DEMO001 `68.782738%`, DEMO006 `32.812850%`, DEMO007
`23.154494%`에 몰렸고 나머지 5종목은 `0.782590~5.115372%`였다.
종목별 basis violation, role-capacity mismatch, share mismatch는 모두 0이고
다음 revision은 허용됐지만, 이것만으로 구조가 적합하다는 뜻은 아니다.

현금보존 실험은 최종 구조에서 기각한다. price-capital rebase가 고정한
자동참여자 population AUM은 약 `16.006조원`인데, 완료된 plan 1의 주식을
그대로 둔 채 현금을 추가한 결과 자동참여자 AUM이 `28.055조원`으로
증가했다. 거래량 개선과 별개로 대표인구 자산계약을 훼손했으므로 이
snapshot을 다음 정책 레버의 기준으로 쓰지 않는다.

후속 role-redistribution 계획은 다음 계약으로 바꿨다.

1. 자동참여자 150계정은 population identity와 AUM을 검증하지만 LP 초과
   재고 수취자에서는 제외한다.
2. 기존 기관 4계정만 수취자로 사용하고, 각 기관의 source AUM 비중을
   보존한다.
3. 우선 각 기관의 base 주식배분율을 목표로 자본을 계산한다. LP가 한 장
   상한 거래대금 버퍼를 남기고도 이를 감당하지 못할 때만 기관별
   `base + lambda × (max - base)`의 공통 `lambda`를 푼다.
4. LP 현금은 `LP 시작현금 - 383,210,000,000원`까지만 이전할 수 있고,
   자본이전은 실제 LP `WITHDRAW`와 기관 `DEPOSIT` 원장으로 남긴다.
5. 주식은 직접 UPDATE하지 않는다. 격리 replay 이중 승인 아래 기존
   `MARKET_RECONSTRUCTION` SELL/BUY 주문·양쪽 execution·현금·보유 원장을
   한 트랜잭션으로 만든다.
6. 이번 초과 종목은 DEMO004~008 5개이고 수취자는 4기관이므로 정상적인
   allocation이면 최대 약 20 pair다. 과거 154계정 분산의 5,530 pair를
   재구성 bootstrap에서 반복하지 않는다.

CODEX5 source로 새 알고리즘을 계산한 기대값은 다음과 같다. 이 값은
기존 완료 plan을 덮어쓰지 않으며 fresh replay의 대사 기준이다.

| 항목 | 기대값 |
| --- | ---: |
| LP 초과주식 매입금액 | 13,157,290,994,950원 |
| LP 시작현금 | 16,713,080,706,344.66원 |
| LP 보존버퍼 | 383,210,000,000원 |
| LP 자본이전 가능상한 | 16,329,870,706,344.66원 |
| 기관 source AUM | 967,583,526,895.36원 |
| 기관 최종 AUM | 17,297,454,233,240.02원 |
| 기관 최종 주식평가액 | 13,168,174,701,250원 |
| 기관 최종현금 | 4,129,279,531,990.02원 |
| 공통 lambda | 0.967901853 |
| 기관 합산 최종 주식비중 | 76.1278% |

기관별 최종 주식비중은 약 `69.6790%`, `79.5185%`, `84.1975%`,
`84.0371%`로 각 정책의 max `70%`, `80%`, `85%`, `85%` 이하다. 계획에는
기관 policy version, base/max 주식배분율, 최종 AUM·주식평가액·주식비중을
고정하고 적용 시 live policy가 바뀌면 fail-close한다.

코드와 focused back/batch/H2 회귀는 통과했다. 두 번째 장에서 함께 나온
LP 취소 불일치 1건은 REPEATABLE READ의 오래된 후보 주문을 계획한 뒤
현재 PK 잠금에서 이미 닫힌 주문이 제외된 경합이었다. 불일치 검사는
없애지 않고, 계좌·보유 잠금 뒤 후보 ID를 `PRIMARY` exact `FOR UPDATE`로
현재 읽기해 계획 입력에서 제외하도록 수정했다. 격리 MySQL 8.0.32의 두
세션 probe는 `initial_open=1`, `stale_open=1`, `pk_lock_open=0`을
확인했고 probe table은 제거됐다. Testcontainers `mysqlTest`는 이 장비에
Docker socket이 없어 시작하지 못했으므로 전체 MySQL 부하 A/B 증거는
여전히 남아 있다.

CODEX5에는 readiness 실행을 위해 신규 nullable 열만 호환 적용했으며
주문·체결·현금·보유는 그 호환 적용으로 변경하지 않았다. 다음 단계는
immutable 기준선에서 새 격리 schema를 만들고 canonical DDL로 기관 전용
계획을 생성·적용해 자동참여자 AUM, 기관 비율, LP band, 총현금, 체결 pair
수를 모두 다시 대사하는 것이다. 그 fresh replay가 통과하기 전에는 V4
거래량 정책 숫자를 바꾸지 않는다.

### CODEX6 fresh replay — 4기관·20 pair 실제 이전 완료

`STOCK_V4_REPLAY_20260802_CODEX6`와 전용 batch metadata schema를 새로
만들고 CODEX5의 price-capital 적용 직후 수치계획을 복원했다. 이 복원은
검증 fixture 구성에만 사용했고, 최종 LP→기관 주식 이전은 직접 보유수량
UPDATE가 아니라 실제 주문·체결 원장으로 수행했다. 시작점은 다음과 같다.

- 8종목, 발행주식 `577,289,815주`, 시총 `44,594,000,000,000원`
- 총현금 `28,010,711,446,263.60원`
- 열린 주문·예약주식·ACTIVE intent 모두 0
- 자동참여자 현금 `9,464,067,715,445.49원`
- 자동참여자 주식평가액 `6,542,298,615,850원`
- 자동참여자 AUM `16,006,366,331,295.49원`

복제본에는 과거 CODEX5의 완료 role-redistribution 감사 row가 남아 있어
동일 role-capacity 유니크 키를 점유하고 있었다. 원본 CODEX5는 보존하고
CODEX6에서만 과거 plan 1의 header·children·order link를 제거했다. 최초
계획 3은 정규장 2027-10-18에 예약돼 다음 준비일 2027-10-19의 exact-date
장전 적용 조건과 맞지 않아 fail-close했다. 자본·주식·주문은 변하지 않은
것을 확인한 뒤 CODEX6의 실패계획만 제거하고, 2027-10-19 04:30 PRE_OPEN에서
source state version 504로 계획 4를 다시 생성·예약했다.

계획 4의 확정 계약은 기대값과 정확히 같았다.

| 항목 | 계획 4 |
| --- | ---: |
| 수취계정 | 기관 4개, 자동참여자 0개 |
| 초과주식 | 173,137,595주 |
| 매입금액 | 13,157,290,994,950원 |
| LP 자본출금 | 16,329,870,706,344.66원 |
| LP 장전 현금버퍼 | 383,210,000,000원 |
| allocation | 5종목 × 4기관 = 20건 |

장전 자본이전 뒤 계획은 `ACTIVE / CAPITAL_TRANSFERRED`가 됐고 시장
총현금은 변하지 않았다. bulk completion은 격리 schema·명시적 이중 승인,
수수료·세금 0 조건에서만 실행했다. 실제 결과는 다음과 같다.

- 2027-10-19 06:00:24~06:03:48
- BUY/SELL pair 20개, 주문 40건, execution row 40건
- BUY와 SELL 각각 `173,137,595주 / 13,157,290,994,950원`
- 전 주문 FILLED, 미체결·예약주식·ACTIVE intent 0
- fee/tax 0원
- 계획 4 `COMPLETED / DISTRIBUTION_COMPLETED / open_slot=NULL`
- 32개 기관 보유 snapshot과 실제 보유 불일치 0
- 8개 LP 최종재고·현금 불일치 0
- 종목별 보유합계와 발행주식 불일치 0

완료 뒤 보존식도 독립 SQL로 재확인했다.

| 검증 | 완료값 |
| --- | ---: |
| 시장 총현금 | 28,010,711,446,263.60원 |
| 시장 총주식 | 577,289,815주 |
| 자동참여자 AUM | 16,006,366,331,295.49원 |
| 기관 최종현금 | 4,129,279,531,990.02원 |
| 기관 최종주식 | 13,168,174,701,250원 |
| 기관 최종 AUM | 17,297,454,233,240.02원 |

기관별 실제 주식비중은 `69.6790%`, `79.5185%`, `84.1976%`,
`84.0371%`로 각 max `70%`, `80%`, `85%`, `85%` 아래다. 따라서 느린
154계정 5,530 pair bootstrap을 반복할 필요가 없다는 판단이 실제 원장으로
확정됐다. 다음 단계는 계약 활성화 후 새 구조의 중립 하루를 측정하고,
그 결과에서 주문·체결·분산·용량의 상호 의존 수치를 정책 묶음으로
재구성하는 것이다.

### CODEX6 계약 활성화와 첫 중립 장 기준선

계획 4 완료 뒤 2027-10-20 장전에서 scaled-market contract version 1을
활성화했다. 활성화 gate는 share plan 1, price-capital plan 2,
role-capacity plan 3의 `APPLIED`, 완료 role-redistribution plan 1건과 그
실제 체결·기관·LP 대사, V3 live 0, V4 active 1을 함께 검증했다. 결과는
8종목, 발행주식 `577,289,815주`, 유통주식 `402,369,898주`, 시총
`44,594,000,000,000원`, 실행계정 150명, 대표인구 15,000명,
population weight 100으로 일치했다.

동일한 neutral V4 policy version 2와 `realSecondsPerSimulationDay=7200`을
유지해 2027-10-20 정규장 전체를 실행했다. close run 512와 장마감
calibration snapshot의 권위 결과는 다음과 같다.

| 지표 | 2027-10-20 실제 | 목표·판정 |
| --- | ---: | ---: |
| 시장 BUY 거래량 | 450,128주 | 3,699,844주의 12.166135% |
| 시장 거래대금 | 16,126,072,410원 | 하한 256,330,000,000원의 6.291% |
| 시장 체결 | 48건 | 양 계좌 execution row는 96건 |
| 제출 주문 | 512건 | 제출수량 5,890,555주 |
| 취소 주문 | 463건 | 이 중 장마감 취소 30건 |
| intent | 완료 22건, 만료 20건 | 장마감 active 0건 |
| 기준용량 불일치 | 0건 | 통과 |
| 주식구조 불일치 | 0건 | 통과 |
| 주문계약 위반 | 0건 | 통과 |

제출수량은 일일 거래량 목표의 약 1.59배였지만 실제 체결량은 12.17%에
그쳤다. 따라서 첫 병목은 주문 빈도나 주문수량이 아니라 BUY/SELL 가격이
서로 만나지 않는 체결 적극성이다. 종목별 달성률도 DEMO002 33.8672%,
DEMO001 12.2212%를 제외하면 4.6552% 이하였고 DEMO005는 0.0914%였다.

장마감 readiness는 `nextRevisionAllowed=true`, blocker 0을 반환했다.
완료 basis `closeRunId=512 / businessDate=2027-10-20 / contractVersion=1 /
policyVersion=2`를 고정하고, 다른 13개 숫자는 그대로 둔 채
`directionalUrgencyScale`만 `0.0 -> 0.25`로 바꾼 policy version 3을
2027-10-22 적용으로 예약했다. 시계가 이미 2027-10-21 00:00이어서 당일
적용 금지 규칙을 우회하지 않았으며, 2027-10-21은 policy version 2의
재현성 기준일로 한 번 더 측정한 뒤 version 3 장과 비교한다.

두 번째 neutral 장도 동일 조건으로 완료했다. 장중 17시까지 거래량은
44,771주에 불과했지만 session-close 구간에서 DEMO002 중심으로 늘어
close run 513의 공식 거래량은 `419,838주`, 거래대금은
`12,209,247,110원`이 됐다. 첫 장 대비 거래량은 6.7292% 낮고 거래대금은
24.2888% 낮았다. 두 neutral 장 평균은 `434,983주`, 목표 거래량 달성률
`11.756793%`, 평균 거래대금 `14,167,659,760원`, 거래대금 하한 달성률
`5.527117%`다.

| 지표 | 2027-10-20 neutral | 2027-10-21 neutral |
| --- | ---: | ---: |
| policy version | 2 | 2 |
| 공식 시장 거래량 | 450,128주 | 419,838주 |
| 공식 거래대금 | 16,126,072,410원 | 12,209,247,110원 |
| 시장 체결 | 48건 | 39건 |
| 제출 주문 | 512건 | 483건 |
| 전체 취소 | 463건 | 444건 |
| 장마감 취소 | 30건 | 29건 |
| AUTO 제출/취소 | 192건 / 158건 | 131건 / 100건 |
| 장마감 active intent | 0건 | 0건 |
| 구조·용량·주문계약 blocker | 0건 | 0건 |

두 날 모두 최종 거래량의 대부분이 DEMO002에서 나왔고 각각 411,428주,
388,904주였다. 나머지 종목은 일간 변동이 컸지만 합계는 비슷해, 1일차
450,128주가 단순 우연만은 아니면서도 종목별 안정적 유동성은 아니라는
결론이다. 두 번째 장 로그에는 자동시장 생성 deadlock retry가 1건 있었고
50ms backoff 뒤 성공했지만 최종 MySQL 동시성 승인에는 별도 미해결 증거로
남긴다. policy version 3은 이 neutral 범위보다 실제 거래량·종목별 체결을
늘리는지, 취소와 deadlock을 더 크게 늘리지 않는지를 함께 판정한다.

### CODEX6 policy 3 A/B — 총량 증가, 유동성 편중으로 기각

2027-10-22 장전에서 policy version 3이 단독 활성화됐고 실제 변경 필드는
`directionalUrgencyScale`, 값은 `0.25`였다. 다른 13개 정책 숫자, 구조,
worker, 시간 배율은 neutral 장과 같았다. close run 514의 공식 결과는
다음과 같다.

| 지표 | neutral 2장 평균 | policy 3 | 판정 |
| --- | ---: | ---: | --- |
| 시장 거래량 | 434,983주 | 964,575주 | 2.2175배, 목표의 26.070694% |
| 시장 거래대금 | 14,167,659,760원 | 24,612,586,790원 | 1.7372배, 하한의 9.601914% |
| 시장 체결 | 43.5건 | 30건 | 감소 |
| 제출 주문 | 497.5건 | 493건 | 유사 |
| 전체 취소율 | 91.1558% | 93.9148% | 2.7590%p 악화 |
| 비-DEMO002 거래량 | 34,817주 | 19,973주 | 42.6343% 감소 |
| deadlock retry | 한 장에서 1건 | 0건 | 개선 |
| 구조·용량·주문계약 blocker | 0건 | 0건 | 불변 통과 |

거래량 964,575주 중 DEMO002가 944,602주로 97.9293%였고 DEMO003는
0주였다. DEMO002의 대량 주문은 모두 AUTO 참여자의 V4 policy 3 주문장
체결이었다. 08:04에는 `PASSIVE_LIMIT_TRADER` SELL 364,885주와
`LONG_TERM_HOLDER` BUY 364,885주가 교차했고, 17:38과 17:57에는
`DAY_TRADER` SELL과 `PASSIVE_LIMIT_TRADER`·`LONG_TERM_HOLDER` BUY가
각각 400,426주, 146,759주 체결됐다. 즉 레버가 실제 V4 경로에 적용된 것은
맞지만, 여러 종목의 지속적 유동성을 늘리기보다 DEMO002 대형 주문의 체결
시점을 앞당기고 추가 대형 주문을 교차시킨 결과다.

따라서 policy 3은 목표한 시장 전반의 유동성 개선으로 채택하지 않는다.
완료 basis `closeRunId=514 / businessDate=2027-10-22 /
contractVersion=1 / policyVersion=3`으로 `directionalUrgencyScale`만
`0.25 -> 0.0`으로 되돌린 policy version 4를 2027-10-24 적용 예약했다.
시계가 이미 2027-10-23 00:00이므로 당일 적용 안전장치를 우회하지 않는다.
복귀 전 2027-10-23은 policy 3의 두 번째 관찰일로 사용할 수 있지만, 다른
정책 레버는 policy 4 복귀 적용과 대사가 끝나기 전 예약하지 않는다.

### CODEX6 policy 3 재현 실패와 기관 원장 복구

2027-10-23의 두 번째 policy 3 장은 close run 515로 완료됐다. 공식
calibration snapshot은 다음과 같다.

| 지표 | 2027-10-22 policy 3 | 2027-10-23 policy 3 | 판정 |
| --- | ---: | ---: | --- |
| 시장 거래량 | 964,575주 | 76,341주 | 전일의 7.914%, 급증 재현 실패 |
| 시장 거래대금 | 24,612,586,790원 | 3,748,577,270원 | 목표 하한의 1.462% |
| 시장 체결 | 30건 | 21건 | 감소 |
| 제출 주문 | 493건 | 500건 | 유사 |
| 전체 취소 | 463건 | 479건 | 취소율 95.8% |
| AUTO 제출/취소 | - | 106건 / 90건 | 주문 생성보다 체결이 병목 |
| 장마감 active intent | 0건 | 0건 | 통과 |

10월 23일 종목별 거래량은 DEMO002 57,337주, DEMO005 8,888주,
DEMO008 5,728주, DEMO006 2,870주, DEMO001 951주, DEMO003 474주,
DEMO004 93주, DEMO007 0주였다. 10월 22일의 DEMO002 대량 교차는
안정적인 정책 효과가 아니므로 policy 3 기각 판단을 확정했다. 예약해 둔
policy 4는 2027-10-24 05:30에 단독 ACTIVE가 됐고
`directionalUrgencyScale=0.0`으로 복귀했다.

장마감 뒤 네 기관이 2027-10-20 첫 주문주기부터 모두 `SUSPENDED`였다는
별도 결함을 확인했다. CODEX6 replay에는 2027-02-09의 과거
`stock_order_strategy_origin`이 남아 있었지만 관련 decision-run row는
보존되지 않았다. 2027-10-20에 auto increment가 decision run id
101~104를 재사용하면서 현재 origin과 과거 origin을 날짜 조건 없이 함께
조회해 `Incorrect result size: expected 1, actual 2`가 발생했다. 첫
terminal failure 뒤 각 포트폴리오의 나머지 intent는
`PORTFOLIO_SUSPENDED_AFTER_TERMINAL_FAILURE`로 거절됐다.

따라서 10월 20~23 결과는 자동참여자 V4와 LP 동작의 관찰값으로는 보존하지만
기관까지 포함한 완전 시장 기준선으로 사용하지 않는다. 수정은 다음 두
경계를 유지한다.

1. 기관 intent의 제출 연결은 `simulationTradeDate 00:00 <=
   strategy_origin.created_at < nextTradeDate 00:00`인 현재 거래일 origin만
   찾는다. 재사용된 과거 decision run id가 있어도 현재 주문 하나만 연결한다.
2. `SUSPENDED` 포트폴리오에 관리자가 정상 정책을 다음 개장일로 예약하면
   활성화 transaction이 상태를 `ACTIVE`로 복구하고 `next_decision_at`을
   해당 영업일 개장시각으로 다시 설정한다. 정책 예약만 성공하고 계속
   정지된 채 남는 상태를 허용하지 않는다.

과거 origin 충돌 회귀와 suspended 정책 재활성화 회귀가 모두 통과했다.
직접 DB status UPDATE는 사용하지 않았다. 2027-10-24 00:00 PRE_OPEN에서
관리자 정책 API로 기존 네 정책의 숫자와 32개 mandate를 그대로 예약해
version 5를 만들었고, 첫 기관 주문 주기에서
`activatedCount=4 / failedCount=0`을 확인했다. 네 포트폴리오는 모두
ACTIVE이며 다음 의사결정 시각은 각 주기에 따라 06:30, 07:00, 07:30,
08:00으로 설정됐다.

### 다중 calibration 정책 묶음 허용

후속 요구에 따라 “한 revision에 정확히 한 수치” 제약은 제거했다.
V4 정책 예약 API는 이제 calibration 필드 한 개 이상이 바뀌면 허용하고,
0개 변경은 계속 거부한다. 커널·프로필 구조 필드는 계속 불변이다.
정책 JSON은 모든 변경 필드를 `changedCalibrationFields` 배열로 남기며,
한 필드만 바뀐 과거 consumer를 위해 그 경우에만
`changedCalibrationField`도 함께 쓴다.

이 허용은 완료 장 basis를 생략한다는 뜻이 아니다. 2027-10-24는 policy 4와
복구된 기관 4곳이 함께 실행되는 첫 완전 시장 관찰일이다. 이 장을 공식
마감하고 종목별 체결, AUTO·LP·기관별 제출/취소, 주문 크기 분포, 가격교차,
현금·매도가능수량, deadlock을 함께 대사한 뒤에만 첫 다중 정책 묶음을
예약한다.

### calibration basis의 시장 역할 건전성 게이트

기존 calibration snapshot은 V4 자동참여자 150계정, 종목·참조거래량·주식
구조, 자동참여자 주문 metadata만 검사했다. 그래서 기관 4곳이 모두
`SUSPENDED`였던 2027-10-20~23도 `nextRevisionAllowed=true`가 될 수 있었다.
총 시장 거래량·거래대금은 AUTO만의 결과가 아니므로 이 상태를 정상 정책
근거로 인정하면 안 된다.

장마감 snapshot은 이제 활성 contract가 고정한 role-capacity plan을 기준으로
다음 항목을 함께 검사한다.

- 활성 자동시장 config 수 = 8
- 활성 LIVE LP mandate 수 = 8
- 해당 거래일에 실제 quote cycle을 한 LP daily state 수 = 8
- LP `HALTED`·`ERROR`·risk limit breach = 0
- 활성 LIVE 기관 portfolio 수 = 4
- 활성 기관 symbol mandate 수 = 32
- 해당 거래일 `COMPLETED` decision run이 존재하는 기관 수 = 4
- 기관 `FAILED`·미완료 `CLAIMED` decision run = 0

하나라도 어긋나면 구체적인 blocker code를 남기고
`nextRevisionAllowed=false`로 닫는다. 따라서 역할이 빠진 장은 관찰 로그로는
보존해도 후속 다중 정책 묶음의 권위 basis로 사용할 수 없다. 이 검사는
전체 주문 원장을 다시 훑지 않고 contract의 8개 target symbol과 당일 역할
상태만 읽는 bounded 장마감 쿼리다.

### 복구된 장중 실패도 calibration에서 제외

2027-10-24 장중 AUTO profile generation 한 shard에서 MySQL socket read
timeout이 발생했다. profile은 다시 queue에 들어가 후속 주기에서 실행됐지만,
실패 시각의 주문 기회와 참여자 coverage는 이미 달라졌다. 따라서 “마감까지
회복됨”을 “정상 장”으로 간주하지 않는다.

`stock_auto_participant_v4_runtime_failure`는 실패한 worker transaction이
끝난 뒤 별도 transaction으로 거래일, 시뮬레이션 실패시각, 단계, profile,
최하위 원인 class와 message를 기록한다. market-step 실패, profile-generation
실패, executor submission 거절을 기록하며, 기록 자체가 실패하면 원래 실패를
숨기지 않고 별도 ERROR log를 남긴다. 장마감 calibration은 해당 거래일 row가
한 건이라도 있으면 `V4_RUNTIME_FAILURE_RECORDED` blocker로
`nextRevisionAllowed=false`를 저장한다.

이 변경 이전에 발생한 2027-10-24 실패도 정확한 로그 근거로 격리 replay
DB의 실패 원장에 backfill했다. 최하위 원인은
`java.net.SocketTimeoutException: Read timed out`이고, wall-clock log와
12배 시뮬레이션 clock으로 환산한 실패 분은 `2027-10-24 11:05`다. 실패한
profile은 기존 log에 없으므로 추정하지 않고 NULL로 보존했다.

공식 close run 516은 policy 4, 시장 거래량 486,258주, 거래대금
15,357,672,020원이었다. calibration snapshot은 원장 row를 읽어
`nextRevisionAllowed=false`, blocker를 정확히
`V4_RUNTIME_FAILURE_RECORDED`로 저장했다. 따라서 이 날짜는 기관 복구 동작
확인과 주문분포 관찰에는 쓰되, 첫 다중 정책 묶음의 basis로 사용하지 않는다.
2027-10-25를 같은 policy 4로 다시 실행해 정상 기준선을 확보한다.

### 2027-10-25 장중 보유편중 재검토와 첫 구조 보정 묶음

정책 4를 유지한 2027-10-25 장중 원장을 다시 종목·역할·방향으로 분해하자
주문 확률보다 앞선 구조 결함이 확인됐다. 활성 AUTO 150계정의 기준가격
보유평가액 대부분이 DEMO001~003에 남아 있고, DEMO004~008 보유는 종목별
유통주식의 약 0.04~0.06%뿐이다. 이 때문에 AUTO 주문은 DEMO001·002에서
SELL만, DEMO004~008에서 BUY만 생성됐다. 기관은 반대 재고를 보유하므로
반대 방향을 냈다. 현재 share rebase가 종목 안의 기존 보유비율을 보존한
결과이며 V4 attention이나 주문금액 하나만의 문제가 아니다.

따라서 첫 후속 변경은 calibration 숫자 하나가 아니라 다음 구조 보정 묶음으로
고정한다.

1. AUTO 집단의 기준가격 총 보유평가액과 계좌별 AUM은 보존한다.
2. AUTO의 종목별 목표수량은 `AUTO 기준가격 보유평가액 / 8종목 유통시총`의
   공통 소유율을 각 종목 유통주식에 적용해 계산한다.
3. AUTO가 과다 보유한 DEMO001~003은 기존 보유자 안에서 결정적
   largest-remainder로 축소하고, 그 매도대금을 AUTO가 부족한
   DEMO004~008의 매수예산으로 사용한다. 현금 없는 계정도 먼저 SELL을
   완료한 뒤 BUY하도록 두 실행 phase를 둔다.
4. 기존 기관 4계정은 반대편을 맡는다. 기관별 BUY는 현재 현금 안에서,
   기관별 SELL은 실제 보유수량 안에서 배분하고 완료 후 각 기관의 AUM과
   최대 주식배분율을 다시 대사한다.
5. 직접 보유수량 UPDATE로 끝내지 않는다. `MARKET_RECONSTRUCTION`으로
   연결된 SELL/BUY 주문, 양쪽 execution, 현금, 보유, 평균단가와 별도 불변
   계획·pair 원장을 함께 남긴다. 다만 정상시장 거래량·거래대금과 V4 정책
   basis에는 이 재구성 체결을 포함하지 않는다.

이 묶음의 통과조건은 AUTO 총 AUM 변화 0원, 계좌별 최종현금 음수 0건,
기관별 최대 주식배분율 초과 0건, 종목별 보유합계와 발행주식 차이 0주,
연결 BUY/SELL 체결수량·금액 차이 0, 열린 주문·예약수량·예약현금 0이다.
구조 보정 다음의 깨끗한 중립 하루를 새 basis로 측정하기 전에는 attention,
child notional, urgency 등 V4 수치를 예약하지 않는다.

### 2027-10-25 정상 완료장과 target-flow 실행계약

policy version 4, 복구된 기관 4곳, 역할·주식·자본 재구성이 모두 적용된
2027-10-25를 close run 517로 완료했다. 런타임 실패, 구조 불일치,
주문계약 위반과 calibration blocker는 모두 0이다. 따라서 이 날짜를
흐름 제어 전 마지막 권위 기준선으로 고정한다.

| 지표 | 2027-10-25 실제 | 1/100 목표 | 달성률 |
| --- | ---: | ---: | ---: |
| 시장 BUY 거래량 | 51,545주 | 3,699,844주 | 1.393167% |
| 시장 거래대금 | 2,531,125,100원 | 256,330,000,000~383,210,000,000원 | 0.660~0.988% |
| 시장 체결 | 62건 | 공식 비교값 없음 | - |
| 제출 주문 | 741건 | 직접 목표로 사용하지 않음 | - |
| 취소 주문 | 679건 | 최소화 대상 | 91.633% |
| AUTO 제출/취소 | 91건 / 84건 | 결과 관찰값 | - |

AUTO 제출수량은 `3,840,771주`로 이미 시장 목표 거래량을 넘었지만 실제
AUTO 체결은 `47,938주`뿐이었다. 제출수량 중 `3,505,508주`가 post-only였고
이 중 체결은 `6,597주`였다. DEMO002 AUTO SELL 제출은 `2,999,977주`인데
체결은 `23,672주`였고 DEMO001 SELL도 `618,302주`였다. 반대로
DEMO004·005·008 AUTO BUY 제출은 각각 `120,755주`, `48,978주`,
`35,660주`에 그쳤다. 따라서 부족 원인은 전역 주문배수 하나가 아니라
다음 네 가지다.

1. 종목 목표와 무관한 거대 단일 주문
2. 특정 종목·방향 집중
3. post-only 주문의 실제 상대호가 부족
4. DB의 대표인구 계약이 실제 주문수량에 연결되지 않은 표시 전용 상태

이를 해결하기 위해 정상 주문 경로에 다음 실행계약을 둔다.

- 활성 scaled-market contract의 종목별 `target_daily_volume`과
  `target_reference_price`를 단일 목표로 읽는다.
- 정규장 진행률은 개장·마감 양쪽 거래가 상대적으로 큰 대칭 U-curve로
  계산한다.
- 종목별 BUY-side 실제 체결량·거래대금, 정상 BUY/SELL 미체결수량을 읽어
  현재 pace gap과 남은 일일 용량을 계산한다.
- AUTO 종목선택 후보수와 잔여 코호트 활성화만 pace gap에 연결한다. 주문
  방향과 시장성 가격은 pace gap에서 분리한다.
- AUTO child는 현금·실보유·intent·profile 한도에 더해 종목 목표의
  장 초반 5%를 기본 상한으로 쓴다. 실행계정 150개를 8종목에 균등
  배분하면 종목당 18.75개이므로 약 5.33%가 최초 이론 평균이다. 그러나
  2027-10-26 장중 실제 AUTO 주문은 종목당 5~10건뿐이어서 고정 5%는
  종목별 체결가능량 자체를 25~50%에 가뒀다. 따라서 장 진행률 45% 이후에도
  pace gap이 남을 때만 상한을 선형으로 늘려 장마감 최대 12%까지 허용한다.
  정상 pace에서는 계속 5%이고, 중앙 admission이 종목 잔여 목표를 다시
  자르므로 과거 DEMO002 300만주 단일 주문은 재발하지 않는다.
- `stock_auto_participant_population_contract.population_weight=100`을
  AUTO 표본수량에 실제 적용한다. 주문 건수를 100배 만들지 않고 150개
  엔진계정의 주문을 대표집단 집계수량으로 만든 뒤 위 child 한도로 자른다.
- 집계계정 한 명의 `HOLD`를 대표인구 100명이 모두 같은 판단을 했다고
  복제하지 않는다. 종목별 목표곡선과 실제 체결률 차이에 0.5% deadband와
  10% saturation을 둔 연속 피드백으로 대표집단의 독립적인 잔여수요를
  결정적 확률로 복원한다. 개별 확률은 0.25%에서 1.2%까지, 집계 코호트
  상한은 60%다. 활성화 여부와 별도로 BUY/SELL 방향은 DB에 고정된 종목별
  일일 레짐과 30분 modifier의 가격·자산선호 pressure, 전일 종가 대비
  수익률, 계정별 종목 재고 편차, 호가 depth, AUTO 전체 주문 및 기관·LP
  시장성 주문의 체결·미체결 누적 BUY-SELL을 합쳐 결정한다. 선택 방향에 현금,
  매도가능수량, profile veto 또는 방향 headroom이 없으면 반대편으로
  바꾸지 않고 HOLD한다.
- 위 가격형성 주문의 체결과 미체결 예상 순방향은 종목 목표 거래량의 ±8%를 예약
  안전밴드로 사용한다. 밴드 밖에서는 이를 줄이는 방향만 허용한다. ±4%
  안에서 실제 반대호가가 있을 때만 종목별 실행공격성 레짐과 방향별
  urgency로 최대 25% 확률의 시장성 주문을 허용하고, 이때도 반대호가를
  1~5틱 넘어가지 않고 보이는 가격까지만 사용한다. 나머지 잔여 코호트는
  post-only로 낸다. 반대 depth가 없어도 수동호가는 만들 수 있다.
- population weight는 유지하지만 pace urgency의 최대 6배 수량 증폭은
  `REPRESENTED_COHORT_RESIDUAL_FLOW`에만 적용한다. 자연 profile 주문은
  목표 미달 때문에 수량이나 공격성이 강제로 커지지 않는다.
- 모든 AUTO·LP·기관 주문은 중앙 executor에서 종목 일일 목표를 다시
  검사한다. MARKET_RECONSTRUCTION과 역할이전 체결만 이 정상시장 한도를
  우회하며 장마감 시장 KPI에서도 제외한다.
- admission transaction은 MySQL 기본 `REPEATABLE_READ`를 사용하지 않고
  명시적 `READ_COMMITTED`로 실행한다. 정렬된 종목 target row만 잠그고,
  실제 체결과 BUY/SELL 미체결, AUTO 전체 및 기관·LP 시장성 방향별
  체결·미체결은 하나의
  `UNION ALL` 집계 SQL에서 함께 읽는다.
  따라서 lock 대기 전에 만들어진 오래된 snapshot이나, 체결이 미체결에서
  execution으로 이동하는 순간 두 쿼리가 서로 다른 시점을 읽는 torn read로
  같은 잔여량을 이중 예약하지 않는다. 전역 contract row write lock은 제거해
  서로 다른 종목 admission은 병렬로 진행한다.
  시장 거래량은 BUY·SELL 계좌 원장 한 쌍을 한 번만 집계하므로 BUY와 SELL 미체결을 합산해 이중
  차감하지 않는다. 대신 각 방향에 대해 `실제 체결 + 동일 방향 미체결 <=
  일일 목표`를 독립적으로 보장한다. 따라서 양쪽이 각각 잔여 목표만큼 있어도
  최대 매치량은 잔여 목표를 넘지 않으면서 균형 상대호가는 충분히 유지된다.

일반 LIVE LP 정책에는 `passiveOnly=false`를 명시적으로 예약할 수 있게 한다.
이 모드는 임의 시장가나 자기체결을 생성하지 않는다. 실제 외부 참여자의
반대 지정가와 depth가 있고 종목 pace가 뒤처진 경우에만 그 가격으로
시장성 지정가를 내며 다음을 모두 적용한다.

- 종목 pace gap
- LP 일일 체결·제출 한도
- 단일 주문·외부 depth 참여 한도
- 실제 현금·매도가능수량
- 목표재고와 inventory band
- 중앙 일일 목표 admission

inventory band의 85% 안에서는 재고를 목표값으로 즉시 되돌리는 것보다
실제 큰 외부 불균형을 우선 소화한다. band 끝에 가까워졌을 때만 강제
재고복원 방향을 선택한다. 인수기관 LP는 별도 공급계약이 계속
`passiveOnly=true`를 생성하므로 이 적응형 경로에 들어오지 않는다.
다만 pace catch-up BUY/SELL 후보도 위 ±4% 시장성 headroom을 사용하고 중앙
target-row lock 안에서 다른 AUTO·LP·기관 시장성 주문과 함께 직렬 예약하므로,
이미 우세한 방향을 거래량 목표 명목으로 더 확대하지 않는다. 기관의 pace
urgency 역시 같은 방향 headroom이 있는 경우에만 공격확률 최솟값과 외부
depth 상향에 반영한다.

격리 CODEX6에는 8개 일반 LP의 다음 개장 정책을 policy-version 원장으로
예약했다. 적용일은 `2027-10-27`이고 정책 묶음은 다음과 같다.

| 필드 | 예약값 | 목적 |
| --- | ---: | --- |
| `passiveOnly` | `false` | pace 미달 시 실제 상대호가 체결 |
| `dailyExecutionParticipationRate` | 1.000000 | 실제 상대호가가 있는 경우에만 쓰는 일일 backstop 상한 |
| `dailySubmissionMultiplier` | 2.5000 | 기존 5배 취소 churn 축소 |
| `maxExternalDepthParticipationRate` | 0.250000 | 한 번에 외부 depth 25% 이하 |

2027-10-26은 target-flow 페이싱만 적용하고 population 수량집계와 적응형 LP는
적용하지 않는 대조군으로 실행한다. 2027-10-27은 population weight,
BUY/SELL별 admission, 대표 코호트 잔여수요, 적응형 LP까지 모두 적용한
실험군이다. 두 날짜 모두
장마감 뒤 종목별 거래량·거래대금, origin별 제출·체결·취소, post-only 비중,
미체결량, deadlock·runtime failure를 비교하기 전에는 이 구조를 완료로
판정하지 않는다.

LP 체결 참여율은 목표 배분율이 아니라 상한이다. 10월 26일 09:43 원장에서
AUTO 방향이 BUY 50건, SELL 6건이었으므로 LP 상한 30%를 유지하면 상대방향
AUTO가 없는 종목은 시장 전체도 이론상 목표의 약 30%에서 멈춘다. 적응형
LP는 pace가 정상일 때 시장성 주문을 내지 않고, 부족할 때도 실제 반대호가,
단일 주문 0.75%, 외부 depth 25%, 재고 band, 현금·보유수량, 전역 종목목표를
모두 통과해야 한다. 이 때문에 일일 상한 100%는 강제 목표가 아니라
한쪽으로 쏠린 날에도 30% 하드천장이 시장 전체를 막지 않게 하는 backstop
ceiling이다. 기존 MySQL check의 30% 상한은
`stock_liquidity_provider_adaptive_execution_alter.sql`로 100%로 넓히며,
canonical MySQL·H2·관리자 validation·UI를 같은 계약으로 맞췄다. 임시
MySQL 8.0.32 스키마에서 migration과 NO-OP 재실행 후 check clause가
`daily_execution_participation_rate <= 1.000000`임을 확인하고 스키마를
삭제했다.

H2 회귀는 `READ_COMMITTED` 강제, 같은 종목 직렬화, 다른 종목의 전역 lock
비공유를 고정한다. Testcontainers MySQL 테스트는 로컬 Docker socket이 없어
초기화되지 않았지만, 격리 MySQL 8.0.32 CODEX6에서 동일 종목 경쟁과 실제
10월 29일 전 거래일 부하를 검증했다. 운영 `STOCK_SERVICE`와
`STOCK_BATCH_METADATA`는 사용하지 않았다.

### 2027-10-26~29 target-flow 실측과 최종 동시성 판정

최근 20일 평균은 사용하지 않고, 동일 1/100 계약과 각 거래일의 실제 완료
원장을 비교했다.

| 거래일 | 실제 BUY 거래량 | 목표 달성률 | 거래대금 | 체결 | 제출/취소 | 판정 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 2027-10-26 | 149,652주 | 4.044819% | 13,767,269,820원 | 254건 | 736/482건 | 페이싱만 적용한 대조군, 미달 |
| 2027-10-27 | 3,636,751주 | 98.294712% | 259,511,063,280원 | 1,890건 | 2,537/633건 | 거래량·거래대금 목표 충족 |
| 2027-10-28 | 3,621,022주 | 97.869586% | 260,233,480,500원 | 3,346건 | 4,121/765건 | 마감 직전 DEMO005 BUY 예약 997주 초과로 runner 실패 |
| 2027-10-29 | 3,573,079주 | 96.573774% | 261,723,005,140원 | 3,973건 | 4,822/841건 | 최신 동시성 구조와 EOD 공식 gate 모두 통과 |

10월 28일 실패는 DEMO005 실제 BUY 345,809주와 마감 직전 미체결
19,619주의 합계 365,428주가 목표 364,431주보다 997주 컸던 사건이다.
기존 admission transaction이 target row lock을 기다리기 전에 다른 조회로
`REPEATABLE_READ` snapshot을 만들 수 있었고, lock 획득 뒤에도 오래된
체결·미체결 합계를 본 것이 원인이었다. 기존 calibration은 EOD가 미체결을
취소한 뒤 실행량만 읽어 이 날짜를 `nextRevisionAllowed=true`로 남긴 감사
공백도 있었다. 과거 공식 snapshot은 소급 변경하지 않는다.

10월 29일부터는 다음 두 층이 함께 적용된다.

1. 장중 admission: `READ_COMMITTED`, 정렬된 종목 row lock, 체결·미체결 단일
   집계문으로 동일 방향 예약을 직렬화한다.
2. 장마감 calibration: immutable `stock_close_open_order_snapshot`의 취소 전
   잔량을 일봉 BUY/SELL 체결량에 각각 더한다. 정상 주문이 목표를 넘으면
   `BUY_FLOW_TARGET_RESERVATION_BREACH:<symbol>` 또는
   `SELL_FLOW_TARGET_RESERVATION_BREACH:<symbol>`로 다음 revision을 막는다.
   `MARKET_RECONSTRUCTION`과 역할이전 주문은 장중 KPI와 동일하게 제외한다.

10월 29일은 06:00부터 18:00까지 매 시각과 최종 시점에
`targetBreaches|sideImbalance|invalidReservations=0|0|0`을 유지했다. 장마감
직전 8종목의 BUY/SELL `체결+미체결-목표`는 모두 0 이하였고, EOD close run
521은 다음 결과를 저장했다.

- 종목 snapshot 8/8, 엔진계정 150명, 대표인구 15,000명, population weight 100
- 거래량 3,573,079주, 발행주식 대비 0.61894025%
- 거래대금 261,723,005,140원, 기준시총 대비 0.58690184%로 목표 band 안
- 주문계약·참조거래량·주식구조 불일치 0, runtime failure 0
- EOD 뒤 열린 주문·ACTIVE intent·보유예약·주문예약현금 모두 0
- `nextRevisionAllowed=true`, blocker 없음

2026-08-03 독립 재감사에서는 calibration 행을 그대로 인용하지 않고 원시
원장을 다시 합산했다. `stock_execution`은 BUY·SELL 각각 3,973행,
3,573,079주, 261,723,005,140원으로 일봉 snapshot과 일치했고,
`stock_order`도 제출 4,822건·취소 841건으로 일치했다. close snapshot의
61건은 전부 취소·예약 해제됐고, 8종목 모두 `체결+마감 직전 미체결-목표`
가 0 이하임을 다시 확인했다.

마지막 거래일 배치 로그에는 Hikari/Micrometer가 connection usage 계측 중
기록한 `Timer measurements cannot be negative` WARN stack 1건이 있다.
트랜잭션·잡 실패가 아니라 connection 반환 뒤의 metric 기록 경고이며,
이후 주문 잡과 EOD가 계속 완료되고 `ERROR`, 잡 실패 메시지, V4 runtime
failure는 모두 0이었다. 따라서 시장 불변식 blocker로 보지는 않지만
"무경고 실행"으로 표현하지 않는다. 재감사 중 장중 검증 스크립트의 SELL
상한 식이 SELL 체결량 대신 BUY 체결량을 참조하던 한 줄도 수정했고, 수정된
식으로 `0|0|0`을 재확인했다.

계약 기준 시총은 기준가격 기준 44.594조원이다. 10월 29일 종가 평가 시총은
42.534256969조원으로 계약의 95.38112071%이며, 이는 발행주식수 불일치가
아니라 정상 거래 뒤 가격 변동이다. 발행주식 577,289,815주와 전체 보유합계는
계속 일치한다.

## 13. 최종 완료 조건

아래가 모두 증거로 확인되기 전에는 이 문서를 `COMPLETED`로 바꾸지 않는다.

- 활성 성숙 종목 8개
- 발행주식 577,289,815주
- 시가총액 44.594조원
- 기존 DEMO001~007의 발행·유통주식·가격·시총·목표 거래량이 3.1의
  종목별 값과 정확히 일치하고, 기존 7종목 중간 합계와 DEMO008 몫이
  각각 독립 대사됨
- DEMO004~007 및 DEMO008의 인수계정 유통재고가 실제 BUY/SELL 체결로
  0주가 되고, 각 checkpoint의 고정 공급능력과 장전 재계산값이 일치함
- 종목별·역할별 적용 후 잔여 부족분 0, 미분류 잔여 row 0
- 대표 참여자 15,000명, 실행 계정 150명
- 신규 주문 model version V4
- 27개 V4 프로필과 필요한 인간 행동 모듈의 명시적 조합
- 최근 완료일 observed volume과 외부 target volume 분리
- 일일 거래량 약 3,699,844주
- 일일 거래대금 2563.3억~3832.1억원
- 거래량/발행주식 약 0.6409%
- 거래대금/시총 0.5748~0.8593%
- 장마감 stale intent 0
- 종목별 보유합계와 발행주식 완전 대사
- 백엔드·배치 전체 테스트
- 프론트 contract/lint/build
- canonical MySQL migration과 NO-OP 재실행
- 동일 데이터 MySQL 동시성 A/B
- 2027-02-09 기준선에서 시작한 재구성 이후 최신 clean full-day replay 결과

## 14. 2026-08-03 운영 STOCK_SERVICE 적용 기록

격리 `CODEX6` 재현 결과를 운영 완료로 간주하지 않고, 실제 운영
`STOCK_SERVICE` MySQL 8.0.32에 V4 스키마와 준비 상태를 적용했다. 적용 전
stock 백엔드·배치·프론트 프로세스를 모두 종료했고, 운영 시뮬레이션 시각은
2027-02-11 05:18:48 PRE_OPEN, 최근 완료 close run은 260
(2027-02-10), 열린 주문은 0건이었다.

2,936,001행 `stock_order`의 V4 model과 `MARKET_RECONSTRUCTION` origin CHECK를
enforced 제약으로 바꾸는 첫 COPY 시도는 두 제약을 따로 복사하지 않도록
5.91%에서 중단했다. 두 CHECK를 하나의 COPY로 합친 변경을 다시 실행해
완료했고, 다음 값이 적용 전과 같음을 확인했다.

- 주문 2,936,001건, 주문수량 47,325,208,059주
- 체결수량 11,704,100,674주, 주문 예약현금 0원
- `stock_order`·`stock_execution` 인덱스 105개와 SHA-256
  `cfc92d74a9c80f243a003cd1a09957f6954cdd0dbb0400a6156038c834bdad83`
- 두 CHECK 모두 `ENFORCED=YES`

그 뒤 V4·축소시장 관련 canonical DDL 15개와 계약 seed를 같은 순서로 두 번
적용했다. 두 번째 실행은 NO-OP 또는 기존 테이블 확인으로 끝났고 오류는
없었다. 별도 `STOCK_V4_VERIFY_20260803_OPERATING` 스키마에서도 실제 레거시
V3 CHECK fixture에서 동일 목록을 두 번 실행해 숫자 계약과 인덱스 지문을
검증한 뒤 임시 스키마를 삭제했다.

운영 변경은 직접 경제 row를 UPDATE하지 않고 관리자 API와 PRE_OPEN 배치만
사용했다.

1. 2027-02-11 적용 V4 중립 policy revision 2를 예약했다.
2. DEMO008을 준비 발행주식 3,807,143주, 유통주식 1,903,571주, 기준가격
   12,530원으로 생성했다.
3. DEMO008 인수계약과 LP mandate를 생성했다. 준비 직후 보유는 인수기관
   1,894,054주, LP 9,517주, 시스템 보관 1,903,572주로 발행주식과 정확히
   일치한다. LP 기준거래량은 계약 목표와 같은 462,480주다.
4. 정지된 시계를 2027-02-11 05:30:00 PRE_OPEN으로 안전 이동하고, 거래 주문
   생성기와 시뮬레이션 시계 scheduler는 끈 채 준비 배치만 실행했다.
5. 최초 보수 설정의 `profile-queue=none` 때문에 attempt 8·9가 데이터 변경
   없이 `Scheduled job is disabled`로 유예됐다. V4 계약대로 in-memory
   profile queue와 reconcile만 켜 재실행했고 attempt 10·11이 완료됐다.

최종 운영 준비 상태는 다음과 같다.

| 항목 | 운영 결과 |
| --- | ---: |
| 시뮬레이션 시각 | 2027-02-11 05:30:00 PRE_OPEN, 정지 |
| EOD cycle 446 | READY_TO_OPEN / PENDING |
| readiness | 12/12 PASSED, failure 0 |
| V4 정책 | revision 2 ACTIVE |
| 일일 행동상태 | 150계정, OFFLINE 31 / 활동 119 |
| 실제 종목 | 8개, 모두 CLOSED·PREPARING fence |
| 실제 발행/유통주식 | 30,457,143주 / 21,228,571주 |
| 실제 현 시가총액 | 381,661,001,790원 |
| 열린 주문·예약현금·예약주식 | 0건 / 0원 / 0주 |
| DEMO008 lifecycle | STRESS, LP ACTIVE |
| 목표 계약 | 577,289,815주, 44.594조원, 3,699,844주/일 |

이는 전체 가격·주식수 rebase 완료 상태가 아니다. 공식 rebase preview는 현재
구조와 보유합계, 휴장, 종목 존재 조건을 모두 통과했지만 다음 실제 원장 조건
때문에 `shareRebaseReady=false`를 반환했다.

- 과거 ACTIVE intent 16건
- DEMO004~008 인수기관 잔량 합계 9,182,425주
- 계약 lifecycle은 MATURE 3종목, STRESS 5종목

따라서 share, price/capital, role-capacity plan을 생성·예약하지 않았다. 이
조건은 장기간 실제 매수·매도 분배와 정상 장마감으로 해소해야 하며, 직접
보유량 UPDATE나 가짜 자기체결로 우회하지 않는다. 격리 CODEX6의
2027-10-29 577,289,815주·42.534조원·3,573,079주 결과는 구현과 부하 검증
증거일 뿐 현재 운영 원장 수치가 아니다.

운영 증거는
`artifacts/stock-v4-production-deploy/20260803T094200-STOCK_SERVICE-pre-v4/`의
마이그레이션 로그, API 응답, `migration-postflight.tsv`,
`transition-stage-postflight.tsv`, SHA-256 파일에 남겼다. 적용 뒤 stock
백엔드·배치·프론트 포트는 모두 종료했다.

## 15. 2026-08-04 운영 인수재고 분배와 후속 작업 경계

2026-08-03의 운영 준비 상태에서 다시 시작해 `STOCK_SERVICE`와
`STOCK_BATCH_METADATA`에 실제 주문·체결·장마감 경로를 적용했다. 사용자가
백업 생성을 생략하도록 명시했으므로 별도 운영 백업은 만들지 않았다.
경제 row는 SQL로 직접 바꾸지 않았고 관리자 API, 주문장 체결, EOD 및
PRE_OPEN 배치만 사용했다. 시스템 인수계정의 로그인 식별자 정리는 모든
주문·intent·예약이 0이고 시계가 정지한 상태에서 역할 메타데이터만
제한적으로 정정했다.

배치 메타데이터 canonical DDL은 운영 `STOCK_BATCH_METADATA`에 적용한 뒤
두 번째 적용도 통과했다. Spring Batch 6 테이블은 10개이고 retention
인덱스도 확인했다. 장마감 포지션 상태 재구축이 존재하지 않는
`idx_stock_execution_source_account_symbol_time`을 강제해 30초 timeout이
발생하던 경로는 실제 존재하는 account/time 선두 인덱스로 수정했다.

인수재고는 5%, 10%, 25%, 50%, 75%, 100% 누적 checkpoint마다 고정된 일일
한도와 단일 주문 한도를 사용해 실제 LP BUY와 인수계정 SELL로 분배했다.
완료된 결과는 다음과 같다.

| 종목 | 계약 유통수량 | 운영 결과 | 성숙 효력일 | 감사 변경 |
| --- | ---: | --- | --- | ---: |
| DEMO004 | 5,000,000주 | 인수잔고 0, 계약 COMPLETED | 2027-03-30 | 1 |
| DEMO005 | 1,500,000주 | 인수잔고 0, 계약 COMPLETED | 2027-05-15 | 2 |
| DEMO006 | 625,000주 | 인수잔고 0, 계약 COMPLETED | 2027-06-30 | 3 |

DEMO005와 DEMO007 집행 중 MySQL CLI의 일시적 SSL handshake 실패가 각각
한 번 발생했다. 두 경우 모두 먼저 단일 원장 snapshot으로 실제 체결,
계획 누적, 열린 주문, 주문 예약현금, 보유 예약수량을 재감사했다. 같은
계획을 재개했을 때 이미 소진한 당일 한도는 추가 체결 0으로 인식됐고 다음
장에서 정확한 잔량만 체결돼 중복이나 초과가 없었다. 후속 운영 스크립트의
MySQL CLI 옵션은 배치 실행기와 같은 `--ssl-mode=DISABLED`로 통일했다.

사용자가 나머지 100% 인수분배를 직접 이어서 처리하기로 해 DEMO007은
안전한 거래일 경계에서 중단했다. 현재 handoff 원장은 다음과 같다.

- 시뮬레이션 시각: 2027-07-10 06:00:00 REGULAR, 정지
- DEMO007 계획 19: 8,999/8,999주 COMPLETED
- DEMO007 계획 20: 10,000/10,000주 COMPLETED
- DEMO007 계획 21: 19,436/30,000주 ACTIVE, 잔여 10,564주
- DEMO007 인수계정 잔고: 160,564주
- 열린 주문, 주문 예약현금, 보유 예약수량, ACTIVE intent: 모두 0
- 임시 배치 포트 20491, 20492: 종료

계획 21은 `run-stock-v4-liquidity-distribution-to-completion.sh`에 운영
환경 승인과 plan id 21을 지정하면 같은 원장에서 재개된다. 계획 21 완료
후 `run-stock-v4-operating-underwriter-lifecycle.sh`를 다시 실행하면 이미
충족된 5%, 10%, 25%를 건너뛰고 50%부터 이어진다. DEMO008도 같은 수명주기
게이트를 사용하되 사전에 공식 LP 자금증액 또는 충분한 ACTIVE LP 자금계정을
확정해야 한다. 현금잔액을 SQL로 직접 늘려서는 안 된다.

사용자 handoff 시점에는 8종목 중 6종목만 MATURE이고 DEMO007·DEMO008은
STRESS다. 따라서 share rebase의 필수조건은 아직 충족되지 않는다. 실제
운영 발행주식은 30,457,143주, 현재가 평가 시총은 424,153,501,790원이고
1/100 계약은 계속 DRAFT다. 목표 발행주식 577,289,815주, 기준시총
44.594조원으로의 share 및 price/capital rebase, 역할 재배분, 계약 활성화는
두 종목의 인수잔고 0과 MATURE 승격 전에는 실행하지 않는다.

## 16. 2026-08-04 운영 1/100 시장 전환 완료 기록

15절의 정지 원장에서 계획 21을 재개해 인수재고, 세 rebase 단계, 역할재고
재분배, 계약 활성화와 첫 정상 완료장을 운영 `STOCK_SERVICE`에서 끝냈다.
사용자가 명시적으로 운영 백업 생성을 생략하도록 했으므로 별도 백업은
만들지 않았다. 보유수량·현금·가격을 임의 SQL로 변경하지 않았고 관리자 API,
실제 주문장 BUY/SELL 체결, EOD 및 PRE_OPEN 배치만 사용했다.

### DEMO007·DEMO008 인수 수명주기 완료

DEMO007은 안전한 계획 21 원장 `19,436 / 30,000주`에서 재개했다. 잔여
10,564주와 계획 22~24를 실제 LP BUY·인수계정 SELL로 완료해 총 200,000주를
분배했다. 인수계정 잔고는 0주, 계약 7은 `COMPLETED`가 됐고 2027-08-15에
`MATURE`로 승격됐다.

DEMO008은 계획 25~30의 85,662주, 95,179주, 285,535주, 475,893주,
475,893주, 475,892주를 같은 경로로 완료했다. 필요한 LP 자금은 직접 현금
UPDATE가 아니라 공식 현금조정 API로 3,709,033,711원, 6,783,772,248원,
7,078,807,214원을 정확히 증액하고 각 현금흐름 감사행을 대사했다. 인수계정
잔고는 0주, 계약 8은 2027-09-29 `COMPLETED`, 종목은 2027-09-30
`MATURE`가 됐다. 이 시점에 8종목이 모두 `MATURE`였다.

### rebase와 역할용량 적용

2027-10-01 PRE_OPEN에서 다음 계획을 순서대로 적용했다.

| 계획 | 단계 | 적용 결과 |
| --- | --- | --- |
| 1 | `SHARE_STRUCTURE` | 발행 577,289,815주, 유통 402,369,898주, 8종목 |
| 2 | `PRICE_CAPITAL` | 기준 시총 44.594조원, 종목별 기준가격, 계정자본 |
| 3 | `MARKET_ROLE_CAPACITY` | 자동시장 8개, LP 8개, 기관 포트폴리오 4개·mandate 32개 |

계획 3의 첫 적용에서는 계획 생성 서비스와 적용 서비스의 자동주문 상한식이
달랐던 결함을 운영 fail-close가 발견했다. 생성식은
`min(유통주식수, ceil(목표 일거래량 * 12%))`였지만 적용 검증은 과거
`source max order * 목표주식수 / source 주식수`를 사용했다. 적용 서비스와
계약 활성화 게이트를 생성식과 동일하게 고쳤고, 종목별 합계 443,985주를
검증한 뒤 같은 감사 plan 3을 공식 재예약해 적용했다. 실패 plan을 새 plan으로
덮거나 경제 원장을 직접 수정하지 않았다.

운영 실행기는 다음 fail-close 계약을 추가했다.

- `operating` 대상은 정확히 `STOCK_SERVICE`와 `STOCK_BATCH_METADATA`만 허용
- share rebase, 역할재분배, 계약 활성화, 정상 장마다 별도 이중 승인 필요
- 운영 역할재분배의 bulk completion 금지
- MySQL CLI는 배치 datasource와 같이 SSL을 끈 명시적 연결 사용
- 각 체결일 종료 시 열린 주문·예약수량·예약현금 0 확인

### 역할재고 실제 체결 재분배

역할재분배 plan 1은 2027-10-01 활성화해 2027-12-17 완료했다.

| 항목 | 운영 결과 |
| --- | ---: |
| 목표·실제 이전수량 | 173,135,946주 / 173,135,946주 |
| 목표 이전금액 | 13,157,253,411,450원 |
| 계획 자본이전 | 16,299,611,929,536.63원 |
| 자본 반올림 여유 | 3,715,310,012,532.33원 |
| 통제 거래일 | 78일 |
| 실제 주문쌍 | 3,483쌍 |
| 수령기관·종목 보유행 | 4기관 × 8종목 = 32행 |

매일 역할재분배 SELL과 기관 BUY를 주문장에 제출하고 실제
`INTERNAL_ORDER_BOOK` 체결을 확인한 뒤 EOD를 실행했다. 마지막 날 용량은
일반 일일 상한 2,242,119주가 아니라 정확한 잔여 492,783주로 줄어 초과 없이
끝났다. 완료 후 recipient 보유행, LP 최종재고·현금, 기관 현금·AUM,
BUY·SELL 실행량, 종목별 보유합계와 발행주식 불일치는 모두 0이었다.

### 계약 활성화와 첫 정상 완료장

역할재분배 완료 뒤 2027-12-18 04:30 PRE_OPEN에서 계약 1을 share plan 1,
price/capital plan 2, role-capacity plan 3에 연결해 예약하고 활성화했다.
활성화 게이트의 최종 계약은 다음과 같다.

| 항목 | 활성 계약 |
| --- | ---: |
| 종목 | 8개, 모두 `MATURE` |
| 발행주식 | 577,289,815주 |
| 유통주식 | 402,369,898주 |
| 기준 시총 | 44,594,000,000,000원 |
| 목표 일거래량 | 3,699,844주 |
| 목표 거래대금 | 256,330,000,000~383,210,000,000원 |
| 실행·대표인구 | 150명 / 15,000명, weight 100 |
| 정책 | live V3 0, ACTIVE V4 1 |

2027-12-18 06:00~18:01 첫 정상 장은 역할재분배·인수·기업행위를 끄고 V4
참여자, LP, 기관, 주문·체결·만료만 켜 실행했다. 매 시뮬레이션 시간과 종가의
`targetBreaches|sideImbalance|invalidReservations`는 전부 `0|0|0`이었다.
EOD close run 571의 공식 calibration과 원시 원장은 다음처럼 일치한다.

| 지표 | 2027-12-18 완료장 |
| --- | ---: |
| 거래량 | 2,896,302주 / 목표 3,699,844주, 78.281733% |
| 거래대금 | 233,793,388,150원, 목표 band `BELOW` |
| 공식 시장 체결 | 2,731쌍 |
| 제출·취소 | 3,855건 / 1,111건 |
| 마감 취소 | 41건 |
| 종목·참여자 snapshot | 8/8종목, 150/150계정 |
| 주문계약·참조용량·주식구조 불일치 | 0 / 0 / 0 |
| calibration | `nextRevisionAllowed=true`, blocker 없음 |

정확한 목표 100%는 강제하지 않는다는 사용자 지시에 따라 78.28% 거래량과
거래대금 하한 미달을 숨기거나 인위 체결로 보충하지 않았다. 구조·원장
불변식은 모두 통과했으므로 계약은 활성 상태를 유지하며, 다음 정책 revision은
이 실제 미달값을 기준으로 별도 보정할 수 있다.

12월 18일 종가 평가 시총은 46,909,968,106,100원으로 기준 시총의 약
105.19%다. 발행주식 불일치가 아니라 정상 장의 가격 변동이며 발행주식 합계와
전체 보유합계는 577,289,815주로 정확히 같다. EOD 뒤 열린 주문, 주문
예약현금, 보유 예약수량, ACTIVE intent는 모두 0이고 시계는 2027-12-19
06:00 REGULAR에 정지했다.

V4 프로필 설정과 활성 참여자 유형은 27개다. 2027-12-19 준비 장에서
`LIQUIDITY_AVOIDANT` 4계정은 `next_run_at`이 없어 당일 runnable queue는
26개 유형이었으며, 이를 프로필 삭제나 V3 잔존으로 해석하지 않는다.

최종 검증은 stock-back·stock-batch 전체 테스트, stock-front lint와
production build, 운영 스키마 readiness, 편집한 셸 스크립트 구문검사,
초기 범위 계약 검증, 저장소별 `git diff --check`를 포함한다.

## 2027-12-18~22 상승 편향 후속 보정

2026-08-05 코드 감사 시 2027-12-18~21의 32개 종목·거래일 중 30개가
상승했고, 2027-12-22 장중에도 8종목이 모두 상승했다. 저장된 종목별 일일
레짐은 같은 기간 양수·음수가 섞여 있었지만 기존 대표 코호트 경로는 방향
추첨에서 레짐을 쓰지 않았다. SELL 보유가 없으면 BUY로 대체했고, pace 미달
주문은 모두 반대호가를 1~5틱 넘어서는 시장성 지정가였으므로 목표 보강이
가격 상승 압력으로 직접 변환됐다.

2027-12-22 17:59 운영 원장을 새 집계 SQL로 읽은 가격형성 순수량은 8종목
모두 BUY 우위였다. 여기에는 AUTO 전체 주문과 기관·LP의 non-post-only
주문을 포함한다. 종목 목표 대비 순 BUY 비율은 DEMO001~008 순서로
`6.63%, 2.43%, 10.58%, 4.98%, 9.51%, 1.39%, 11.80%, 7.49%`였다.
새 ±8% band는 DEMO003·005·007의 추가 BUY 잔여 코호트를 즉시 막고 SELL
교정만 허용한다. ±4% 시장성 band는 DEMO002·006 이외의 같은 방향 목표
보강을 막는다. 2027-12-18~21 완료장의 15시 일일 레짐, 17:30 modifier,
종가 수익률, 가격형성 순수량을 새 방향식에 대입한 읽기 전용 사후 계산에서는
호가 depth와 계정별 재고 편차를 중립으로 둘 때 일별 평균 BUY 확률이
`0.338, 0.307, 0.236, 0.214`였고 SELL 우위 종목은 각각 `6, 6, 8, 8개`였다.
12월 22일 17:30 레짐과 17:59 가격·원장은 평균 `0.338`, 8종목 모두 SELL
우위였다. 이는 실제 재실행 결과가 아니라 목표 수량을 낮추지 않고 기존 연속
상승과 순 BUY 누적에 음의 피드백을 주는 방향식의 사후 투영값이다.

후속 구현은 다음을 보장한다.

- 방향 추첨은 종목·거래일·정책·행동 이벤트 seed로 재현 가능하다.
- 저장된 일일 레짐과 현재 30분 modifier의 가격·자산선호 pressure가 BUY
  확률의 중심값이다.
- 매수호가가 상대적으로 두꺼우면 잔여 코호트는 SELL, 매도호가가 두꺼우면
  BUY 쪽으로 작게 기울어 호가 불균형을 증폭하지 않는다. 계정의 종목
  비중도 목표보다 높으면 SELL, 낮으면 BUY 방향으로 보정한다.
- +5% 수익률과 +8% 가격형성 순 BUY가 동시에 있으면 중립 레짐의 BUY 확률은
  하한 15%까지 내려가고, 반대 상태에서는 대칭적으로 상한 85%까지 올라간다.
- 방향 선택 실패는 HOLD이며 BUY/SELL 대체가 없다.
- 대표 코호트는 기본 post-only이고 균형구간에서만 최대 25%가 보이는
  반대호가까지 체결한다.
- 중앙 admission은 같은 `READ_COMMITTED` target-row lock 안에서 주문마다
  snapshot을 갱신해, 한 batch의 여러 AUTO 자식 주문과 여러 LP catch-up도
  각각 ±8%·±4% band를 함께 넘지 못한다. 기관 시장성 주문도 이후 방향
  feedback에 즉시 포함된다.
- 같은 종목·프로필의 참여자 청크 사이에는 실제 저장·예약까지 승인된 방향별
  수량을 다음 청크 snapshot에 전달한다. 따라서 DB를 청크마다 재조회하지
  않으면서 첫 청크의 흐름을 무시한 반복 방향 추첨을 막는다.
- 실제 시장 거래량은 계속 `execution_quantity`로 집계하며 AUTO SELL 체결을
  추가로 읽어도 거래량을 이중 계산하지 않는다.

H2 전체 batch 테스트는 통과했다. 운영 MySQL의 같은 집계 SQL은
`idx_stock_execution_source_symbol_time`을 사용했고 해당 거래일 예상 범위는
4,160행이었다. Docker daemon이 없어 Testcontainers MySQL 동시성 3개는
초기화 전에 중단됐다. 후속 코드는 2026-08-06 운영 재기동 때 batch
`b1e9e1a`에 포함해 반영했다. 첫 완료장 2028-01-02는 8종목이 모두 상승했지만
평균 등락률은 +0.7397%, 범위는 +0.1541%~+2.2318%였다. 이전의 일평균
+4.96%~+8.16% 상승보다 강도는 낮아졌으나 한 거래일만으로 방향 편향 해소를
확정하지 않고 후속 완료장을 계속 관측한다.

## 2027-12-31 기관 거래 참여 계약 보정

2026-08-06 운영 DB를 읽기 전용으로 다시 대사한 최신 완료장
2027-12-31의 시장 BUY 한쪽 거래량은 1,222,547주였다. 순수
`INSTITUTIONAL_INVESTOR` 계정 체결은 BUY 84,600주, SELL 33,213주다.
따라서 BUY·SELL 비율은 각각 6.9200%·2.7167%, gross 참여율은 9.6367%,
양쪽 전체 계정 체결을 분모로 한 기관 구성 비중은 4.8183%다.

8개 종목 모두 활성 4개 기관의 참여율 합계는 다음처럼 동일했다.

| 분모 계약 | 합계 | 용도 |
| --- | ---: | --- |
| `sum(max(daily, build))` | 45% | 일일 위험예산과 build 용량 상한 |
| 현재 rebalance 프로그램의 `sum(daily)` | 26% | 실제 프로그램 POV 배분 |

기존 코드는 두 용도 모두 45%를 사용해 비build 기관 프로그램도
`26% × 20% ÷ 45% = 11.556%`로 축소했다. 보정 뒤에도 일일 위험예산은
45% 용량분모를 유지하지만, 현재 실행 프로그램은 build/rebalance 상태에 따라
각각 build/daily 참여율을 합산한다. 활성 scaled-market role plan의 기관
gross 상한을 DB에서 읽어 현재 26%를 정확히 20% 계약 안에 배분한다.

역할 계약은 다음 세 값을 별도 보존한다.

- 기관 BUY+SELL gross 목표: 시장 BUY 한쪽 거래량의 20%
- 기관 BUY 최소: 시장 BUY 한쪽 거래량의 5%
- 기관 SELL 최소: 시장 BUY 한쪽 거래량의 5%

gross 목표의 계정측 구성비 환산 목표는 10%다. gross 목표 미달은 관측값으로
남기고 인위 체결 사유로 쓰지 않는다. BUY·SELL 최소 중 하나가 미달하면 다음
calibration revision만 차단한다. 페이싱은 이미 기관 전략이 만든 정상 intent의
방향을 바꾸거나 반대 주문을 만들지 않는다. 종목 방향 headroom과 실제
반대호가가 있고 해당 역할의 gross/방향별 참여가 부족할 때만 기존 주문의
시장성 확률과 보이는 반대호가 깊이 안 수량을 제한적으로 높인다.

장마감 snapshot에는 기관 BUY·SELL 수량, 방향별 비율, gross 비율,
계정측 구성 비중, 목표 달성률과 세 계약 판정을 고정한다. migration 이전
과거 snapshot은 새 수치 0을 실제 미달로 오인하지 않도록
`institution_participation_observed=false`이고, 새 EOD 집계만 `true`다.

운영 원장의 새 전역 기관 집계 SQL을 `EXPLAIN`한 결과 체결 범위 예상 1,350행,
열린 주문 예상 2행이며 기존 체결 시간·주문 상태·target PK 인덱스를 사용해
hot ledger 인덱스는 추가하지 않았다. back 전체 835개 테스트, batch 전체
테스트, front lint와 production build는 통과했다. Testcontainers MySQL
migration 테스트는 로컬에 `docker` 실행 파일이 없어 초기화 전에 중단됐다.

### 2026-08-06 운영 적용과 첫 완료장

운영 적용은 batch 정지, 사전 미체결·예약 0 대사, ALTER 적용, 스키마와 CHECK
제약 검증, back/batch 재기동 순으로 수행했다. 명시된 운영 방침에 따라 별도
백업은 만들지 않았다. MySQL 8.0.32 `STOCK_SERVICE`에
`stock_institution_participation_contract_alter.sql`을 적용했고 역할 계획의
신규 3개 컬럼, calibration snapshot의 신규 14개 컬럼과 두 테이블 CHECK
제약이 모두 활성화됐다. 과거 snapshot 15행은
`institution_participation_observed=false`로 유지했다.

운영 재기동 빌드는 back `7879fc0`, batch `b1e9e1a`다. SELL 실행 프로그램이
build 분모를 재사용하는 문제를 재기동 전에 발견해, SELL은 일일 참여율 분모를
사용하도록 수정하고 회귀 테스트를 추가했다. 운영 원장의 8종목 모두 용량
분모 45%, 현재 실행 분모 26%로 분류됨을 확인했다.

강제 체결이나 시계 가속 없이 완료한 2028-01-02 close run 586의 결과는
다음과 같다.

| 지표 | 운영 완료장 | 계약·판정 |
| --- | ---: | --- |
| 시장 거래량 | 1,261,989주 | 목표 3,699,844주의 34.1092% |
| 시장 거래대금 | 1,574.13억 원 | 하한 2,563.3억 원 미달 |
| 시장 체결 | 592건 | BUY 한쪽 체결 건수 |
| 기관 BUY | 172,823주, 13.6945% | 5% 최소 충족 |
| 기관 SELL | 56,389주, 4.4683% | 5% 최소 미달 |
| 기관 gross | 229,212주, 18.1628% | 20% 목표의 90.8138% |
| 기관 계정측 구성 비중 | 9.0814% | `(기관 BUY+SELL)/(시장 BUY+SELL)` |

calibration snapshot과 원시 체결을 독립 합산한 결과는 수량, 거래대금,
체결 건수와 기관 비율까지 일치했다. `institution_participation_observed=true`,
BUY 최소 충족, SELL 최소 미달로 기록됐고 blocker는
`INSTITUTION_SELL_PARTICIPATION_BELOW_MINIMUM` 하나다. gross 목표와 전체
거래량·거래대금 미달은 실제 전략을 뒤집거나 가짜 체결을 만드는 명령으로
사용하지 않으므로 별도 관측값으로 남았다.

EOD 뒤 미체결 주문, 주문 잔량, 현금·보유 예약, ACTIVE 자동 intent,
PENDING·SUBMITTED 기관 intent는 모두 0이다. 종목별 BUY·SELL 체결수량 차이,
발행주식과 전체 계좌 보유수량 차이, 음수·초과 예약, 기관 프로그램 수량
불일치도 모두 0이다. 8종목 발행주식 합계는 577,289,815주, 유통주식 합계는
402,369,898주로 계약과 일치한다. 재기동 이후 Spring Batch 실행 7건은 모두
`COMPLETED`였고 back·batch의 DB, Redis, liveness, readiness는 모두 `UP`이다.
