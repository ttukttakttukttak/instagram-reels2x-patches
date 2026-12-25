# instagram-reels2x-patches

[![Latest Release](https://img.shields.io/github/v/release/ttukttakttukttak/instagram-reels2x-patches?label=release)](https://github.com/ttukttakttukttak/instagram-reels2x-patches/releases)
[![CI](https://github.com/ttukttakttukttak/instagram-reels2x-patches/actions/workflows/ci.yml/badge.svg)](https://github.com/ttukttakttukttak/instagram-reels2x-patches/actions/workflows/ci.yml)
[![License: GPLv3](https://img.shields.io/badge/license-GPLv3-blue.svg)](LICENSE)

[crimera/piko](https://github.com/crimera/piko) `v3.13.0`을 기반으로 Instagram 커스텀 패치 **`Lock Reels at 2x speed` (릴스 2배속 고정)** 를 오버레이 방식으로 통합한 Morphe Manager 호환 올인원 패치 번들입니다.

업스트림 저장소를 직접 포크해 병합 충돌을 관리하는 대신, 빌드 시 공식 태그(`v3.13.0`)를 클론하고 `overlay/`와 `scripts/apply_overlay.py`로 커스텀 패치를 주입·검증·빌드합니다.

> 참고: 이 저장소는 독립 오버레이 배포 프로젝트이며, [crimera/piko](https://github.com/crimera/piko) `v3.13.0`(`6cde4ac`)을 기반으로 빌드됩니다. (`NOTICE` GPLv3 §7(b) 및 Morphe §7(c) 준수)

---

## 지원 Instagram 버전

패키지명: `com.instagram.android`

* 지원 버전: **`458.0.0.58.163`** (APKM, `minSdk 28`, `arm64-v8a`, versionCode `386421780`)
* 업스트림 `crimera/piko v3.13.0`에 포함된 모든 Instagram / Twitter / NewX 패치도 그대로 함께 포함됩니다.

---

## 주요 커스텀 기능

### 릴스 2배속 고정 (`Lock Reels at 2x speed`)

* **기본 2배속 재생:** 릴스를 열거나 자동 재생(사전 준비)되는 모든 릴스를 기본적으로 `2.0x` 속도로 재생합니다.
* **가장자리 길게 눌러 현재 릴스만 1x/2x 토글:** 화면 가장자리를 길게 누르면 현재 시청 중인 릴스만 `1x` ↔ `2x`로 전환됩니다. (400ms 디바운스 + `1배속`/`2배속`·`1x`/`2x` 토스트 알림)
* **일시정지·재개 시 수동 1x 유지:** 같은 릴스를 탭해 멈췄다가 다시 재생해도 사용자가 선택한 `1x`가 유지됩니다.
* **다음 릴스 사전 로드 간섭 차단:** 다음 릴스가 백그라운드에서 `prepareVideo`로 미리 준비되더라도 현재 보고 있는 릴스의 `1x` 상태에는 영향을 주지 않습니다.
* **스크롤 시 자동 2x 복귀:** 다른 릴스로 넘어가거나 `out_of_playback_range`로 일시정지되면 수동 `1x` 상태가 초기화되어 다음 릴스는 다시 `2x`로 시작합니다.
* **앱 내 실시간 토글:** Instagram → Piko 설정 → 릴스 → `릴스 2배속 고정`에서 기본 ON 상태로 제공되며, 스위치를 바꾸면 앱 재시작 없이 현재 재생 중인 플레이어에 즉시 반영됩니다.

> 구현 참고: `LockReels2xSpeedPatch.kt`는 HushGram의 `KeepReelSpeedPatch` 및 `PlayerPath` 아이디어를 기반으로 작성되었습니다.

---

## 다운로드 및 적용 방법 (Morphe Manager)

> Morphe Manager는 이미 패치·재서명된 APK에 추가 패치를 허용하지 않으므로, 순정 Instagram APKM 파일에 올인원 번들을 한 번에 적용하세요.

### 방법 A: GitHub 원격 소스 구독 (권장)

1. Morphe Manager → Sources → `+` → Remote에서 아래 주소를 추가합니다.
   ```
   https://github.com/ttukttakttukttak/instagram-reels2x-patches
   ```
2. APKMirror 등에서 내려받은 순정 Instagram `458.0.0.58.163` APKM 파일을 선택해 패치합니다. (분할 APK를 임의로 언스플릿하지 마세요.)
3. `Lock Reels at 2x speed`가 기본 선택(`default = true`)되어 함께 적용됩니다.

### 방법 B: 로컬 `.mpp` 파일 적용

1. [Releases](https://github.com/ttukttakttukttak/instagram-reels2x-patches/releases)에서 `instagram-reels2x-allinone-3.13.0.mpp`를 내려받습니다.
2. Morphe Manager → Sources에서 기존 Piko 소스를 해제하고 Local로 해당 파일(`Instagram Reels 2x Patches`)을 추가·선택합니다.
3. 순정 Instagram `458.0.0.58.163` APKM 파일을 선택해 패치 후 설치합니다.

---

## 변경 이력 (Changelog)

* `3.13.0` — 업스트림 `crimera/piko v3.13.0`(`6cde4ac`, Morphe Patcher `2.9.1`, Morphe Patches Gradle Plugin `2.3.1`, Gradle `9.9.4`, `piko-patches-library 0.11.0-dev.2`) 업그레이드, Instagram `458.0.0.58.163` 지원, 독립 오버레이 저장소 구조 전환, `SettingsStatus.reelsSection()` 연동, GitHub Actions 최신 버전 워크플로 및 문서 추가
  * 업스트림 주요 변경: `Open Reels on Following`, `Hide follow button`, `Disable feed auto-refresh`, Home/Inbox `Saved` 버튼, 추천 플래그 카탈로그(`docs/mappings/recommended_flags`), 캐시된 영상 서명 갱신 버그 수정, 커스텀 시작 탭에서 릴스 하단 바 위치 수정 등
* `3.13.0-dev.2` (이전 로컬 패치) — `Lock Reels at 2x speed` 최초 적용

---

## 아키텍처 및 개발자 문서

* [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — 오버레이 빌드 파이프라인, `LockReels2xSpeedPatch.kt` 바이트코드 훅, `ReelsSpeed.java` 상태 머신, GitHub Actions 워크플로 구조
* [docs/BUILD_AND_RELEASE.md](docs/BUILD_AND_RELEASE.md) — 로컬 빌드(`JAVA_HOME` 자동 탐색, `mavenLocal` 폴백) 및 GitHub Actions 자동 릴리스 가이드

---

## 라이선스 및 고지

* 이 프로젝트는 [GNU General Public License v3.0](LICENSE)으로 배포되며, 업스트림 [crimera/piko](https://github.com/crimera/piko)의 GPLv3 §7(b) 및 Morphe §7(c) 고지 사항을 따릅니다. 자세한 내용은 [NOTICE](NOTICE)를 참고하세요.
* `LockReels2xSpeedPatch.kt`의 일부 설계는 [HushGram](https://github.com/SysAdminDoc/HushGram)의 `KeepReelSpeedPatch` 및 `PlayerPath`를 참고해 변형했습니다.
