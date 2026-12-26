# 아키텍처 및 워크플로 동작 원리

이 문서는 `instagram-reels2x-patches`가 `crimera/piko`를 직접 포크하지 않고 오버레이 방식으로 `Lock Reels at 2x speed` 패치를 주입·검증·배포하는 전체 구조를 정리한 기술 문서입니다.

빌드 및 릴리스 절차는 [BUILD_AND_RELEASE.md](BUILD_AND_RELEASE.md)를 참고하세요.

---

## 1. 오버레이 빌드 파이프라인

```mermaid
---
config:
  flowchart:
    padding: 20
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "12px"
---
flowchart TD
    UP["&nbsp;&nbsp;crimera/piko v3.13.0&nbsp;&nbsp;<br/>&nbsp;&nbsp;shallow clone&nbsp;&nbsp;"] --> OV["&nbsp;&nbsp;apply_overlay.py&nbsp;&nbsp;<br/>&nbsp;&nbsp;복사 + 앵커 수정&nbsp;&nbsp;"]
    SRC["&nbsp;&nbsp;overlay/&nbsp;&nbsp;<br/>&nbsp;&nbsp;ReelsSpeed.java&nbsp;&nbsp;<br/>&nbsp;&nbsp;LockReels2xPatch&nbsp;&nbsp;<br/>&nbsp;&nbsp;단위 테스트 2종&nbsp;&nbsp;"] --> OV
    OV --> TEST["&nbsp;&nbsp;테스트 · 문자열 검사&nbsp;&nbsp;<br/>&nbsp;&nbsp;patches / instagram&nbsp;&nbsp;<br/>&nbsp;&nbsp;checkStrings&nbsp;&nbsp;"]
    TEST --> BUILD["&nbsp;&nbsp;buildAndroid&nbsp;&nbsp;<br/>&nbsp;&nbsp;animalsnifferMain&nbsp;&nbsp;"]
    BUILD --> LINT["&nbsp;&nbsp;디스크립터 검사&nbsp;&nbsp;<br/>&nbsp;&nbsp;report-only&nbsp;&nbsp;"]
    LINT --> MPP["&nbsp;&nbsp;instagram-reels2x&nbsp;&nbsp;<br/>&nbsp;&nbsp;allinone-3.13.0.mpp&nbsp;&nbsp;<br/>&nbsp;&nbsp;+ SHA256SUMS.txt&nbsp;&nbsp;"]
```

* `scripts/apply_overlay.py`는 모든 앵커(삽입 위치)의 **정확한 1회 일치**를 검사합니다. 업스트림 리팩터링으로 코드가 바뀌면 조용히 패치가 누락되지 않고 즉시 오류로 실패합니다.
* `v3.13.0`부터 `SettingsCategory.REELS`가 `SettingsStatus.reelsSection()`을 호출하도록 리팩터링되어, `SettingsStatus.java`의 `reelsSection()`에 `|| lockReels2xSpeed`를 주입합니다. (이전 태그 빌드 시 `SettingsCategory.java` 수정 폴백 포함)
* `crimera/morphe-bytecode`와 `crimera/piko-patches-library`는 타 소유자 `GITHUB_TOKEN`으로 GitHub Packages 접근 시 404가 반환되므로, CI와 로컬 빌드 모두 공개 GitHub 태그에서 클론해 `~/.m2`(`mavenLocal()`)에 퍼블리시한 뒤 `work/` 클론을 삭제해 `includeBuild` AGP 버전 충돌을 피합니다.

---

## 2. 바이트코드 훅 구조 (`LockReels2xSpeedPatch.kt`)

