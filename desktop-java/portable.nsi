Unicode true
Name "NIGTM Portable"
OutFile "dist/NIGTM-Desktop-4.0.1-Portable.exe"
InstallDir "$LOCALAPPDATA\NIGTM\app"
RequestExecutionLevel user
SilentInstall silent
AutoCloseWindow true
ShowInstDetails nevershow
SetCompressor /SOLID lzma
SetCompressorDictSize 64
Icon "assets/app.ico"
VIProductVersion "4.0.1.1"
VIAddVersionKey "ProductName" "NIGTM"
VIAddVersionKey "FileDescription" "NIGTM Desktop Portable"
VIAddVersionKey "FileVersion" "4.0.1.1"

Section
  SetOutPath "$INSTDIR"
  IfFileExists "$INSTDIR\version.txt" 0 extract
  ClearErrors
  FileOpen $0 "$INSTDIR\version.txt" r
  FileRead $0 $1
  FileClose $0
  StrCmp $1 "4.0.1-desktop.1" run
  extract:
  File /r "dist\stage\*.*"
  run:
  Exec '"$INSTDIR\NIGTM.exe"'
SectionEnd
