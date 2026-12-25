# 아키텍처 및 워크플로 동작 원리

이 문서는 `instagram-reels2x-patches`가 `crimera/piko`를 직접 포크하지 않고 오버레이 방식으로 `Lock Reels at 2x speed` 패치를 주입·검증·배포하는 전체 구조를 정리한 기술 문서입니다.

빌드 및 릴리스 절차는 [BUILD_AND_RELEASE.md](BUILD_AND_RELEASE.md)를 참고하세요.

---

## 1. 오버레이 빌드 파이프라인

```mermaid
flowchart LR
    UP["crimera/piko v3.13.0\n(shallow clone)"] --> OV["scripts/apply_overlay.py\n(파일 복사 + 앵커 기반 수정)"]
    SRC["overlay/\nReelsSpeed.java\nLockReels2xSpeedPatch.kt\n단위 테스트 2종"] --> OV
    OV --> TEST[":patches:test\n:extensions:instagram:testDebugUnitTest\ncheckStringResources"]
    TEST --> BUILD[":patches:buildAndroid\n(animalsnifferMain 포함)"]
    BUILD --> LINT[":patches:checkExtensionDescriptors"]
    LINT --> MPP["dist/instagram-reels2x-allinone-3.13.0.mpp\n+ SHA256SUMS.txt"]
```

* `scripts/apply_overlay.py`는 모든 앵커(삽입 위치)의 **정확한 1회 일치**를 검사합니다. 업스트림 리팩터링으로 코드가 바뀌면 조용히 패치가 누락되지 않고 즉시 오류로 실패합니다.
* `v3.13.0`부터 `SettingsCategory.REELS`가 `SettingsStatus.reelsSection()`을 호출하도록 리팩터링되어, `SettingsStatus.java`의 `reelsSection()`에 `|| lockReels2xSpeed`를 주입합니다. (이전 태그 빌드 시 `SettingsCategory.java` 수정 폴백 포함)
* 로컬 빌드에서 `GITHUB_TOKEN`/`GPR_KEY`가 없으면 `piko-patches-library`를 로컬 `~/.m2`에 퍼블리시한 뒤 `work/piko-patches-library`를 삭제해 `settings.gradle.kts`의 `includeBuild` AGP 버전 충돌을 피합니다.

---

## 2. 바이트코드 훅 구조 (`LockReels2xSpeedPatch.kt`)

```mermaid
flowchart TD
    subgraph Target["Instagram 바이트코드 (smali)"]
        SET["ClipsVideoPlayerController\n.setPlaybackSpeed(Function1, float)"]
        RES["ClipsVideoPlayerController\n.maybeResumePlayer(...)"]
        PREP["ClipsVideoPlayer\n.prepareVideo(...)"]
        PAUSE["ClipsVideoPlayer\n.pause(String)"]
    end

    subgraph Ext["확장 클래스 (ReelsSpeed.java)"]
        OVS["overrideSpeed(float) -> float"]
        ITEM["onItem(Object)"]
        ONR["onResume(Object)"]
        ONP["onPrepared(Object)"]
        ONPA["onPlayerPause(Object, String)"]
        STUB["setPlayerSpeed(Object, float)\n(패치 시 본문 채움)"]
    end

    SET -- "진입 시 속도 교체" --> OVS
    RES -- "진입 시 릴스 아이템 저장" --> ITEM
    RES -- "player.resume() 직전" --> ONR
    PREP -- "return true 직전" --> ONP
    PAUSE -- "진입 시 reason 검사" --> ONPA
    ONR --> STUB
    ONP --> STUB
    STUB -- "check-cast / field walk -> setSpeed(F)V" --> Target
```

### 주요 설계 포인트