```mermaid
---
config:
  flowchart:
    padding: 20
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "12px"
---
flowchart TD
    subgraph Target["&nbsp;&nbsp;Instagram 바이트코드&nbsp;&nbsp;"]
        SET["&nbsp;&nbsp;PlayerController&nbsp;&nbsp;<br/>&nbsp;&nbsp;setPlaybackSpeed()&nbsp;&nbsp;"]
        RES["&nbsp;&nbsp;PlayerController&nbsp;&nbsp;<br/>&nbsp;&nbsp;maybeResumePlayer()&nbsp;&nbsp;"]
        PREP["&nbsp;&nbsp;ClipsVideoPlayer&nbsp;&nbsp;<br/>&nbsp;&nbsp;prepareVideo()&nbsp;&nbsp;"]
        PAUSE["&nbsp;&nbsp;ClipsVideoPlayer&nbsp;&nbsp;<br/>&nbsp;&nbsp;pause(String)&nbsp;&nbsp;"]
    end

    subgraph Ext["&nbsp;&nbsp;ReelsSpeed.java&nbsp;&nbsp;"]
        OVS["&nbsp;&nbsp;overrideSpeed(F)&nbsp;&nbsp;"]
        ITEM["&nbsp;&nbsp;onItem(Object)&nbsp;&nbsp;"]
        ONR["&nbsp;&nbsp;onResume(Object)&nbsp;&nbsp;"]
        ONP["&nbsp;&nbsp;onPrepared(Object)&nbsp;&nbsp;"]
        ONPA["&nbsp;&nbsp;onPlayerPause()&nbsp;&nbsp;"]
        STUB["&nbsp;&nbsp;setPlayerSpeed()&nbsp;&nbsp;<br/>&nbsp;&nbsp;패치 시 본문 주입&nbsp;&nbsp;"]
    end

    SET -- "속도 교체" --> OVS
    RES -- "아이템 저장" --> ITEM
    RES -- "resume 직전" --> ONR
    PREP -- "return 직전" --> ONP
    PAUSE -- "reason 검사" --> ONPA
    ONR --> STUB
    ONP --> STUB
    STUB -- "setSpeed(F)" --> Target
```

### 주요 설계 포인트

* **동적 `ReelPlayerPath` 탐색:** Instagram 버전마다 `setPlaybackSpeed`가 플레이어 인터페이스에 직접 호출되거나 캐스트·필드 체인을 거쳐 호출되는 차이를 모두 처리할 수 있도록 `receiverPath()`로 최대 6단계까지 역추적해 `ReelsSpeed.setPlayerSpeed(Object, float)` 스텁 본문을 생성합니다.
* **제어 흐름 안전 삽입:** `maybeResumePlayer`의 `player.resume(...)` 직전과 `prepareVideo`의 `return` 직전에는 `addInstructionsAtControlFlowLabel()`을 사용해 기존 분기 라벨이 훅을 건너뛰지 않도록 보장합니다.
* **접근성 및 안전성 검증:** `requireReachable()`이 스텁이 참조하는 모든 클래스·필드·메서드가 `public`인지 패치 시점에 검사하며, 빌드 시 `:patches:animalsnifferMain`(API 29)으로 런타임 호환성을 검증하고 `:patches:checkExtensionDescriptors -PextensionDescriptorReportOnly`로 오버레이(`LockReels2xSpeedPatch`/`ReelsSpeed`) 참조 누락 여부를 확인합니다. (업스트림의 교차 패키지 상수 오탐 57건은 report-only 모드로 무시하되, 오버레이 관련 이슈가 검출되면 빌드를 실패시킵니다.)

---

## 3. 런타임 상태 머신 (`ReelsSpeed.java`)

```mermaid
---
config:
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "12px"
---
stateDiagram-v2
    [*] --> Speed2x: 기본 2배속
    Speed2x --> Manual1x: 길게 누름 토글
    Manual1x --> Speed2x: 다시 길게 누름
    Manual1x --> Manual1x: 일시정지/재개/사전로드
    Manual1x --> Speed2x: 다음 릴스 스크롤
    Speed2x --> Disabled: 설정 OFF
    Manual1x --> Disabled: 설정 OFF
    Disabled --> Speed2x: 설정 ON
```

| 훅/콜백 | 역할 |
| --- | --- |
| `overrideSpeed(float)` | `>= 1.99f` 호출 시 `manualNormal` 토글(400ms 디바운스 + 토스트), `<= 1.01f` 호출 시 현재 모드(`1.0f` 또는 `2.0f`) 반환 |
| `onItem(Object)` | `ThreadLocal`로 현재 `maybeResumePlayer` 호출의 릴스 아이템을 임시 보관 |
| `onResume(Object)` | 이전 아이템/플레이어와 다르면 수동 `1x` 초기화 후 `setPlayerSpeed`로 목표 속도 적용 |
| `onPrepared(Object)` | 다른 플레이어(백그라운드 사전 로드)는 항상 `2.0f`로 시작하고 현재 활성 릴스의 수동 `1x`는 보존 |
| `onPlayerPause(Object, String)` | `reason`이 `"out_of_playback_range"`이고 현재 활성 플레이어일 때만 상태 초기화 |
| `onSettingChanged()` | Piko 설정 토글 시 수동 상태를 지우고 `currentPlayer`(`WeakReference`)에 즉시 속도 반영 |

