# 在 ARM64 Linux 上构建 APK

本项目原来的构建依赖一个有 `ANDROID_HOME` 的机器，换机后会失败。
本文记录在**纯 ARM64 主机**上打通构建链所需的全部步骤。

## 一句话结论

Android SDK 的 `build-tools` 里 `aapt2` / `aapt` / `zipalign` **只有 x86-64 二进制**，
在 aarch64 上会**静默失败**（不报错、不输出、退出码却是 0），
所以必须用 `qemu-x86_64-static` 转译。SDK 其余部分（Java 写的 `sdkmanager`、`d8`、`apksigner`）
在 ARM64 上原生可用。

## 症状对照

| 现象 | 真实原因 |
|---|---|
| `SDK location not found` | 没有 `local.properties`，或 `ANDROID_HOME` 指向不存在的路径 |
| `sdkmanager` 能跑，但资源处理阶段莫名失败 | `aapt2` 是 x86-64，QEMU 未接管 |
| `./gradlew` 卡在 `Downloading gradle-8.7-bin.zip ... timeout (10000ms)` | wrapper 要联网校验发行版；改用系统已装的 Gradle，或做本地符号链接 |
| R8/dex 阶段进程被杀 | 内存不足，见 `gradle.properties` 里的 `org.gradle.jvmargs` |

## 步骤

### 1. 装 SDK + 打 shim

```bash
sudo apt-get install -y qemu-user-static   # 若尚未安装
bash tools/setup-android-sdk-arm64.sh
```

脚本是幂等的：装 cmdline-tools → 接受 license → 装 `platforms;android-34`
`build-tools;34.0.0` `platform-tools` → 把三个 x86-64 二进制换成 qemu shim
（原文件备份在 `build-tools/34.0.0/.x86_64-orig/`）。

### 2. 告诉 Gradle SDK 在哪

`local.properties`（**已在 .gitignore 中，不会入库**）：

```properties
sdk.dir=/opt/android-sdk
```

### 3. 构建

```bash
./gradlew assembleRelease     # 产出 app/build/outputs/apk/release/app-release.apk
./gradlew assembleDebug       # 产出 app/build/outputs/apk/debug/app-debug.apk
```

## 为什么 shim 是必须的（验证方式）

```bash
BT=/opt/android-sdk/build-tools/34.0.0
file $BT/aapt2                # -> ELF 64-bit x86-64
$BT/aapt2 version             # x86-64 原生跑：无输出（静默失败！）
$BT/aapt2 version             # 装 shim 后：Android Asset Packaging Tool (aapt) 2.19-...
```

## gradlew 的坑

`gradle-wrapper.properties` 指向 `services.gradle.org` 的 zip，网络受限时会
`timeout (10000ms)`。两条出路，任选其一：

- **直接用系统 Gradle**：`/opt/gradle/gradle-8.7/bin/gradle assembleRelease`
- **让 wrapper 复用本地 Gradle**（本项目当前采用）：
  `~/.gradle/wrapper/dists/gradle-8.7-bin/<hash>/` 下建一个指向
  `/opt/gradle/gradle-8.7` 的 `gradle-8.7` 符号链接，并补一个空的
  `gradle-8.7-bin.zip.ok` 标记文件。

## 验证产物

```bash
BT=/opt/android-sdk/build-tools/34.0.0
$BT/aapt2 dump badging app/build/outputs/apk/release/app-release.apk | head -2
$BT/zipalign -c 4 app/build/outputs/apk/release/app-release.apk   # 无输出 = 通过
$BT/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

release 应显示 `CN=MoodDiary`（正式签名），debug 才显示 `CN=Android Debug`。
若 release 显示 Debug 签名，说明 `keystore.properties` 没被读到。

## 已知限制

### QEMU 下 aapt2 守护进程收尾慢（无害）

构建日志里可能出现：

```
AAPT2 34.0.0 Daemon #0 Failed to shutdown within timeout
java.util.concurrent.TimeoutException: ... Failed to shut down within 30 seconds. Forcing shutdown
```

**这不是构建失败。** 真实原因是 x86-64 的 `aapt2` 经 QEMU 转译后，
退出握手慢于 Gradle 给的 30 秒。Gradle 会强制杀掉该进程并继续，
最终仍 `BUILD SUCCESSFUL`。只要结尾不是 `BUILD FAILED` 就不用管。

### 构建耗时

- 首次/全量（`clean` 后）：**约 20–25 分钟**（QEMU 转译 + Kotlin/kapt 编译是瓶颈）
- 增量：几分钟

不要因为「跑了几分钟没动静」就判定卡死——期间 `ps aux | grep gradle` 有进程、
CPU 占用高就是正常的。

### 无法在本机运行 App

- **没有 `/dev/kvm`**，安卓模拟器跑不起来；`adb devices` 为空。
  验证只能靠单元测试 + 构建产物，或把 APK 拷到真机安装。
- 官方 Flutter **没有 Linux ARM64 发行版**（只有 x64），与本项目无关。
- 磁盘占用：SDK 约 1.5GB，加上 Gradle 缓存建议留 ≥5GB 余量。
