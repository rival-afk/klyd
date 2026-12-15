; Klyd for Windows installer (NSIS 3).
;
; Build from desktop/:
;   bash build-installer.sh 1.4.28
;
; The installer writes installer.ini next to klyd.exe. The app reads and
; consumes that file once, so a later settings change is never overwritten.

!ifndef VERSION
  !define VERSION "0.1.0"
!endif
!ifndef SOURCE_EXE
  !define SOURCE_EXE "..\dist\klyd.exe"
!endif
!ifndef OUTPUT
  !define OUTPUT "..\dist\klyd-setup.exe"
!endif
!ifndef LICENSE_FILE
  !define LICENSE_FILE "..\..\LICENSE"
!endif

!include "MUI2.nsh"
!include "nsDialogs.nsh"
!include "LogicLib.nsh"
!include "x64.nsh"

Name "Klyd"
OutFile "${OUTPUT}"
InstallDir "$PROGRAMFILES64\Klyd"
InstallDirRegKey HKLM "Software\Klyd" "InstallDir"
RequestExecutionLevel admin
Unicode true
SetCompressor /SOLID lzma
SetCompressorDictSize 32

VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Klyd"
VIAddVersionKey "FileDescription" "Klyd music player installer"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "CompanyName" "rival-afk"
VIAddVersionKey "LegalCopyright" "GPL-3.0-or-later"

!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\klyd.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Запустить Klyd"

Var MusicDir
Var StatsConsent
Var DesktopShortcut
Var StartMenuShortcut

Var Dialog
Var Control
Var MusicDirEdit
Var DesktopShortcutCtl
Var StartMenuShortcutCtl
Var StatsConsentCtl

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_LICENSE "${LICENSE_FILE}"
!insertmacro MUI_PAGE_DIRECTORY
Page custom MusicPageCreate MusicPageLeave
Page custom ShortcutsPageCreate ShortcutsPageLeave
Page custom ConsentPageCreate ConsentPageLeave
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "Russian"

Function .onInit
  SetRegView 64
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Klyd требует 64-разрядную версию Windows."
    Abort
  ${EndIf}
  StrCpy $MusicDir "$INSTDIR\music"
  StrCpy $StatsConsent 0
  StrCpy $DesktopShortcut ${BST_CHECKED}
  StrCpy $StartMenuShortcut ${BST_CHECKED}
FunctionEnd

Function MusicPageCreate
  ; The directory page may have changed $INSTDIR. Follow it while the user has
  ; not typed a custom music path.
  ${If} $MusicDir == ""
    StrCpy $MusicDir "$INSTDIR\music"
  ${ElseIf} $MusicDir == "$PROGRAMFILES64\Klyd\music"
    StrCpy $MusicDir "$INSTDIR\music"
  ${EndIf}

  !insertmacro MUI_HEADER_TEXT "Папка для музыки" "Укажите папку, в которой Klyd будет искать музыку."
  nsDialogs::Create 1018
  Pop $Dialog
  ${If} $Dialog == error
    Abort
  ${EndIf}

  ${NSD_CreateLabel} 0 0 100% 24u "Папка для музыки. Внутри неё верхнеуровневые папки становятся плейлистами."
  Pop $Control
  ${NSD_CreateDirRequest} 0 32u 76% 14u "$MusicDir"
  Pop $MusicDirEdit
  ${NSD_CreateBrowseButton} 78% 32u 22% 14u "Обзор..."
  Pop $Control
  ${NSD_OnClick} $Control MusicBrowse

  nsDialogs::Show
FunctionEnd

Function MusicBrowse
  ${NSD_GetText} $MusicDirEdit $MusicDir
  nsDialogs::SelectFolderDialog "Выберите папку для музыки" "$MusicDir"
  Pop $Control
  ${If} $Control != error
    ${NSD_SetText} $MusicDirEdit "$Control"
  ${EndIf}
FunctionEnd

Function MusicPageLeave
  ${NSD_GetText} $MusicDirEdit $MusicDir
  ${If} $MusicDir == ""
    MessageBox MB_ICONEXCLAMATION|MB_OK "Укажите папку для музыки."
    Abort
  ${EndIf}
FunctionEnd

