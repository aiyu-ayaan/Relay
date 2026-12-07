; Relay for Windows: per-user installer, no admin, built by .github/workflows/release.yml:
;   iscc /DAppVersion=0.1.0 apps\desktop\packaging\relay.iss
; Installs to %LOCALAPPDATA%\Programs\Relay. Re-running a newer Setup updates in place; the running
; tray app is closed first (Restart Manager).

#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
#ifndef SourceExe
  #define SourceExe "..\..\..\target\release\relay.exe"
#endif

[Setup]
; Never change: Windows ties updates and the uninstaller to this id.
AppId={{6A1C2E5B-8F47-4D2B-9C3E-7B5D1A2F4E60}
AppName=Relay
AppVersion={#AppVersion}
AppVerName=Relay {#AppVersion}
AppPublisher=aiyu-ayaan
AppPublisherURL=https://github.com/aiyu-ayaan/Relay
AppSupportURL=https://github.com/aiyu-ayaan/Relay/issues
AppUpdatesURL=https://github.com/aiyu-ayaan/Relay/releases
DefaultDirName={autopf}\Relay
DefaultGroupName=Relay
DisableProgramGroupPage=yes
DisableDirPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
SetupIconFile=relay.ico
UninstallDisplayIcon={app}\relay.exe
UninstallDisplayName=Relay
LicenseFile=..\..\..\LICENSE
OutputDir=..\..\..\target\installer
OutputBaseFilename=Relay-{#AppVersion}-Setup
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=force
RestartApplications=no

[Files]
Source: "{#SourceExe}"; DestDir: "{app}"; DestName: "relay.exe"; Flags: ignoreversion

[Icons]
; The AUMID matches apps/desktop/src/notify.rs, so toasts carry the Relay name and logo.
Name: "{autoprograms}\Relay"; Filename: "{app}\relay.exe"; AppUserModelID: "com.aiyu.relay"
Name: "{autodesktop}\Relay"; Filename: "{app}\relay.exe"; Tasks: desktopicon

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Run]
Filename: "{app}\relay.exe"; Description: "{cm:LaunchProgram,Relay}"; Flags: nowait postinstall skipifsilent
; The in-app updater (apps/desktop/src/update.rs) runs this setup with /SILENT /relaunch=1: start the new Relay.
Filename: "{app}\relay.exe"; Flags: nowait; Check: Relaunch

[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/IM relay.exe /F"; Flags: runhidden; RunOnceId: "StopRelay"

[Registry]
; Start at login (crates/relay-service/src/autostart.rs) and the toast AUMID (notify.rs) go with the app.
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: none; ValueName: "Relay"; Flags: dontcreatekey uninsdeletevalue
Root: HKCU; Subkey: "Software\Classes\AppUserModelId\com.aiyu.relay"; Flags: dontcreatekey uninsdeletekey

[Code]
function Relaunch: Boolean;
begin
  Result := ExpandConstant('{param:relaunch|0}') = '1';
end;