---

## 4. GitHub Actions 워크플로 구조

```mermaid
---
config:
  flowchart:
    padding: 20
  themeVariables:
    fontFamily: "'Malgun Gothic', 'Apple SD Gothic Neo', 'Noto Sans KR', sans-serif"
    fontSize: "12px"
---
flowchart TD
    subgraph CI["&nbsp;&nbsp;ci.yml (검증)&nbsp;&nbsp;"]
        C1["&nbsp;&nbsp;push / PR (main)&nbsp;&nbsp;<br/>&nbsp;&nbsp;문서 paths-ignore&nbsp;&nbsp;"]
        C2["&nbsp;&nbsp;bash -n / py_compile&nbsp;&nbsp;"]
        C3["&nbsp;&nbsp;Java 21 / Gradle&nbsp;&nbsp;<br/>&nbsp;&nbsp;Android SDK 36·37&nbsp;&nbsp;"]
        C4["&nbsp;&nbsp;build-allinone.sh&nbsp;&nbsp;<br/>&nbsp;&nbsp;테스트 · 린트 · 빌드&nbsp;&nbsp;"]
        C1 --> C2 --> C3 --> C4
    end

    subgraph REL["&nbsp;&nbsp;release-allinone.yml&nbsp;&nbsp;"]
        R0["&nbsp;&nbsp;auto-sync-upstream&nbsp;&nbsp;<br/>&nbsp;&nbsp;6시간 cron 감지&nbsp;&nbsp;"]
        R1["&nbsp;&nbsp;수동 실행 / v* 태그&nbsp;&nbsp;"]
        R1C["&nbsp;&nbsp;ci.yml (workflow_call)&nbsp;&nbsp;<br/>&nbsp;&nbsp;문법 검사 선행 통과&nbsp;&nbsp;"]
        R2["&nbsp;&nbsp;태그 해석&nbsp;&nbsp;<br/>&nbsp;&nbsp;-rN 접미사 분리&nbsp;&nbsp;"]
        R3["&nbsp;&nbsp;Java 21 / Gradle&nbsp;&nbsp;<br/>&nbsp;&nbsp;Android SDK 36·37&nbsp;&nbsp;"]
        R4["&nbsp;&nbsp;build-allinone.sh&nbsp;&nbsp;<br/>&nbsp;&nbsp;토큰 + mavenLocal&nbsp;&nbsp;"]
        R5["&nbsp;&nbsp;SHA-256 · Artifact&nbsp;&nbsp;"]
        R6["&nbsp;&nbsp;GitHub Release 발행&nbsp;&nbsp;"]
        R7["&nbsp;&nbsp;patches-bundle.json&nbsp;&nbsp;<br/>&nbsp;&nbsp;자동 갱신 [skip ci]&nbsp;&nbsp;"]
        R0 --> R1C
        R1 --> R1C
        R1C --> R2 --> R3 --> R4 --> R5 --> R6 --> R7
    end
```

* **업스트림 자동 감지 (`auto-sync-upstream.yml`):** 6시간마다(`27 */6 * * *` UTC) `crimera/piko` 최신 정식 릴리스 태그(`^v\d+\.\d+\.\d+$`)를 조회해, 내 저장소 Releases에 해당 태그나 `-r*` 리비전 태그가 없으면 `release-allinone.yml`(`workflow_call`)을 자동 호출합니다.
* **CI 선행 검증 (`workflow_call` + `needs: ci`):** `release-allinone.yml`은 먼저 `ci.yml`을 재사용 워크플로로 실행해 문법 검사(`syntax-check`)를 통과한 뒤에만 `build-and-release` Job(Java/Android SDK 세팅 및 전체 빌드)을 시작해 중복 빌드를 피합니다.
* GitHub Actions의 `permissions: packages: read`로 `MorpheApp/registry`(`app.morphe:*`)를 직접 내려받고, `crimera/morphe-bytecode`와 `crimera/piko-patches-library`는 공개 태그를 클론해 `mavenLocal()`로 빌드해 사용합니다.
* `v3.13.0-r1`처럼 `-r<숫자>` 접미사가 붙은 태그를 푸시하면 업스트림 태그는 `v3.13.0`으로 매핑되고, 릴리스 태그와 산출물 파일명은 `v3.13.0-r1`로 생성됩니다.
