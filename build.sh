#!/usr/bin/env bash
# 纯命令行构建：aapt2 打包资源 -> javac -> d8 生成 dex -> zipalign -> apksigner
# 不依赖 Gradle，构建机上离线可跑。
#
# 用法：
#   ./build.sh                      # 自用版（默认），产物 dist/ReactorWall-v<ver>.apk
#   ./build.sh --flavor store       # 商店版，产物 dist/ReactorWall-store-v<ver>.apk
#   ./build.sh --flavor store --pkg io.github.you.reactorwall
#
# 两个 flavor 的差异只有三处（代码逻辑同一份，靠编译期常量 + 清单过滤区分）：
#   1. BuildFlags.ENABLE_SYSTEM_AUDIO：true / false，决定 ② 区是否出现整机混音与录屏
#   2. 清单：商店版删除 CAPTURE_AUDIO_OUTPUT、FOREGROUND_SERVICE_MEDIA_PROJECTION，
#      foregroundServiceType 只留 microphone（审核看到系统级权限会直接打回）
#   3. 包名与签名：商店版必须换成自己的包名和正式签名，否则被判仿冒
set -euo pipefail

SDK=${ANDROID_HOME:-$HOME/toolchain/sdk}
JDK=${JAVA_HOME:-$HOME/toolchain/jdk}
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"

ROOT="$(cd "$(dirname "$0")" && pwd)"

FLAVOR=self
PKG=""
while [ $# -gt 0 ]; do
  case "$1" in
    --flavor) FLAVOR="${2:-}"; shift 2 ;;
    --pkg)    PKG="${2:-}";    shift 2 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done
case "$FLAVOR" in
  self|store) ;;
  *) echo "--flavor 只接受 self 或 store" >&2; exit 2 ;;
esac

# 版本号只有 module/module.prop 一个真源：以前 build.sh 里再写一份，
# 改一处忘一处就会产出「文件名 v8.9、APK 里还写 8.8」这种自相矛盾的东西。
VER_NAME=$(sed -n 's/^version=v//p' "$ROOT/module/module.prop")
VER_CODE=$(sed -n 's/^versionCode=//p' "$ROOT/module/module.prop")
if [ -z "$VER_NAME" ] || [ -z "$VER_CODE" ]; then
  echo "module/module.prop 里读不到 version / versionCode" >&2
  exit 1
fi

SRC="$ROOT/app/src/main"
OUT="$ROOT/build"
DIST="$ROOT/dist"
JAVAC="$JDK/bin/javac"
KEYTOOL="$JDK/bin/keytool"

if [ "$FLAVOR" = "store" ]; then
  APK="$DIST/ReactorWall-store-v${VER_NAME}.apk"
else
  APK="$DIST/ReactorWall-v${VER_NAME}.apk"
fi

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$DIST"

# ---- 清单：商店版过滤系统级权限，生成临时清单；源码里的清单始终是自用版真源 ----
MANIFEST="$SRC/AndroidManifest.xml"
if [ "$FLAVOR" = "store" ]; then
  MANIFEST="$OUT/AndroidManifest.store.xml"
  # 删整行，并去掉 foregroundServiceType 里的 mediaProjection
  sed -e '/CAPTURE_AUDIO_OUTPUT/d' \
      -e '/FOREGROUND_SERVICE_MEDIA_PROJECTION/d' \
      -e 's/android:foregroundServiceType="mediaProjection|microphone"/android:foregroundServiceType="microphone"/' \
      "$SRC/AndroidManifest.xml" > "$MANIFEST"
  # 保险：过滤后仍残留就说明 sed 规则和清单脱节了，直接失败而不是产出一个带系统权限的包
  if grep -q "CAPTURE_AUDIO_OUTPUT\|mediaProjection" "$MANIFEST"; then
    echo "商店版清单过滤失败，仍残留系统级权限声明" >&2
    exit 1
  fi
fi

# ---- BuildFlags：商店版生成一份 false 副本，源码那份始终是 self 真源 ----
if [ "$FLAVOR" = "store" ]; then
  mkdir -p "$OUT/gen/com/az3/reactorwall"
  sed 's/static final boolean ENABLE_SYSTEM_AUDIO = true;/static final boolean ENABLE_SYSTEM_AUDIO = false;/' \
    "$SRC/java/com/az3/reactorwall/BuildFlags.java" > "$OUT/gen/com/az3/reactorwall/BuildFlags.java"
  if ! grep -q "ENABLE_SYSTEM_AUDIO = false" "$OUT/gen/com/az3/reactorwall/BuildFlags.java"; then
    echo "BuildFlags 改写失败：源码里那行的写法变了？" >&2
    exit 1
  fi
fi

echo "==> aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res.zip"

