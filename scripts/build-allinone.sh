#!/usr/bin/env bash
set -euo pipefail

# Builds an all-in-one Instagram Reels 2x + crimera/piko .mpp bundle
# from an official crimera/piko tag (default: v3.13.0).
#
# Usage:
#   ./scripts/build-allinone.sh [PIKO_TAG] [BUNDLE_NAME] [OUTPUT_VERSION] [REPO_SLUG]
# Example:
#   ./scripts/build-allinone.sh v3.13.0 "Instagram Reels 2x Patches" "3.13.0"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PIKO_TAG="${1:-v3.13.0}"
BUNDLE_NAME="${2:-Instagram Reels 2x Patches}"
OUTPUT_VERSION="${3:-}"
REPO_SLUG="${4:-ttukttakttukttak/instagram-reels2x-patches}"
WORK_DIR="${WORK_DIR:-$ROOT_DIR/work}"
DIST_DIR="$ROOT_DIR/dist"
SKIP_TESTS="${SKIP_TESTS:-0}"

echo "==> Building Instagram Reels 2x Patches bundle (base=$PIKO_TAG, name=$BUNDLE_NAME)"

# 1. Clone official crimera/piko at PIKO_TAG
rm -rf "$WORK_DIR/piko"
mkdir -p "$WORK_DIR" "$DIST_DIR"
git clone --depth 1 --branch "$PIKO_TAG" \
  https://github.com/crimera/piko.git "$WORK_DIR/piko"

PIKO_DIR="$WORK_DIR/piko"

if [[ -f "$ROOT_DIR/local.properties" ]]; then
  cp -f "$ROOT_DIR/local.properties" "$PIKO_DIR/local.properties"
fi

# 2. Build public crimera libraries into mavenLocal() when missing so CI and local builds
#    do not fail on non-owner GitHub Packages tokens (404 on crimera/* packages).
HAS_TOKEN=0
if [[ -n "${GITHUB_TOKEN:-}" || -n "${GPR_KEY:-}" ]]; then
  HAS_TOKEN=1
fi

BYTECODE_VER="$(sed -nE 's/.*crimera:morphe-bytecode:([^"]+)".*/\1/p' "$PIKO_DIR/patches/build.gradle.kts" | head -n1)"
if [[ -z "$BYTECODE_VER" ]]; then
  echo "ERROR: Could not determine morphe-bytecode version from patches/build.gradle.kts" >&2
  exit 1
fi

M2_BYTECODE="$HOME/.m2/repository/crimera/morphe-bytecode/$BYTECODE_VER/morphe-bytecode-$BYTECODE_VER.jar"
if [[ ! -f "$M2_BYTECODE" ]]; then
  echo "==> Publishing crimera:morphe-bytecode:$BYTECODE_VER to mavenLocal..."
  BC_DIR="$WORK_DIR/morphe-bytecode"
  rm -rf "$BC_DIR"
  git clone --depth 1 --branch "v${BYTECODE_VER}" \
    https://github.com/crimera/morphe-bytecode.git "$BC_DIR"

  if [[ "$HAS_TOKEN" == "1" ]]; then
    cat > "$BC_DIR/settings.gradle.kts" <<'EOF'
rootProject.name = "morphe-bytecode"

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }

        val gprUser = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
        val gprKey = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/MorpheApp/registry")
            if (gprUser != null && gprKey != null) {
                credentials {
                    username = gprUser
                    password = gprKey
                }
            }
        }
    }
}
EOF
  else
    cat > "$BC_DIR/settings.gradle.kts" <<'EOF'
rootProject.name = "morphe-bytecode"

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }
    }
}
EOF
    python3 - "$BC_DIR" "$HOME/.m2/repository/app/morphe" <<'PY'
import pathlib, re, sys

bc_dir = pathlib.Path(sys.argv[1])
m2_root = pathlib.Path(sys.argv[2])

def latest(artifact: str, fallback: str) -> str:
    d = m2_root / artifact
    if not d.is_dir():
        return fallback
    vers = sorted(
        (p.name for p in d.iterdir() if p.is_dir() and (p / f"{artifact}-{p.name}.pom").is_file()),
        reverse=True,
    )
    return vers[0] if vers else fallback

patcher_ver = latest("morphe-patcher", "2.8.2")
patches_lib_ver = latest("morphe-patches-library", "2.3.3")
print(f"    Local app.morphe versions (morphe-bytecode): patcher={patcher_ver}, patches-lib={patches_lib_ver}")

