# AGENTS.md —— 心情日记（Mood Diary）

给未来在这个仓库工作的 AI / 开发者的长期记忆。**每次改动前先读本文件**，
尤其是「构建环境」一节：这台机器是 ARM64，构建链有非标准改动，不知道就会踩坑。

---

## 一、项目是什么

按小时记录心情的 Android 应用：日历热力图 + 24 小时心情记录 + 情绪统计 + 每小时提醒。

- **当前版本**：versionCode 100 / versionName 4.12.0
- **包名**：`com.mooddiary.app`
- **技术栈**：Kotlin 1.9.24 · Jetpack Compose（BOM 2024.06.00）· Material 3 ·
  Room 2.6.1 · AlarmManager 精确闹钟 · AGP 8.4.2 · Gradle 8.7
- **SDK**：minSdk 24 / targetSdk 34 / compileSdk 34，core library desugaring 支持 java.time

### 源码结构

```
app/src/main/java/com/mooddiary/app/
    MainActivity.kt      # 数据层（实体/DAO/数据库/仓库）+ 主体 Compose UI
    Settings.kt          # 设置项定义、读写与心情标签持久化
    SettingsPage.kt      # 设置页 UI（含心情标签管理）
    Reminder.kt          # 每小时提醒：开关、通知渠道、精确闹钟调度
    ReminderReceiver.kt  # 提醒广播：整点、开机、应用更新、通知内快速记录
    icons/ExtraIcons.kt  # 额外图标
app/src/test/            # 数据层回归测试（纯 JVM，用内存 FakeMoodStore）
app/schemas/             # Room schema 导出（当前 v3），用于迁移审查
tools/                   # 构建/图标辅助脚本
docs/                    # 各版本 review / verify 记录
```

---

## 二、构建环境（关键，会踩坑）

### 事实：这台机器是 ARM64（aarch64），且已在此打通构建链

官方 Android SDK 的 `build-tools` 里 **`aapt2` / `aapt` / `zipalign` 只有 x86-64 二进制**，
在 aarch64 上会**静默失败**（不报错、不输出、退出码却是 0）——这是本项目历史上
「构建莫名失败」的根因，也解释了 `~/.gradle/gradle.properties` 里那条
`android.aapt2FromMavenOverride` 的由来。

**现状（已修复，勿重复排查）**：

| 项 | 值 |
|---|---|
| SDK 位置 | `/opt/android-sdk`（platform-34、build-tools 34.0.0、platform-tools） |
| SDK 指向 | `local.properties` 里的 `sdk.dir=/opt/android-sdk`（该文件已被 .gitignore，不入库） |
| aapt2 等 | build-tools 下的三个二进制已替换为 **qemu-x86_64-static shim**，原文件备份在 `build-tools/34.0.0/.x86_64-orig/` |
| Gradle | 系统装的 `/opt/gradle/gradle-8.7`；`./gradlew` 已通过 wrapper dists 符号链接复用本地 Gradle（无需联网） |

### 构建命令

```bash
./gradlew assembleRelease     # 产物：app/build/outputs/apk/release/app-release.apk
./gradlew assembleDebug       # 产物：app/build/outputs/apk/debug/app-debug.apk
./gradlew test                # 纯 JVM 数据层回归测试（不需要 SDK）
```

### 必须知道的四个坑

1. **全量构建要 20–25 分钟**。QEMU 转译 + Kotlin/kapt 编译是瓶颈。
   别因为「跑了几分钟没动静」就判定卡死——用 `ps aux | grep gradle` 确认有进程、CPU 高即可。
2. **日志里出现这段不是错误**：
   ```
   AAPT2 34.0.0 Daemon #0 Failed to shutdown within timeout
   java.util.concurrent.TimeoutException: ... Forcing shutdown
   ```
   QEMU 下 aapt2 退出握手慢于 Gradle 给的 30 秒，Gradle 强杀后继续。
   只看结尾有没有 `BUILD FAILED`。
3. **重新装环境**跑幂等脚本 `bash tools/setup-android-sdk-arm64.sh`
   （需先有 `qemu-user-static`）。详见 `tools/build-on-arm64.md`。
4. **`ANDROID_HOME=/opt/android-sdk` 现在是对的**，但历史上曾指向不存在的路径。
   若出现 `SDK location not found`，先查 `local.properties` 和该目录是否真的存在。

### 本机无法运行 App

**没有 `/dev/kvm`**，安卓模拟器起不来，`adb devices` 为空。
验证只能靠单元测试 + 构建产物，或把 APK 拷到真机安装。

---

## 三、发版与签名

- 签名凭据**不在版本库**，从仓库根的 `keystore.properties`（已 gitignore）或同名环境变量读取。
  未配置时 release **仍可构建**，只是产物未签名。
- 验证签名：
  ```bash
  /opt/android-sdk/build-tools/34.0.0/apksigner verify --print-certs \
    app/build/outputs/apk/release/app-release.apk
  ```
  release 应显示 `CN=MoodDiary`；若显示 `CN=Android Debug`，说明 keystore 没读到。
- **升级前提**：v1.4.0 换过签名（旧密钥曾在仓库明文公开，已作废）。
  同签名版本之间才能覆盖升级。
- 发版会 bump `app/build.gradle.kts` 里的 `versionCode` / `versionName`，
  提交信息用 `chore(release): bump to x.y.z`。

---

## 四、硬约束（改代码时必须遵守）

1. **数据库不可破坏性迁移**。Room 当前 schema v3；任何版本升级**必须显式提供 Migration**，
   绝不能用 fallbackToDestructiveMigration。`app/schemas/` 下的导出用于迁移审查。
2. **`mood_entries` 以 `(date, hour)` 为唯一键**，一天最多 24 条。
   编辑记录若目标时段被占用，必须提示用户选择是否覆盖，**不能静默丢数据**。
3. **提醒不要改回 WorkManager 周期任务或 `setRepeating`**。
   两者在 Doze 下会被推迟、被国产 ROM 电池优化拦截。
   现在的方案是 AlarmManager **链式一次性闹钟**（`setAlarmClock` 优先）。
   注意：**同一个 PendingIntent 只能保留一个调度**，排程顺序写错会让精确闹钟被覆盖——
   这是历史上「通知不响」的根因。
4. **删除心情标签时不能让历史记录丢数据**，要回退到相近心情。
5. 中文界面；注释和提交信息用中文（提交信息沿用
   `feat(scope):` / `fix(scope):` / `style(scope):` / `chore(release):` 风格）。
6. `.gitignore` 已排除：`local.properties`、`keystore.properties`、`*.keystore`、`*.jks`、
   `*.apk`、`*.aab`、`**/build/`。**切勿把密钥或 APK 提交进仓库。**

---

## 五、验证习惯

- 改数据层逻辑 → 跑 `./gradlew test`（`app/src/test/` 下有 6 个测试文件、共 8 个测试类、
  55 个用例，覆盖仓库、统计、静默时段、排程、心情编解码/回退/修复、日历填充；实测全绿）
- 改 UI → 本机**看不到效果**（无模拟器），必须构建出 APK 由用户装到真机验证；
  或至少保证 `assembleDebug` 通过
- 改完记得清理构建产物对 git 的影响：`git status` 应保持干净
