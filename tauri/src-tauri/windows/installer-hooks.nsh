!define HYPRTRACK_RECORDER "$INSTDIR\collector\hyprtrack-recorder.exe"
!define HYPRTRACK_RUN_KEY "Software\Microsoft\Windows\CurrentVersion\Run"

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

!macro NSIS_HOOK_PREINSTALL
  ${If} ${FileExists} "${HYPRTRACK_RECORDER}"
    !insertmacro HyprTrackRecorderCommand stop
  ${EndIf}
!macroend

!macro NSIS_HOOK_POSTINSTALL
  ; An absent Run entry is the default for a new installation.
  ClearErrors
  ReadRegStr $0 HKCU "${HYPRTRACK_RUN_KEY}" "HyprTrack Recorder"
  ${IfNot} ${Errors}
    !insertmacro HyprTrackRecorderCommand resume
  ${EndIf}
!macroend

!macro NSIS_HOOK_PREUNINSTALL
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
