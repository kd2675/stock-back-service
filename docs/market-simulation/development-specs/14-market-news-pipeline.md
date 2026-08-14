# Market News Pipeline Development Spec

이 문서는 시장 사실을 공개 뉴스와 자동참여자 인지 신호로 연결하는 경계와 불변식을 정의한다.

## 처리 경로

```text
stock_market_fact
  -> stock_news_publication
  -> stock_news_symbol_signal
  -> stock_auto_participant_news_perception
  -> 기존 V5 프로필 판단
  -> 기존 주문·체결 엔진
```

자동 발생 경로는 앞단에 다음 상태를 둔다.

```text
종목별 daily regime의 news_activity_pressure
  -> stock_market_news_storyline_state의 저장된 다음 후보시각
  -> SHOCK_DECAY | ISOLATED_EVENT | CASCADE | GRADUAL_BUILD
  -> stock_market_fact
```

- 뉴스 모듈은 `stock_price`, `stock_order`, `stock_execution`을 직접 쓰지 않는다.
- 가격·거래량·거래대금은 기존 주문장 체결 결과로만 형성한다.
- 활성 자동 계좌 수는 같은 수의 실제 참여자다. 계좌·인지·압력을 대표인구 배율로 환산하지 않는다.
- 일일 뉴스 건수, 긍정/부정 비율, 주문 발생률, 참여 비율을 실행 입력으로 강제하지 않는다.

## 원장 계약

- `stock_market_fact`: 실제 발생 사실의 append-only lineage/revision 원장이다.
- `stock_news_publication`: embargo를 포함한 공개 기록이다. 공개 전 row는 `SCHEDULED`이고 `published_at`이 없다.
- `stock_news_symbol_signal`: publication을 종목별 방향, 불확실성, 반감기, 만료시각으로 투영한다.
- `stock_auto_participant_news_perception`: `(publication_id, account_id)`별 인지 예정, 인지, 무시 상태다.
- `stock_market_news_storyline_state`: 종목별 현재 storyline, 단계, 다음 후보시각, cooldown, seed를 보존한다. 완료된 공개 이력은 fact lineage에 남는다.
- 정정은 기존 fact를 덮어쓰지 않고 같은 lineage의 다음 revision으로 기록한다.
- 철회는 별도 `RETRACTION` publication이다. 공개 즉시 기존 lineage 압력을 제거한다.
- 동일 요청은 `idempotency_key`로 같은 결과를 반환한다.
- DB는 NOT NULL, FK, UNIQUE로 구조 불변식만 지킨다. hot 주문·체결 테이블과 복잡한 JSON CHECK는 변경하지 않는다.

## Back 경계

- public: `GET /api/stock/v1/markets/news`
- admin: `GET|POST /api/stock/v1/markets/admin/news`
- admin correction: `POST /api/stock/v1/markets/admin/news/{publicationId}/corrections`
- admin retraction: `POST /api/stock/v1/markets/admin/news/{publicationId}/retraction`
- admin storyline state: `GET /api/stock/v1/markets/admin/news/storylines`
- `InstrumentReportService`는 신규 보고서 이벤트를 `ANALYST_OPINION` fact로 dual-write한다.
- 기업행사 등록 경로는 저장된 action ID를 idempotency key로 사용해 공시 fact를 한 번만 만든다.
- 관리자 구조화 공시는 기사에 등장하는 숫자가 fact payload에 없으면 발행을 거부한다.
- 과거 보고서는 alter DDL이 종목별 최신 이벤트만 이관한다. 최신 이벤트가 `DELETE`인 종목은 이관하지 않는다.

## Batch 경계