bt_path = bc_dir / "build.gradle.kts"
bt = bt_path.read_text(encoding="utf-8")
bt = re.sub(r'api\("app\.morphe:morphe-patcher:[^"]+"\)', f'api("app.morphe:morphe-patcher:{patcher_ver}")', bt)
bt = re.sub(r'api\("app\.morphe:morphe-patches-library:[^"]+"\)', f'api("app.morphe:morphe-patches-library:{patches_lib_ver}")', bt)
bt_path.write_text(bt, encoding="utf-8")
PY
  fi

  (cd "$BC_DIR" && chmod +x gradlew && ./gradlew publishToMavenLocal --no-daemon)
  rm -rf "$BC_DIR"
else
  echo "==> Found crimera:morphe-bytecode:$BYTECODE_VER in mavenLocal."
fi

PIKO_LIB_VER="$(sed -nE 's/^[[:space:]]*piko-library[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$PIKO_DIR/gradle/libs.versions.toml" | head -n1)"
if [[ -z "$PIKO_LIB_VER" ]]; then
  echo "ERROR: Could not determine piko-library version from libs.versions.toml" >&2
  exit 1
fi

M2_PIKO_PATCHES="$HOME/.m2/repository/app/crimera/piko-patches-library/$PIKO_LIB_VER/piko-patches-library-$PIKO_LIB_VER.jar"
M2_PIKO_EXT="$HOME/.m2/repository/app/crimera/piko-extension-library/$PIKO_LIB_VER/piko-extension-library-$PIKO_LIB_VER.aar"

if [[ ! -f "$M2_PIKO_PATCHES" || ! -f "$M2_PIKO_EXT" ]]; then
  echo "==> Publishing app.crimera:piko-patches-library:$PIKO_LIB_VER (+ :extension) to mavenLocal..."
  PPL_DIR="$WORK_DIR/piko-patches-library"
  rm -rf "$PPL_DIR"
  git clone --depth 1 --branch "v${PIKO_LIB_VER}" \
    https://github.com/crimera/piko-patches-library.git "$PPL_DIR"
  if [[ -f "$ROOT_DIR/local.properties" ]]; then
    cp -f "$ROOT_DIR/local.properties" "$PPL_DIR/local.properties"
  fi

  if [[ "$HAS_TOKEN" == "1" ]]; then
    cat > "$PPL_DIR/settings.gradle.kts" <<'EOF'
rootProject.name = "piko-patches-library"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

include(":extension")

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }

        val gprUser = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
        val gprKey = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/MorpheApp/registry")
            if (gprUser != null && gprKey != null) {
                credentials {
                    username = gprUser
                    password = gprKey
                }
            }
        }
    }
}
EOF
  else
    cat > "$PPL_DIR/settings.gradle.kts" <<'EOF'
rootProject.name = "piko-patches-library"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

include(":extension")

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://jitpack.io") { name = "JitPack" }
    }
}
EOF

    python3 - "$PPL_DIR" "$HOME/.m2/repository/app/morphe" <<'PY'
import pathlib, re, sys

ppl_dir = pathlib.Path(sys.argv[1])
m2_root = pathlib.Path(sys.argv[2])

def latest(artifact: str, fallback: str) -> str:
    d = m2_root / artifact
    if not d.is_dir():
        return fallback
    vers = sorted(
        (p.name for p in d.iterdir() if p.is_dir() and (p / f"{artifact}-{p.name}.pom").is_file()),
        reverse=True,
    )
    return vers[0] if vers else fallback

patcher_ver = latest("morphe-patcher", "2.8.2")
patches_lib_ver = latest("morphe-patches-library", "2.3.3")
ext_lib_ver = latest("morphe-extensions-library", "2.3.3")
print(f"    Local app.morphe versions (piko-patches-library): patcher={patcher_ver}, patches-lib={patches_lib_ver}, ext-lib={ext_lib_ver}")

bt_path = ppl_dir / "build.gradle.kts"
bt = bt_path.read_text(encoding="utf-8")
bt = re.sub(r'api\("app\.morphe:morphe-patcher:[^"]+"\)', f'api("app.morphe:morphe-patcher:{patcher_ver}")', bt)
bt = re.sub(r'api\("app\.morphe:morphe-patches-library:[^"]+"\)', f'api("app.morphe:morphe-patches-library:{patches_lib_ver}")', bt)
bt_path.write_text(bt, encoding="utf-8")

