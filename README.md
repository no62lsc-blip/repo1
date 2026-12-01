# 관제알람 (kr.opsalert)

관제 시스템이 보내는 알람 문자를 템플릿 단위로 분류하고, 중요도(L/M/H)에 따라 알람을 울리는 개인용 안드로이드 앱.
명세: [관제 문자 분류·알람 앱 개발 명세서](https://claude.ai/artifact/RJkmJhnyJ1Mc7crAxDFux6)

## 구조

| 모듈 | 내용 |
| --- | --- |
| `core/classifier` | 순수 Kotlin(JVM). 마스킹·템플릿 매칭·등급 결정. 안드로이드 의존성 없음 |
| `app` | Compose UI, Room, Hilt, 문자 수신·알람·리포트 |

## 빌드

```
./gradlew :core:classifier:test assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. minSdk 29, targetSdk 35.

## 진행 상황

- [x] 1단계 골격과 수신: Room 스키마, SMS 수신(분할 문자 합치기), LMS(MMS) 감지, 발신번호 필터, 메시지 목록
- [x] 2단계 분류 엔진, 초기 일괄 분류
- [ ] 3단계 태깅
- [ ] 4단계 알람
- [ ] 5단계 리포트
- [ ] 6단계 백업·정리

## 분류 엔진 요약

1. 마스킹: `[Web발신]` 등 머리말 제거 → 날짜·시각 `<TS>` → IP `<IP>` → 16진수 ID `<ID>` → 독립된 숫자 `<NUM>`.
   호스트명 안의 숫자(`DUHFMP01`)는 건드리지 않는다.
2. 매칭: 같은 발신번호·같은 토큰 수 템플릿과 비교. 정확 일치 → 유사 일치(고정 토큰 일치율 ≥ 0.8, 숫자만 다른 토큰은 0.5점) → 미분류.
3. 등급: LevelRule(priority 순) → Template.levelOverride → Category.defaultLevel.
4. 일괄 분류(Drain 방식): 발신번호·토큰 수별로 나누고 일치율 ≥ 0.75면 묶는다. 숫자만 다른 토큰은 같은 변수로 보고,
   고정 토큰이 절반 미만이 되는 병합은 하지 않는다.
5. 미분류 흡수: 실시간 수신에서 어떤 템플릿에도 맞지 않으면, 아직 태깅하지 않은 미분류 템플릿 중 비슷한 것을 일반화해 흡수한다.
   카테고리가 정해진 템플릿은 자동으로 넓히지 않는다.

실제 관제 문자 13,397건(4주)으로 측정: 앞 2주로 템플릿 94개 생성 → 뒤 2주 정확 일치 87.8%, 유사 일치 3.6%,
처음 보는 유형 8.6%(미분류 템플릿 29개로 정리).

## 샘플 데이터

- `samples/messages.txt`: 실제 형식을 흉내 낸 가짜 문자. 단위 테스트에 쓴다.
- `samples/raw/`: 실제 관제 문자 백업(JSON). git에 올리지 않는다. 있으면 `RealDataEvaluation` 테스트가 평가 결과를 출력한다.