Function ShortcutsPageCreate
  !insertmacro MUI_HEADER_TEXT "Ярлыки" "Куда добавить ссылки на Klyd."
  nsDialogs::Create 1018
  Pop $Dialog
  ${If} $Dialog == error
    Abort
  ${EndIf}

  ${NSD_CreateLabel} 0 0 100% 20u "Установщик может создать ярлыки для быстрого запуска."
  Pop $Control
  ${NSD_CreateCheckbox} 0 28u 100% 12u "Создать ярлык на рабочем столе"
  Pop $DesktopShortcutCtl
  ${NSD_CreateCheckbox} 0 48u 100% 12u "Добавить Klyd в меню «Пуск»"
  Pop $StartMenuShortcutCtl
  ${NSD_Check} $DesktopShortcutCtl
  ${NSD_Check} $StartMenuShortcutCtl

  nsDialogs::Show
FunctionEnd

Function ShortcutsPageLeave
  ${NSD_GetState} $DesktopShortcutCtl $DesktopShortcut
  ${NSD_GetState} $StartMenuShortcutCtl $StartMenuShortcut
FunctionEnd

Function ConsentPageCreate
  !insertmacro MUI_HEADER_TEXT "Обезличенная статистика" "Помогите улучшить рекомендации Klyd."
  nsDialogs::Create 1018
  Pop $Dialog
  ${If} $Dialog == error
    Abort
  ${EndIf}

  ${NSD_CreateLabel} 0 0 100% 78u "Раз в 7 дней Klyd может отправлять на сервер названия треков, исполнителей, названия плейлистов, время прослушивания и случайный идентификатор устройства. Это помогает улучшать рекомендации.$\r$\n$\r$\nАккаунт, пароль, история входов и пути к файлам не отправляются. Отправку можно выключить в настройках приложения."
  Pop $Control
  ${NSD_CreateCheckbox} 0 86u 100% 24u "Разрешить отправлять обезличенную статистику"
  Pop $StatsConsentCtl

  nsDialogs::Show
FunctionEnd

Function ConsentPageLeave
  ${NSD_GetState} $StatsConsentCtl $StatsConsent
FunctionEnd

Section "Klyd" SecMain
  SectionIn RO
  SetShellVarContext all
  SetOutPath "$INSTDIR"

  File "/oname=klyd.exe" "${SOURCE_EXE}"
  WriteUninstaller "$INSTDIR\uninstall.exe"

  ${If} $MusicDir == ""
    StrCpy $MusicDir "$INSTDIR\music"
  ${EndIf}
  CreateDirectory "$MusicDir"
  ; Program Files is read-only for standard users. The app only needs read
  ; access, but users should be able to add their own music without an admin
  ; prompt, so grant the built-in Users group modify rights on this folder.
  nsExec::ExecToLog 'icacls "$MusicDir" /grant *S-1-5-32-545:(OI)(CI)M'

  WriteINIStr "$INSTDIR\installer.ini" "install" "music_dir" "$MusicDir"
  WriteINIStr "$INSTDIR\installer.ini" "install" "stats_consent" "$StatsConsent"
  WriteINIStr "$INSTDIR\installer.ini" "install" "stats_consent_asked" "1"

  ${If} $DesktopShortcut == ${BST_CHECKED}
    CreateShortCut "$DESKTOP\Klyd.lnk" "$INSTDIR\klyd.exe"
  ${EndIf}
  ${If} $StartMenuShortcut == ${BST_CHECKED}
    CreateDirectory "$SMPROGRAMS\Klyd"
    CreateShortCut "$SMPROGRAMS\Klyd\Klyd.lnk" "$INSTDIR\klyd.exe"
  ${EndIf}

  WriteRegStr HKLM "Software\Klyd" "InstallDir" "$INSTDIR"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "DisplayName" "Klyd"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "Publisher" "rival-afk"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "URLInfoAbout" "https://github.com/rival-afk/klyd"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "DisplayIcon" "$INSTDIR\klyd.exe"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "QuietUninstallString" '"$INSTDIR\uninstall.exe" /S'
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "NoModify" 1
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd" "NoRepair" 1
SectionEnd

Section "Uninstall"
  SetShellVarContext all
  Delete "$INSTDIR\klyd.exe"
  Delete "$INSTDIR\uninstall.exe"
  Delete "$INSTDIR\installer.ini"
  Delete "$INSTDIR\installer.ini.applied"
  Delete "$DESKTOP\Klyd.lnk"
  Delete "$SMPROGRAMS\Klyd\Klyd.lnk"
  RMDir "$SMPROGRAMS\Klyd"
  ; Never delete music files: this only removes the directory if it is empty.
  RMDir "$INSTDIR\music"
  RMDir "$INSTDIR"
  DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Klyd"
  DeleteRegKey HKLM "Software\Klyd"
SectionEnd