ebt_path = ppl_dir / "extension/build.gradle.kts"
ebt = ebt_path.read_text(encoding="utf-8")
ebt = re.sub(r'compileOnly\("app\.morphe:morphe-extensions-library:[^"]+"\)', f'compileOnly("app.morphe:morphe-extensions-library:{ext_lib_ver}")', ebt)
ebt = re.sub(r'testImplementation\("app\.morphe:morphe-extensions-library:[^"]+"\)', f'testImplementation("app.morphe:morphe-extensions-library:{ext_lib_ver}")', ebt)
ebt_path.write_text(ebt, encoding="utf-8")
PY
  fi

  (cd "$PPL_DIR" && chmod +x gradlew && ./gradlew publishToMavenLocal :extension:publishToMavenLocal --no-daemon)
  rm -rf "$PPL_DIR"
else
  echo "==> Found app.crimera:piko-patches-library:$PIKO_LIB_VER in mavenLocal."
fi

# Remove crimera/* GitHub Packages blocks; SettingsPlugin still registers mavenLocal, mavenCentral, google, jitpack, and MorpheApp/registry.
python3 - "$PIKO_DIR/settings.gradle.kts" <<'PY'
import pathlib, re, sys
p = pathlib.Path(sys.argv[1])
txt = p.read_text(encoding="utf-8")
updated, count = re.subn(
    r'dependencyResolutionManagement\s*\{\s*repositories\s*\{.*?\n\}\s*(?=\nsettings\s*\{)',
    'dependencyResolutionManagement {\n    repositories {\n        mavenLocal()\n    }\n}\n',
    txt,
    count=1,
    flags=re.S,
)
if count != 1:
    raise SystemExit("Failed to rewrite dependencyResolutionManagement in settings.gradle.kts")
p.write_text(updated, encoding="utf-8")
PY

# 3. Apply custom Lock Reels at 2x speed overlay
python3 "$ROOT_DIR/scripts/apply_overlay.py" \
  --repo-root "$ROOT_DIR" \
  --piko-dir "$PIKO_DIR" \
  --bundle-name "$BUNDLE_NAME" \
  --repo-slug "$REPO_SLUG"

# 4. Test, lint, and build Android .mpp bundle
pushd "$PIKO_DIR" >/dev/null
chmod +x gradlew
if [[ "$SKIP_TESTS" != "1" ]]; then
  echo "==> Running tests and linters..."
  ./gradlew :patches:test :extensions:instagram:testDebugUnitTest :patches:checkStringResources --no-daemon
fi

echo "==> Building Android .mpp bundle..."
./gradlew :patches:buildAndroid --no-daemon

if [[ "$SKIP_TESTS" != "1" ]]; then
  echo "==> Checking extension descriptors (report-only for upstream false positives)..."
  LINT_OUT="$(./gradlew :patches:checkExtensionDescriptors -PextensionDescriptorReportOnly --no-daemon 2>&1)"
  echo "$LINT_OUT"
  if echo "$LINT_OUT" | grep -Eq 'LockReels2xSpeedPatch|ReelsSpeed'; then
    echo "ERROR: Extension descriptor issues found in overlay!" >&2
    exit 1
  fi
fi
popd >/dev/null

# 5. Copy .mpp to dist/, verify required entries, and write SHA256SUMS.txt
VERSION_RAW="$(grep -E '^version\s*=' "$PIKO_DIR/gradle.properties" | head -n1 | cut -d'=' -f2 | tr -d '[:space:]')"
FINAL_VERSION="${OUTPUT_VERSION:-$VERSION_RAW}"
BUILT_MPP="$PIKO_DIR/patches/build/libs/patches-${VERSION_RAW}.mpp"
OUT_MPP="$DIST_DIR/instagram-reels2x-allinone-${FINAL_VERSION}.mpp"
cp -f "$BUILT_MPP" "$OUT_MPP"

for expected in \
  "classes.dex" \
  "extensions/instagram.mpe" \
  "NOTICE" \
  "licenses/material-color-utilities/LICENSE"; do
  if ! jar tf "$OUT_MPP" | grep -qx "$expected"; then
    echo "ERROR: Missing expected entry '$expected' in $OUT_MPP" >&2
    exit 1
  fi
done

(cd "$DIST_DIR" && sha256sum "$(basename "$OUT_MPP")" > SHA256SUMS.txt)
echo "==> Done: $OUT_MPP"
cat "$DIST_DIR/SHA256SUMS.txt"
