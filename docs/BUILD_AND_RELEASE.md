# 빌드 및 GitHub Actions 릴리스 가이드

메인테이너 및 개발자를 위한 로컬 빌드, 의존성 버전, GitHub Actions 자동 릴리스 설정 문서입니다. 내부 동작 원리는 [ARCHITECTURE.md](ARCHITECTURE.md)를 참고하세요.

---

## 기반 버전 및 툴체인 (Upstream Base)

| 구성 요소 | 버전 | 비고 |
| --- | --- | --- |
| Upstream `crimera/piko` | `v3.13.0` | `6cde4ac` (2026-12-24) |
| Morphe Patcher | `2.9.1` | Maven Central (`io.github.morpheapp:morphe-patcher`) |
| Morphe Patches Library | `2.3.3` | GitHub Packages (`app.morphe:morphe-patches-library`) |
| Morphe Patches Gradle Plugin | `2.3.1` | Gradle Plugin Portal (`software.morphe.patches`) |
| Gradle Wrapper | `9.9.4` | 업스트림 `gradle-wrapper.properties` |
| `piko-patches-library` | `0.11.0-dev.2` | GitHub Packages (`app.crimera:piko-patches-library`, `piko-extension-library`) |
| `morphe-bytecode` | `0.1.5` | GitHub Packages (`crimera:morphe-bytecode`) |
| JDK / Android SDK | JDK 21 / API 36, 37 | `animalsniffer` API 29 서명 검사 포함 |

---

## GitHub Actions 자동 빌드 및 릴리스

이 저장소에는 세 개의 GitHub Actions 워크플로가 포함되어 있습니다.

* [`.github/workflows/auto-sync-upstream.yml`](../.github/workflows/auto-sync-upstream.yml) — 6시간마다(`27 */6 * * *` UTC) 업스트림 `crimera/piko`의 최신 정식 릴리스 태그(`^v\d+\.\d+\.\d+$`)를 조회하고, 새 버전이 감지되면 아래 릴리스 워크플로를 자동 실행 (수동 테스트 실행 가능; GitHub 정책상 저장소에 60일간 커밋·활동이 없으면 스케줄이 자동 일시 중지되므로 Actions 탭에서 재활성화 가능)
* [`.github/workflows/release-allinone.yml`](../.github/workflows/release-allinone.yml) — `ci.yml` 선행 검증(`needs: ci`) 통과 후 업스트림 태그 기반 올인원 `.mpp` 빌드 → 아티팩트 업로드 → GitHub Release 발행(지원 Instagram 버전 자동 추출) → `patches-bundle.json` 자동 갱신
* [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) — `main` 푸시·PR 시 스크립트 문법 검사(`syntax-check`) 후 `patches-bundle.json` 버전 기준 오버레이 적용·테스트·린터·`.mpp` 빌드 검증 (`workflow_call` 호출 시에는 기본값으로 `syntax-check`만 수행해 중복 빌드 방지)

사용 중인 주요 Action 버전: `actions/checkout@v7`, `actions/setup-java@v6`, `gradle/actions/setup-gradle@v6`, `actions/upload-artifact@v7`, `softprops/action-gh-release@v3`.

### 1. 최초 저장소 연결 및 푸시

```bash
git remote add origin https://github.com/ttukttakttukttak/instagram-reels2x-patches.git
git push -u origin main
```

### 2. 워크플로 권한 설정

GitHub 저장소에서 아래 경로로 이동해 쓰기 권한을 활성화합니다.

* Settings → Actions → General → Workflow permissions → `Read and write permissions` 선택 후 저장

워크플로 YAML에는 `packages: read`가 선언되어 있어 `MorpheApp/registry`(`app.morphe:*`)는 GitHub Packages에서 직접 내려받으며, 타 소유자 토큰으로 접근 시 404가 반환되는 `crimera/morphe-bytecode`·`crimera/piko-patches-library`는 빌드 스크립트가 공개 태그를 클론해 `mavenLocal()`로 자동 빌드합니다. *(선택 사항)* `.mpp` 서명이 필요하면 Repository Secrets에 `MORPHE_SIGNING_KEY`를 추가하세요.

### 3. 릴리스 실행

#### 방법 A: 수동 실행 (`workflow_dispatch`)

Actions → `Build & Release All-in-One .mpp Bundle` → Run workflow에서 아래 항목을 입력합니다.

| 입력값 | 기본값 | 설명 |
| --- | --- | --- |
| `piko_tag` | `v3.13.0` | 빌드할 업스트림 `crimera/piko` 태그 |
| `release_tag` | *(빈 값)* | 발행할 릴리스 태그 (비워두면 `piko_tag`와 동일, 재빌드 시 `v3.13.0-r1` 등 지정) |
| `prerelease` | `false` | 프리릴리스 표시 여부 (`-dev` 태그는 자동 프리릴리스) |

#### 방법 B: 태그 푸시

```bash
git tag v3.13.0
git push origin v3.13.0
```

* `v3.13.0-r1`처럼 `-r<숫자>` 접미사가 붙은 태그를 푸시하면 업스트림 태그는 자동으로 `v3.13.0`으로 매핑되고, 릴리스는 `v3.13.0-r1`로 생성됩니다.
* 완료 후 Releases 탭에 `instagram-reels2x-allinone-<version>.mpp`와 `SHA256SUMS.txt`가 업로드되며, `main` 브랜치의 `patches-bundle.json`도 자동 갱신됩니다.

---

## 로컬 빌드

### 요구 사항

* JDK 21 (Windows에서 시스템 `JAVA_HOME`이 이전 마이너 버전을 가리키더라도 `build-allinone.ps1`이 `C:\Program Files\Java\jdk-21*` 최신 경로를 자동으로 감지해 사용합니다.)
* Android SDK (`platforms;android-36`, `platforms;android-37.0`)
* Python 3 (`python` 또는 `py -3`, 표준 라이브러리만 사용)

### 빌드 명령어

```powershell
# Windows (기본값: v3.13.0)
.\scripts\build-allinone.ps1 -PikoTag v3.13.0

# 빠른 빌드 (테스트/린트 생략)
.\scripts\build-allinone.ps1 -PikoTag v3.13.0 -SkipTests
```

```bash
# Linux / macOS (기본값: v3.13.0)
./scripts/build-allinone.sh v3.13.0
```

* 산출물: `dist/instagram-reels2x-allinone-<version>.mpp`, `dist/SHA256SUMS.txt`
* `crimera/morphe-bytecode`·`crimera/piko-patches-library`는 CI와 로컬 모두 `~/.m2`에 없으면 공개 태그를 클론해 `mavenLocal()`에 자동 퍼블리시한 뒤 정리합니다. (`GITHUB_TOKEN`/`GPR_KEY`가 없으면 `app.morphe:*`도 로컬 `~/.m2` 버전으로 자동 정렬합니다.)

### 로컬 검증 산출물 (`v3.13.0`)

| 파일 | 크기 | SHA-256 |
| --- | --- | --- |
| `instagram-reels2x-allinone-3.13.0.mpp` | 12.18 MB (12,773,062 bytes) | `55d1d03847d6703747ba7d6de7293d6c703cd9f03f0af8d6eb8d6486012fa4eb` |
