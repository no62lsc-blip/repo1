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
- [ ] 2단계 분류 엔진, 초기 일괄 분류
- [ ] 3단계 태깅
- [ ] 4단계 알람
- [ ] 5단계 리포트
- [ ] 6단계 백업·정리

## 샘플 데이터

`samples/raw/`는 실제 관제 문자 원본이라 git에 올리지 않는다.
