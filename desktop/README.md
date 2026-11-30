# All In 桌面版（Windows）

把手机里的网关搬到 Windows PC：同一套 `GatewayServer` 核心，面板原样复用，桌面端只补
壳层。**Android App 完全不受影响**——桌面端在独立 Gradle 模块 `:desktop` 里，通过构建期
复制源码 + 排除 Android 专用类来实现复用，不改 `app/` 的任何一行。

## 为什么是这套方案

面板 `dashboard.html` 是 1.1MB 的单页应用，用了 159 处可选链 `?.`、383 处 async/await。
这决定了图形壳的选型：

| 方案 | 结论 |
| --- | --- |
| JavaFX WebView | **不可用**：内置 WebKit 版本太老，解析 `?.` 直接语法错误，整页白屏 |
| WebView2 | **不可用**：Java 侧没有可用的绑定库（Maven Central 上只有 Flutter/Android 的 aar） |
| 系统浏览器 `--app` 窗口 | 可用（作为**降级**路径），但窗口属于浏览器进程，托盘/单实例不好管 |
| **JCEF（内嵌 Chromium）** | **采用**：真 Chromium 152，面板 100% 正常；代价是原生库 171MB |

## 结构

```
desktop/
├── build.gradle                     # 复制 app 源码（排除 Android 壳）+ 编译桌面壳
├── packaging/build-windows.sh       # 交叉打 Windows 发行包
└── src/main/java/
    ├── android/                     # Android API 最小实现（仅网关核心用到的那几个）
    │   ├── content/Context.java             getFilesDir / getAssets
    │   ├── content/res/AssetManager.java    classpath 资源读取
    │   ├── content/pm/ApplicationInfo.java  uid 占位
    │   ├── os/Build.java                    MODEL / SDK_INT / SUPPORTED_ABIS
    │   ├── system/Os.java, OsConstants.java 占位（调用点都有 isAndroidRuntime 守卫）
    │   ├── util/Log.java, Base64.java       真实实现
    │   └── annotation/TargetApi.java
    ├── com/gaeul/allin/             # 同名替换件 + 桌面壳
    │   ├── GatewayService.java              Android 前台 Service → 静态状态持有
    │   ├── KeepAliveScheduler.java          AlarmManager 自检 → 恒返回"桌面模式"
    │   ├── PermissionCenter.java            系统权限中心 → 不适用
    │   ├── DoubaoCheckinPage.java           Android WebView 签到 → 明确报不可用
    │   ├── DesktopMain.java                 入口：数据目录 / 单实例 / 起网关 / 开窗口
    │   ├── DesktopContext.java              Context 实现（%APPDATA%\All In\data）
    │   ├── DesktopWindow.java               JCEF 窗口 + 系统浏览器降级
    │   ├── SystemTraySupport.java           托盘常驻，关窗不退
    │   ├── IconSupport.java                 窗口/托盘图标
    │   └── SmokeMain.java                   无头冒烟测试（--smoke，不打进交互流程）
    └── resources/                   # 桌面图标（icon-256/64/32.png, allin.ico, icon.png）
```

## 构建与发行

```sh
# 只编译
./gradlew :desktop:compileJava

# 无头启动（CI/服务器场景，只跑网关）
java -cp "desktop/build/install/desktop/lib/*" com.gaeul.allin.DesktopMain --headless

# 打 Windows 发行包 + 安装器（含 JRE，免安装环境）
sh desktop/packaging/build-windows.sh --with-jre --installer
# → desktop/build/dist/AllIn-Desktop-<version>-Setup.exe   安装器（约 216MB）
# → desktop/build/dist/AllIn-Desktop-<version>/           便携目录（约 334MB）
```

安装器（NSIS，Linux 上用 makensis 交叉编译）：
- 装到 `%LOCALAPPDATA%\All In Desktop`，**不需要管理员**
- 桌面与开始菜单快捷方式直接指向 `javaw.exe`，启动不弹控制台；图标用桌面版 `allin.ico`
- 可选"开机自启"（写 HKCU Run）；卸载时清掉自启项与安装目录，
  **保留** `%APPDATA%\All In` 数据（账号与用量账本，由用户自行决定删不删）

## 开机自启

```sh
javaw -cp "app\*" com.gaeul.allin.DesktopMain --autostart on     # 开
javaw -cp "app\*" com.gaeul.allin.DesktopMain --autostart off    # 关
javaw -cp "app\*" com.gaeul.allin.DesktopMain --autostart status # 查
```

实现是 `reg.exe` 写 `HKCU\...\Run`（注册表路径见 DesktopAutostart），
写入后回读确认，失败如实报 false 不假装成功。托盘菜单里也有开关。
仅 Windows；Linux/macOS 返回"当前平台不支持"。

发行包里的 Windows Chromium 原生库（`jcef-natives-windows-amd64`，164MB）会预置进 `app/`，
JCEF 启动时直接从 classpath 解包——**首次运行不联网下载**。已验证：classpath 有这个 jar 时，
JCEF 日志只出现 `EXTRACTING`，不出现 `DOWNLOADING`。

## 数据与行为

- 数据目录：`%APPDATA%\All In`（`--data-dir` 可改），与手机端同构：`config.json`、
  `gateway-management-credential`、`usage/`、`logs/desktop.log`
- 端口 3425，监听策略沿用配置（`server.loopbackOnly` 等），与手机端一致
- 管理授权：桌面窗口没有原生桥，用 `#manage=<口令>` URL 片段传（与"复制管理链接"同路径）
- 单实例：`instance.lock` 文件锁；第二个实例只唤起面板
- 关窗 = 缩到托盘，网关继续跑；托盘菜单"退出"才停网关
- 桌面版功能边界：豆包网页签到需要 Android WebView，桌面端明确报不可用；权限中心、
  AlarmManager 自检等 Android 专属能力在面板上显示为空/不适用

## 已知限制

- 在受限容器（如 Android chroot）里 CEF 浏览器子进程会 `exit code 28`，无法验证渲染；
  正常的 Windows 桌面环境不受此影响
- JCEF 需要 JDK 带 `libjawt`；若用无头 JDK（部分 Linux 发行版的 headless 包）会降级到
  系统浏览器 `--app` 窗口
- 托盘图标在部分精简 Windows 环境不可用，此时关窗即退出（代码已按此降级）
