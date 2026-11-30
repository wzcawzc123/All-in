; All In 桌面版 Windows 安装器（NSIS 3，可用 Linux 上的 makensis 交叉编译）
;
; 产出：AllIn-Desktop-<version>-Setup.exe
; 装到用户目录（无需管理员）；快捷方式直接指向 javaw.exe，启动不弹控制台；
; 图标用打包进来的 allin.ico；可选开机自启；卸载保留数据目录。

!ifndef VERSION
  !define VERSION "dev"
!endif
!ifndef SRCDIR
  !error "需要 -DSRCDIR=<dist 目录>"
!endif
!ifndef ICONFILE
  !define ICONFILE "${SRCDIR}\allin.ico"
!endif
!ifndef INSTALLER_OUT
  !define INSTALLER_OUT "AllIn-Desktop-Setup.exe"
!endif

Unicode true
SetCompressor /SOLID lzma

Name "All In Desktop"
OutFile "${INSTALLER_OUT}"
InstallDir "$LOCALAPPDATA\All In Desktop"
RequestExecutionLevel user
Icon "${ICONFILE}"
UninstallIcon "${ICONFILE}"

VIProductVersion "1.0.0.0"
VIAddVersionKey "ProductName" "All In Desktop"
VIAddVersionKey "FileDescription" "All In Desktop 安装程序"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "是你吗薰儿"

Page directory
Page instfiles

UninstPage uninstConfirm
UninstPage instfiles


Section "All In Desktop" SecMain
  SetOutPath "$INSTDIR"
  File /r "${SRCDIR}\*.*"

  CreateShortCut "$DESKTOP\All In.lnk" "$INSTDIR\jre\bin\javaw.exe" '-Xmx1024m -cp "$INSTDIR\app\*" com.gaeul.allin.DesktopMain --data-dir "$APPDATA\All In"' "$INSTDIR\allin.ico" 0 SW_SHOWNORMAL "" "All In 网关"

  CreateDirectory "$SMPROGRAMS\All In"
  CreateShortCut "$SMPROGRAMS\All In\All In.lnk" "$INSTDIR\jre\bin\javaw.exe" '-Xmx1024m -cp "$INSTDIR\app\*" com.gaeul.allin.DesktopMain --data-dir "$APPDATA\All In"' "$INSTDIR\allin.ico" 0
  CreateShortCut "$SMPROGRAMS\All In\卸载 All In.lnk" "$INSTDIR\Uninstall.exe"

  WriteUninstaller "$INSTDIR\Uninstall.exe"

  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "DisplayName" "All In Desktop"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "DisplayIcon" "$INSTDIR\allin.ico"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "UninstallString" "$INSTDIR\Uninstall.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "InstallLocation" "$INSTDIR"
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop" "NoRepair" 1
SectionEnd

Section "开机自启（登录 Windows 后自动运行网关）" SecAutostart
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "AllInDesktop" '"$INSTDIR\jre\bin\javaw.exe" -Xmx1024m -cp "$INSTDIR\app\*" com.gaeul.allin.DesktopMain --data-dir "$APPDATA\All In"' 
SectionEnd

Section "Uninstall"
  Delete "$DESKTOP\All In.lnk"
  Delete "$SMPROGRAMS\All In\All In.lnk"
  Delete "$SMPROGRAMS\All In\卸载 All In.lnk"
  RMDir "$SMPROGRAMS\All In"

  ; 卸载不动 %APPDATA%\All In：里面是账号与用量账本，由用户自行决定是否删除。
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "AllInDesktop"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AllInDesktop"

  RMDir /r "$INSTDIR"
SectionEnd