echo "==> aapt2 link ($FLAVOR)"
LINK_ARGS=(
  link -o "$OUT/base.apk"
  -I "$PLATFORM"
  --manifest "$MANIFEST"
  --java "$OUT/gen"
  --min-sdk-version 29
  --target-sdk-version 34
  --version-code "$VER_CODE"
  --version-name "$VER_NAME"
)
if [ "$FLAVOR" = "store" ]; then
  # 包名换成商店包名，但 R 类仍生成在 com.az3.reactorwall 下（源码包名不动，
  # 相当于 Gradle 里 applicationId != namespace 的做法），组件用全限定名声明，不受影响。
  LINK_ARGS+=(--rename-manifest-package "$PKG" --custom-package com.az3.reactorwall)
fi
"$BT/aapt2" "${LINK_ARGS[@]}" "$OUT/res.zip"

echo "==> javac"
find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
if [ "$FLAVOR" = "store" ]; then
  # 源码那份 BuildFlags（true）与 gen 里的副本（false）是同一个类，必须排除前者
  grep -v "^$SRC/java/com/az3/reactorwall/BuildFlags.java$" "$OUT/sources.txt" > "$OUT/sources.store.txt"
  mv "$OUT/sources.store.txt" "$OUT/sources.txt"
fi
"$JAVAC" --release 11 -encoding UTF-8 -nowarn \
  -cp "$PLATFORM" -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> d8"
"$BT/d8" --lib "$PLATFORM" --min-api 29 --release \
  --output "$OUT/dex" $(find "$OUT/classes" -name '*.class' | tr '\n' ' ')

echo "==> 打包 dex"
cp "$OUT/dex/classes.dex" "$OUT/classes.dex"
( cd "$OUT" && zip -q -u base.apk classes.dex )

echo "==> zipalign"
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

# ---- 签名口令：从 keystore/signing.properties 读 ----
# 仓库里不放明文口令（口令在每次签名时都会出现在命令行里，写进源码等于公开）。
# 文件格式只有一行：KS_PASS=你的口令。keystore/ 整个目录都在 .gitignore 里。
SIGN_PROPS="$ROOT/keystore/signing.properties"
if [ -f "$SIGN_PROPS" ]; then
  KS_PASS=$(sed -n 's/^KS_PASS=//p' "$SIGN_PROPS" | head -1)
fi
if [ -z "${KS_PASS:-}" ]; then
  # 只有「连 keystore 都还没有」时才随机造一个口令，否则用户已有的包会被换签名（等于逼人重装）
  if [ -f "$ROOT/keystore/reactor.jks" ] || [ -f "$ROOT/keystore/store.jks" ]; then
    echo "已有 keystore 但缺少口令：请在 keystore/signing.properties 写一行 KS_PASS=你的口令" >&2
    exit 1
  fi
  mkdir -p "$ROOT/keystore"
  KS_PASS=$(LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 20)
  printf 'KS_PASS=%s\n' "$KS_PASS" > "$SIGN_PROPS"
  chmod 600 "$SIGN_PROPS" 2>/dev/null || true
  echo "==> 已生成随机签名口令，写入 keystore/signing.properties（不进仓库）"
fi

# ---- 签名：自用版与商店版各用一套 keystore，不能混 ----
if [ "$FLAVOR" = "store" ]; then
  KS="$ROOT/keystore/store.jks"; KS_ALIAS="store"
  if [ ! -f "$KS" ]; then
    echo "==> 首次生成商店签名证书（正式发布请换成你自己备份好的 keystore）"
    mkdir -p "$ROOT/keystore"
    "$KEYTOOL" -genkeypair -v -keystore "$KS" -alias "$KS_ALIAS" \
      -storepass "$KS_PASS" -keypass "$KS_PASS" \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=ReactorWall, OU=Store, O=ReactorWall, C=CN" >/dev/null 2>&1
  fi
else
  KS="$ROOT/keystore/reactor.jks"; KS_ALIAS="reactor"
  if [ ! -f "$KS" ]; then
    echo "==> 生成签名证书"
    mkdir -p "$ROOT/keystore"
    "$KEYTOOL" -genkeypair -v -keystore "$KS" -alias "$KS_ALIAS" \
      -storepass "$KS_PASS" -keypass "$KS_PASS" \
      -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=AZ3, OU=ReactorWall, O=AZ3, L=Maoming, C=CN" >/dev/null 2>&1
  fi
fi

echo "==> apksigner"
"$BT/apksigner" sign \
  --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$APK" "$OUT/aligned.apk"

"$BT/apksigner" verify "$APK"

# 打印实际打进去的包名与权限，避免"以为删了其实还在"
echo "==> 清单核对"
"$BT/aapt2" dump packagename "$APK"
"$BT/aapt2" dump permissions "$APK" | sed 's/^/    /'

echo "==> 完成: $APK"
ls -lh "$APK"