* **동적 `ReelPlayerPath` 탐색:** Instagram 버전마다 `setPlaybackSpeed`가 플레이어 인터페이스에 직접 호출되거나 캐스트·필드 체인을 거쳐 호출되는 차이를 모두 처리할 수 있도록 `receiverPath()`로 최대 6단계까지 역추적해 `ReelsSpeed.setPlayerSpeed(Object, float)` 스텁 본문을 생성합니다.
* **제어 흐름 안전 삽입:** `maybeResumePlayer`의 `player.resume(...)` 직전과 `prepareVideo`의 `return` 직전에는 `addInstructionsAtControlFlowLabel()`을 사용해 기존 분기 라벨이 훅을 건너뛰지 않도록 보장합니다.
* **접근성 및 안전성 검증:** `requireReachable()`이 스텁이 참조하는 모든 클래스·필드·메서드가 `public`인지 패치 시점에 검사하며, 빌드 시 `:patches:animalsnifferMain`(API 29)으로 런타임 호환성을 검증하고 `:patches:checkExtensionDescriptors -PextensionDescriptorReportOnly`로 오버레이(`LockReels2xSpeedPatch`/`ReelsSpeed`) 참조 누락 여부를 확인합니다. (업스트림의 교차 패키지 상수 오탐 57건은 report-only 모드로 무시하되, 오버레이 관련 이슈가 검출되면 빌드를 실패시킵니다.)

---

## 3. 런타임 상태 머신 (`ReelsSpeed.java`)

```mermaid
stateDiagram-v2
    [*] --> Speed2x: 기본값 (lock_reels_2x_speed = true)
    Speed2x --> Manual1x: 가장자리 길게 누름\noverrideSpeed(>=1.99f)\n400ms 디바운스 + 1x 토스트
    Manual1x --> Speed2x: 다시 길게 누름\noverrideSpeed(>=1.99f)\n400ms 디바운스 + 2x 토스트
    Manual1x --> Manual1x: 손가락 뗌(<=1.01f)\n같은 릴스 일시정지/재개\n다른 플레이어 사전 준비
    Manual1x --> Speed2x: 다음 릴스로 스크롤\n(item 변경 / player 변경 /\npause("out_of_playback_range"))
    Speed2x --> Disabled: 설정 스위치 OFF
    Manual1x --> Disabled: 설정 스위치 OFF
    Disabled --> Speed2x: 설정 스위치 ON\n(즉시 2.0x 적용)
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
flowchart TD
    subgraph CI["ci.yml (검증)"]
        C1["push / pull_request (main)\n문서·메타파일 변경은 paths-ignore"]
        C2["bash -n + python3 -m py_compile"]
        C3["Java 21 + Gradle cache + Android SDK 36/37"]
        C4["build-allinone.sh v3.13.0\n(오버레이 + 테스트 + 린터 + .mpp 빌드)"]
        C1 --> C2 --> C3 --> C4
    end

    subgraph REL["release-allinone.yml (빌드 및 릴리스)"]
        R1["workflow_dispatch\n또는 v* 태그 푸시"]
        R2["태그 해석\n(-r<N> 접미사 제거해 piko_tag 매핑)"]
        R3["Java 21 + Gradle cache + Android SDK 36/37"]
        R4["build-allinone.sh 실행\n(GITHUB_TOKEN으로 GitHub Packages 읽기)"]
        R5["SHA-256 계산 + upload-artifact@v7"]
        R6["softprops/action-gh-release@v3\n(.mpp + SHA256SUMS.txt 릴리스)"]
        R7["patches-bundle.json 갱신 및\n[skip ci] 커밋·푸시"]
        R1 --> R2 --> R3 --> R4 --> R5 --> R6 --> R7
    end
```

* GitHub Actions의 `permissions: packages: read`가 설정되어 있으므로 CI와 릴리스 러너는 별도 우회 없이 GitHub Packages에서 `piko-patches-library`·`morphe-bytecode`·`morphe-patches-library`를 직접 내려받습니다.
* `v3.13.0-r1`처럼 `-r<숫자>` 접미사가 붙은 태그를 푸시하면 업스트림 태그는 `v3.13.0`으로 매핑되고, 릴리스 태그와 산출물 파일명은 `v3.13.0-r1`로 생성됩니다.
