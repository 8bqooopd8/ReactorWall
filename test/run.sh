#!/usr/bin/env bash
# Fft 回归网：逐位对比（必须 0 差异）+ 微基准（信息性输出）。
# 只依赖 JDK，不需要 Android SDK，可在任何机器上跑。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JDK=${JAVA_HOME:-$HOME/toolchain/jdk}
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

"$JDK/bin/javac" -encoding UTF-8 -d "$OUT" \
  "$ROOT/app/src/main/java/com/az3/reactorwall/Fft.java" \
  "$ROOT/test/java/com/az3/reactorwall/FftRef.java" \
  "$ROOT/test/java/com/az3/reactorwall/FftGoldenTest.java" \
  "$ROOT/test/java/com/az3/reactorwall/FftBench.java" \
  "$ROOT/test/java/com/az3/reactorwall/FftSoak.java"

echo "==> 逐位对比"
"$JDK/bin/java" -cp "$OUT" com.az3.reactorwall.FftGoldenTest
echo "==> 微基准"
"$JDK/bin/java" -cp "$OUT" com.az3.reactorwall.FftBench

echo "==> 运行时分配与长跑"
"$JDK/bin/java" -cp "$OUT" com.az3.reactorwall.FftSoak
