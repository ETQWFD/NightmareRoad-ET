Unicode true
!include "MUI2.nsh"
!include "FileFunc.nsh"

!define APP_NAME "NIGTM"
!define APP_VER "4.0.1"
!define APP_PUB "ETQWFD"
!define APP_EXE "NIGTM.exe"

Name "${APP_NAME} Desktop ${APP_VER}"
OutFile "dist/NIGTM-Desktop-Setup-4.0.1.exe"
InstallDir "$PROGRAMFILES64\NIGTM"
InstallDirRegKey HKLM "Software\NIGTM" "InstallDir"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
SetCompressorDictSize 64
BrandingText "NIGTM · 本地 AI 绘画桌面版"
Icon "assets/app.ico"
UninstallIcon "assets/app.ico"
VIProductVersion "4.0.1.1"
VIAddVersionKey "ProductName" "NIGTM"
VIAddVersionKey "CompanyName" "${APP_PUB}"
VIAddVersionKey "FileDescription" "NIGTM Desktop Setup"
VIAddVersionKey "FileVersion" "4.0.1.1"
VIAddVersionKey "ProductVersion" "4.0.1"

!define MUI_ABORTWARNING
!define MUI_ICON "assets/app.ico"
!define MUI_UNICON "assets/app.ico"
!define MUI_HEADERIMAGE
!define MUI_HEADERIMAGE_BITMAP "assets/header.bmp"
!define MUI_WELCOMEPAGE_TITLE "NIGTM 桌面版"
!define MUI_WELCOMEPAGE_TEXT "把手机版 NIGTM 的一整套界面与本地出图能力搬到电脑。$\r$\n$\r$\n· 自带 CPU 推理引擎与 Java 运行时$\r$\n· 无需模拟器，原生 Windows 窗口$\r$\n· 模型按需下载，图片社区秒开"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\NIGTM.exe"
!define MUI_FINISHPAGE_RUN_TEXT "立即启动 NIGTM"
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "SimpChinese"
!insertmacro MUI_LANGUAGE "English"

Section "NIGTM" SEC_MAIN
  SetOutPath "$INSTDIR"
  File /r "dist\stage\*.*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"

  CreateDirectory "$SMPROGRAMS\NIGTM"
  CreateShortcut "$SMPROGRAMS\NIGTM\NIGTM.lnk" "$INSTDIR\NIGTM.exe" "" "$INSTDIR\NIGTM.exe" 0
  CreateShortcut "$SMPROGRAMS\NIGTM\卸载 NIGTM.lnk" "$INSTDIR\Uninstall.exe"
  CreateShortcut "$DESKTOP\NIGTM.lnk" "$INSTDIR\NIGTM.exe" "" "$INSTDIR\NIGTM.exe" 0

  WriteRegStr HKLM "Software\NIGTM" "InstallDir" "$INSTDIR"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "DisplayName" "NIGTM Desktop"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "DisplayVersion" "${APP_VER}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "Publisher" "${APP_PUB}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "DisplayIcon" "$INSTDIR\NIGTM.exe"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "UninstallString" "$INSTDIR\Uninstall.exe"
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "NoModify" 1
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM" "EstimatedSize" "$0"
SectionEnd

Section "Uninstall"
  Delete "$DESKTOP\NIGTM.lnk"
  Delete "$SMPROGRAMS\NIGTM\NIGTM.lnk"
  Delete "$SMPROGRAMS\NIGTM\卸载 NIGTM.lnk"
  RMDir "$SMPROGRAMS\NIGTM"
  RMDir /r "$INSTDIR"
  DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\NIGTM"
  DeleteRegKey HKLM "Software\NIGTM"
SectionEnd
