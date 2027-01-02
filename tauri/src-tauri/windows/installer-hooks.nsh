!define HYPRTRACK_RECORDER "$INSTDIR\collector\hyprtrack-recorder.exe"
!define HYPRTRACK_CONNECT "$INSTDIR\hyprtrack-connect.exe"
!define HYPRTRACK_RUN_KEY "Software\Microsoft\Windows\CurrentVersion\Run"
!define HYPRTRACK_CONNECT_KEY "Software\HyprTrackConnect"

Var HyprTrackConnectStopped
Var HyprTrackFresh

!macro HyprTrackRecorderCommand ACTION
  ClearErrors
  ExecWait '"${HYPRTRACK_RECORDER}" --login ${ACTION}' $0
  ${If} ${Errors}
  ${OrIf} $0 != 0
    IfSilent +2
    MessageBox MB_ICONSTOP "HyprTrack could not ${ACTION} the recorder."
    SetErrorLevel 1
    Abort
  ${EndIf}
!macroend

; The PID is only a hint. Keep the same process handle for the full image
; check and the wait. Never execute an existing Connect binary to stop it.
!macro HyprTrackStopConnect
  StrCpy $HyprTrackConnectStopped 0
  System::Store "s"
  ClearErrors
  FileOpen $1 "$LOCALAPPDATA\HyprTrackConnect\service.pid" r
  ${IfNot} ${Errors}
    StrCpy $0 ""
    FileRead $1 $0
    FileClose $1
    ; SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION
    System::Call 'kernel32::OpenProcess(i 0x101000, i 0, i r0) p.r1'
    ${If} $1 != 0
      System::Call 'kernel32::QueryFullProcessImageNameW(p r1, i 0, w .r2, *i ${NSIS_MAX_STRLEN}) i.r3'
      ${If} $3 != 0
      ${AndIf} $2 == "${HYPRTRACK_CONNECT}"
        ; EVENT_MODIFY_STATE. A stale PID or an exiting service can have no event.
        System::Call 'kernel32::GetProcessId(p r1) i.r0'
        StrCpy $2 "Local\HyprTrack.Connect.Stop.$0"
        System::Call 'kernel32::OpenEventW(i 2, i 0, w r2) p.r4'
        ${If} $4 != 0
          System::Call 'kernel32::SetEvent(p r4) i.r3'
          System::Call 'kernel32::CloseHandle(p r4)'
          ${If} $3 != 0
            StrCpy $HyprTrackConnectStopped 1
          ${EndIf}
        ${EndIf}
        System::Call 'kernel32::WaitForSingleObject(p r1, i 15000) i.r3'
        ${If} $3 != 0
          System::Call 'kernel32::CloseHandle(p r1)'
          System::Store "l"
          IfSilent +2
          MessageBox MB_ICONSTOP "HyprTrack could not stop its background service. Close it and retry."
          SetErrorLevel 1
          Abort
        ${EndIf}
      ${EndIf}
      System::Call 'kernel32::CloseHandle(p r1)'
    ${EndIf}
  ${EndIf}
  System::Store "l"
  ClearErrors
!macroend

!macro NSIS_HOOK_PREINSTALL
  StrCpy $HyprTrackFresh 0
  ${IfNot} ${FileExists} "${HYPRTRACK_RECORDER}"
  ${AndIf} $UpdateMode <> 1
    StrCpy $HyprTrackFresh 1
  ${EndIf}
  !insertmacro HyprTrackStopConnect
  ; An update can run the old uninstaller in a separate process first.
  ReadRegStr $0 HKCU "${HYPRTRACK_CONNECT_KEY}" "StoppedForUpdate"
  ${If} $0 == "${HYPRTRACK_CONNECT}"
    DeleteRegValue HKCU "${HYPRTRACK_CONNECT_KEY}" "StoppedForUpdate"
    DeleteRegKey /ifempty HKCU "${HYPRTRACK_CONNECT_KEY}"
    ${If} $UpdateMode = 1
      StrCpy $HyprTrackConnectStopped 1
    ${EndIf}
  ${EndIf}
  ClearErrors
  ${If} ${FileExists} "${HYPRTRACK_RECORDER}"
    !insertmacro HyprTrackRecorderCommand stop
  ${EndIf}
!macroend

!macro NSIS_HOOK_POSTINSTALL
  ; Only resume a service we stopped, with this installation's exact opt-in.
  ; serve exits when sharing is off. Never elevate a per-user background app.
  ${If} $HyprTrackConnectStopped = 1
    ReadRegStr $0 HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Connect"
    ${If} $0 == '"${HYPRTRACK_CONNECT}" serve'
      UserInfo::GetAccountType
      Pop $0
      ${If} $0 == "User"
        Exec '"${HYPRTRACK_CONNECT}" serve'
      ${EndIf}
    ${EndIf}
  ${EndIf}
  ; Never opt an existing user back in during an upgrade.
  ClearErrors
  ReadRegStr $0 HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Recorder"
  ${IfNot} ${Errors}
    !insertmacro HyprTrackRecorderCommand resume
  ${ElseIf} $HyprTrackFresh = 1
    ClearErrors
    ${GetOptions} $CMDLINE "/HYPRTRACKLOGIN" $0
    ${If} ${Errors}
      ClearErrors
      IfSilent hyprtrack_skip_recording
      MessageBox MB_YESNO|MB_ICONQUESTION "Start HyprTrack Recorder now and at each sign-in? It saves app time, window titles and data usage locally. You can stop it in Settings." IDNO hyprtrack_skip_recording
    ${EndIf}
    !insertmacro HyprTrackRecorderCommand enable
    hyprtrack_skip_recording:
  ${EndIf}
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  !insertmacro HyprTrackStopConnect
  ReadRegStr $0 HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Connect"
  ${If} $0 == '"${HYPRTRACK_CONNECT}" serve'
    ${If} $UpdateMode <> 1
      DeleteRegValue HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Connect"
    ${ElseIf} $HyprTrackConnectStopped = 1
      WriteRegStr HKCU "${HYPRTRACK_CONNECT_KEY}" "StoppedForUpdate" "${HYPRTRACK_CONNECT}"
    ${EndIf}
  ${EndIf}
  ClearErrors
  ${If} ${FileExists} "${HYPRTRACK_RECORDER}"
    ${If} $UpdateMode = 1
      !insertmacro HyprTrackRecorderCommand stop
    ${Else}
      !insertmacro HyprTrackRecorderCommand disable
    ${EndIf}
  ${ElseIf} $UpdateMode <> 1
    ; Clean up a matching Run entry even if the installation is damaged.
    ReadRegStr $0 HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Recorder"
    ${If} $0 == '"${HYPRTRACK_RECORDER}"'
      DeleteRegValue HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Recorder"
    ${EndIf}
  ${EndIf}
!macroend
