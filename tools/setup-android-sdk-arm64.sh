#!/bin/bash
# 在 ARM64 Linux 上装好 Android SDK 并让构建链可用。
# 背景：官方 build-tools 的 aapt2/aapt/zipalign 只有 x86-64 二进制，
#      在 aarch64 上会静默失败（无输出、无报错），必须用 qemu 转译。
# 幂等：可重复执行。
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
CT_VERSION="11076708"   # cmdline-tools
QEMU="/usr/bin/qemu-x86_64-static"

echo "==> 1/4 检查 qemu-user"
if [ ! -x "$QEMU" ]; then
  echo "缺少 $QEMU，请先: apt-get install -y qemu-user-static" >&2
  exit 1
fi

echo "==> 2/4 安装 cmdline-tools 到 $SDK"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$SDK/cmdline-tools" /tmp/ct-dl
  curl -sSL -o /tmp/ct-dl/ct.zip \
    "https://dl.google.com/android/repository/commandlinetools-linux-${CT_VERSION}_latest.zip"
  rm -rf /tmp/ct-dl/x && unzip -q /tmp/ct-dl/ct.zip -d /tmp/ct-dl/x
  rm -rf "$SDK/cmdline-tools/latest"
  mv /tmp/ct-dl/x/cmdline-tools "$SDK/cmdline-tools/latest"
fi

echo "==> 3/4 安装 platform / build-tools"
export ANDROID_HOME="$SDK"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk-arm64}"
yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1 || true
"$SDK/cmdline-tools/latest/bin/sdkmanager" --install \
  "platforms;android-34" "build-tools;34.0.0" "platform-tools"

echo "==> 4/4 给 x86-64 二进制打 qemu shim"
BD="$SDK/build-tools/34.0.0"
mkdir -p "$BD/.x86_64-orig"
for t in aapt2 aapt zipalign; do
  [ -f "$BD/$t" ] || continue
  # 已经是 shim 就跳过（避免把 shim 当成原始二进制备份）
  if head -c 2 "$BD/$t" 2>/dev/null | grep -q '#!'; then :; else
    cp -p "$BD/$t" "$BD/.x86_64-orig/$t"
  fi
  cat > "$BD/$t" <<EOF
#!/bin/bash
# ARM64 shim: 真实的 x86-64 二进制在 .x86_64-orig/
exec $QEMU $BD/.x86_64-orig/$t "\$@"
EOF
  chmod +x "$BD/$t"
done

echo
echo "完成。生成 $BD shim 如下："
for t in aapt2 aapt zipalign; do printf '  %-9s ' "$t"; "$BD/$t" version 2>&1 | head -1; done
echo
echo "项目侧只需 local.properties:  sdk.dir=$SDK"
