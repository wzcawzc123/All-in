#!/bin/sh
# 打 Windows 发行包（在 Linux/ARM64 构建机上交叉打包）。
#
# 产出 desktop/build/dist/AllIn-Desktop-<version>/ 目录树：
#   AllIn.bat           启动器（Windows 上双击即用，无控制台窗口）
#   allin.ico           桌面/任务栏图标
#   app/                网关 jar、依赖与 Chromium 原生库
#   README.txt
#   jre/                精简 JRE（--with-jre 时）
#
# 关键点：app/ 里会预置 jcef-natives-windows-amd64.jar，JCEF 启动时直接从
# classpath 解包，首次运行不需要联网下载 171MB。
#
# 用法：sh desktop/packaging/build-windows.sh [--with-jre]
set -eu

WITH_JRE=0
WITH_INSTALLER=0
for arg in "$@"; do
  case "$arg" in
    --with-jre) WITH_JRE=1 ;;
    --installer) WITH_INSTALLER=1 ;;
  esac
done

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
DIST="$ROOT/desktop/build/dist"
VERSION=$(grep -oE "versionName '[^']+'" "$ROOT/app/build.gradle" | head -1 | cut -d"'" -f2)
NAME="AllIn-Desktop-${VERSION:-dev}"
OUT="$DIST/$NAME"

echo "==> desktop dist: $OUT"
cd "$ROOT"

./gradlew :desktop:installDist :desktop:stageWindowsNatives --console=plain -q

rm -rf "$OUT"
mkdir -p "$OUT/app"
cp desktop/build/install/desktop/lib/*.jar "$OUT/app/"
cp desktop/build/windows-natives/*.jar "$OUT/app/" 2>/dev/null || true
cp desktop/src/main/resources/allin.ico "$OUT/"

# assets 已打进 desktop.jar（dashboard.html 等从 classpath 读取），不需要单独目录。

cat > "$OUT/AllIn.bat" <<'BAT'
@echo off
setlocal
set "APP_DIR=%~dp0"
if exist "%APP_DIR%jre\bin\javaw.exe" (
  set "JAVA=%APP_DIR%jre\bin\javaw.exe"
) else (
  set "JAVA=javaw.exe"
)
start "" "%JAVA%" -Xmx1024m -Dallin.desktop=1 -cp "%APP_DIR%app\*" com.gaeul.allin.DesktopMain --data-dir "%APPDATA%\All In"
endlocal
BAT

cat > "$OUT/README.txt" <<'TXT'
All In Desktop
==============

启动方式：安装版用桌面快捷方式 "All In"；便携版双击 AllIn.bat。
首次启动会在 %APPDATA%\All In 下建立数据目录，面板窗口自动打开；
关闭窗口后网关继续在托盘运行，双击托盘图标恢复。

开机自启：托盘菜单里可开关，或命令行 --autostart on|off|status。

- 换数据目录：编辑 AllIn.bat 里的 --data-dir
- 只给本机用：面板 → 设置，或在 config.json 里设 server.loopbackOnly=true
- 日志：%APPDATA%\All In\logs\desktop.log
- 卸载：删除本文件夹与 %APPDATA%\All In 即可，不写注册表
TXT

if [ "$WITH_JRE" = "1" ]; then
  echo "==> bundling JRE (Temurin 21, ~47MB)"
  JRE_ZIP="$DIST/temurin-jre21-win-x64.zip"
  if [ ! -f "$JRE_ZIP" ]; then
    URL=$(curl -s 'https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jre&os=windows&vendor=eclipse' \
      | python3 -c 'import json,sys;print(json.load(sys.stdin)[0]["binary"]["package"]["link"])')
    echo "    $URL"
    curl -fL --retry 3 -o "$JRE_ZIP" "$URL"
  fi
  rm -rf "$OUT/jre" "$DIST/jre-tmp"
  mkdir -p "$DIST/jre-tmp"
  unzip -q -o "$JRE_ZIP" -d "$DIST/jre-tmp"
  mv "$DIST/jre-tmp"/* "$OUT/jre"
  rmdir "$DIST/jre-tmp"
fi

echo "==> done:"
du -sh "$OUT"
ls "$OUT"

# 可选：同时产出 Windows 安装器（需要 makensis，Linux 可交叉编译）
if [ "$WITH_INSTALLER" = "1" ]; then
  if ! command -v makensis >/dev/null 2>&1; then
    echo "!! 未找到 makensis，跳过安装器（apt-get install nsis）"
  else
    echo "==> building installer"
    makensis -V2 \
      -DVERSION="$VERSION" \
      -DSRCDIR="$OUT" \
      -DICONFILE="$OUT/allin.ico" \
      -DINSTALLER_OUT="$DIST/AllIn-Desktop-${VERSION}-Setup.exe" \
      "$ROOT/desktop/packaging/installer.nsi"
    ls -lh "$DIST/AllIn-Desktop-${VERSION}-Setup.exe"
  fi
fi