- `market-news-due-publication`은 시뮬레이션 시각 기준 due publication 공개, 종목 신호 투영, perception 생성·전이를 bounded chunk로 처리한다.
- 같은 job의 첫 단계가 due storyline을 진행한다. polling마다 확률을 다시 뽑지 않고 지수분포로 추첨한 `next_event_at`을 저장한다.
- 뉴스 활동성 압력은 새 storyline 후보 간격에만 사용한다. 방향·패턴·공개시각·후속 여부는 서로 다른 namespace seed로 독립 추첨한다.
- 기존 5개 자동장 압력은 종전 `Random(seed)` 호출 순서를 유지하며, 여섯 번째 값을 같은 스트림에서 뽑지 않는다. 뉴스 활동성은 `NEWS_ACTIVITY_V1` 하위 seed를 사용한다.
- 인지 여부는 프로필 뉴스 관심도, 출처 신뢰도, 중요도, 당일 활동 상태, 피로도를 곱한 확률로 결정한다.
- 인지 지연은 publication, account, behavior seed로 재현 가능한 프로필별 로그정규분포이며, 뉴스가 주문을 직접 생성하지 않는다.
- 각 revision signal은 그 시점의 lineage 전체 원점수 snapshot을 저장한다.
- `AutoParticipantNewsSignalReader`는 계좌가 실제 인지한 최신 revision 하나만 lineage별로 선택해 감쇠한다. 이전 revision을 본 계좌에는 원충격이 중복되지 않고, 이전 revision을 놓친 계좌도 최신 사실을 반대 방향의 delta로 오해하지 않는다.
- 계좌별 perception 신호는 별도 전환 설정 없이 항상 자동참여자 V5 판단에 연결한다.
- `market-news-due-publication` 런타임 제어를 끄면 1초 이내에 자동참여자 뉴스 압력도 0으로 fail-closed된다.
- 인지하지 않은 계좌의 뉴스 압력은 0이며 legacy 보고서 압력으로 우회하지 않는다.
- LP, 기관투자자, 인수기관, 사용자 주문 경로는 이 reader를 사용하지 않는다.

## 자동 storyline 계약

- `SHOCK_DECAY`: 중요 사실 1건을 공개하고 짧은 반감기와 긴 cooldown을 사용한다.
- `ISOLATED_EVENT`: 독립 사실 1건을 공개하고 후속 revision 없이 종료한다.
- `CASCADE`: 같은 lineage에서 조건부 후속·정정 revision을 공개한다. 계좌별 최신 인지 revision snapshot만 반영한다.
- `GRADUAL_BUILD`: 3~6단계의 작은 누적 revision을 시뮬레이션 시간에 걸쳐 공개한다.
- 자동 템플릿은 검증되지 않은 계약금액·실적 숫자를 만들지 않는다.
- 진행 중 storyline은 다음 거래일 regime이나 관리자 랜덤 재생성으로 교체하지 않는다.
- 강한 사건 종료 뒤에는 패턴별 cooldown을 적용한다.
- 생성 상한은 한 번의 bounded 처리량일 뿐 일일 목표 건수가 아니다.
- 뉴스 발생·긍정/부정 비율·가격·주문·거래량 목표를 역산하지 않는다.

## 감쇠 계약

- 평가 보고서 반감기는 7,200 시뮬레이션 초다.
- `MarketNewsSignalPolicy`와 publication signal의 `half_life_seconds`가 같은 계약을 사용한다.
- V5 생각, 종목 선택, 주문가격은 모두 시뮬레이션 현재시각 기준의 감쇠 압력을 사용한다.
- 만료된 signal은 조회 대상에서 제외한다.
- 철회 publication이 공개되면 해당 lineage의 이전 인지 압력도 즉시 제외한다.

## 배포 순서

1. canonical DDL과 `stock_market_news_pipeline_alter.sql`을 적용한다.
2. back과 batch를 배포하면 자동 storyline 후보시각과 뉴스 원장이 생성되고 계좌별 인지 신호가 V5에 반영된다.
3. embargo 누출, idempotency, revision, perception 재현성, 종목·프로필 분포를 확인한다.
4. 최소 10~20 시뮬레이션 거래일 동안 자동참여자 반응을 관측하며 LP·기관·사용자 설정은 함께 바꾸지 않는다.

## 승인 기준

반드시 0이어야 한다.

- embargo 전 공개
- 같은 idempotency key의 중복 fact
- 같은 계좌의 같은 publication 중복 perception
- 정정 revision의 원충격 중복 합산
- 철회·만료 lineage의 잔여 압력
- 뉴스 코드의 주문·체결·가격 직접 write
- 실제 계좌 행동의 인구 배율 환산

사후 관측만 한다.

- 뉴스 건수와 방향 분포
- profile별 인지·무시·지연 분포
- 뉴스별 BUY/SELL/HOLD 결과
- 주문·체결·가격·거래량 변화
- 역할별 시장 참여 비중
