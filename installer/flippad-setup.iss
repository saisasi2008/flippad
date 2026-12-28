; FlipPad Windows Companion — Native Rust Single-Binary Installer (Inno Setup 6)
; Usage: iscc /DAppVersion=1.0.13 /DStageDir=..\stage-rust /DOutputBaseFilename=FlipPad-Rust-Setup-x64 installer\flippad-setup.iss

#define MyAppName "FlipPad Companion"
#ifndef AppVersion
  #ifdef MyAppVersion
    #define AppVersion MyAppVersion
  #else
    #define AppVersion "1.0.13"
  #endif
#endif
#ifndef StageDir
  #define StageDir "..\stage-rust"
#endif
#ifndef OutputBaseFilename
  #define OutputBaseFilename "FlipPad-Rust-Setup-x64"
#endif
#define MyAppPublisher "FlipPad Open Source"
#define MyAppURL "https://github.com/saisasi2008/flippad"

[Setup]
AppId={{8D6E4A21-3E7B-4A18-9F5B-5B1E9214F8C2}
AppName={#MyAppName}
AppVersion={#AppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
DefaultDirName={autopf}\FlipPad
DefaultGroupName={#MyAppName}
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin
OutputDir=..\dist
OutputBaseFilename={#OutputBaseFilename}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
AppMutex=Global\FlipPadCompanionSingleInstance
SetupIconFile=..\windows-companion-rs\assets\flippad.ico
UninstallDisplayIcon={app}\FlipPad.exe

[Tasks]
Name: "desktopicon"; Description: "Create a Desktop shortcut"; GroupDescription: "Shortcuts:"
Name: "autostart"; Description: "Start FlipPad silently in System Tray with Windows (all users)"; GroupDescription: "Startup:"
Name: "firewall"; Description: "Allow FlipPad through Windows Firewall (Private LAN — recommended)"; GroupDescription: "Network:"
Name: "firewallpublic"; Description: "Also allow on Public networks (not recommended for cafe or airport Wi-Fi)"; GroupDescription: "Network:"; Flags: unchecked
#if FileExists(AddBackslash(StageDir) + "wdi-simple.exe")
Name: "usbaoa"; Description: "Install Direct USB (AOA) WinUSB Driver (replaces Google VID 18D1 PID 2D00/2D01 driver)"; GroupDescription: "USB Direct (AOA):"; Flags: unchecked
#endif

[InstallDelete]
; Clean up files left behind by legacy Node.js installations on upgrade
Type: filesandordirs; Name: "{app}\runtime"
Type: filesandordirs; Name: "{app}\src"
Type: files; Name: "{app}\package.json"
Type: files; Name: "{app}\setup-firewall.ps1"

[Files]
Source: "{#StageDir}\FlipPad.exe"; DestDir: "{app}"; Flags: ignoreversion
#if FileExists(AddBackslash(StageDir) + "wdi-simple.exe")
Source: "{#StageDir}\wdi-simple.exe"; DestDir: "{tmp}"; Flags: deleteafterinstall; Tasks: usbaoa
#endif

[Icons]
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\FlipPad.exe"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\FlipPad.exe"; Tasks: desktopicon

[Registry]
; Clean up legacy per-user autostart entry if upgrading from older installers
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: none; ValueName: "FlipPadCompanion"; Flags: deletevalue uninsdeletevalue
; Use HKLM to match PrivilegesRequired=admin (works under over-the-shoulder UAC)
Root: HKLM; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "FlipPadCompanion"; ValueData: """{app}\FlipPad.exe"" --minimized"; Flags: uninsdeletevalue; Tasks: autostart

[Run]
#if FileExists(AddBackslash(StageDir) + "wdi-simple.exe")
Filename: "{tmp}\wdi-simple.exe"; Parameters: "--name ""FlipPad Direct USB (AOA)"" --vid 0x18D1 --pid 0x2D00 --type 0 --inf flippad_aoa_2d00.inf --dest ""{tmp}\wdi_2d00"" --silent --timeout 30000"; StatusMsg: "Installing FlipPad Direct USB (AOA) WinUSB driver (2D00)..."; Flags: runhidden waituntilterminated; Tasks: usbaoa
Filename: "{tmp}\wdi-simple.exe"; Parameters: "--name ""FlipPad Direct USB (AOA+ADB)"" --vid 0x18D1 --pid 0x2D01 --iid 0 --type 0 --inf flippad_aoa_2d01.inf --dest ""{tmp}\wdi_2d01"" --silent --timeout 30000"; StatusMsg: "Installing FlipPad Direct USB (AOA) WinUSB driver (2D01 MI_00)..."; Flags: runhidden waituntilterminated; Tasks: usbaoa
#endif
Filename: "{app}\FlipPad.exe"; Description: "Launch {#MyAppName}"; Flags: nowait postinstall skipifsilent runasoriginaluser
Filename: "{app}\FlipPad.exe"; Parameters: "--minimized"; Flags: nowait runasoriginaluser; Check: ShouldRelaunchAfterSilentUpdate

[UninstallRun]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion UDP (37284)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallUDP"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion Web/WS (37285)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallTCP"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion HTTPS/WSS (37286)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallHTTPS"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion UDP Public (37284)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallUDPPublic"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion Web/WS Public (37285)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallTCPPublic"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion HTTPS/WSS Public (37286)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallHTTPSPublic"

[Code]
function InitializeSetup(): Boolean;
var
  WaitMs: Integer;
begin
  // Give a shutting-down FlipPad.exe up to 6 seconds to release its single-instance mutex
  // before Inno Setup's AppMutex check fires during /SILENT auto-updates.
  WaitMs := 0;
  while CheckForMutexes('Global\FlipPadCompanionSingleInstance') and (WaitMs < 6000) do
  begin
    Sleep(200);
    WaitMs := WaitMs + 200;
  end;
  Result := True;
end;

function ShouldRelaunchAfterSilentUpdate(): Boolean;
begin
  Result := WizardSilent and (ExpandConstant('{param:RELAUNCH|0}') = '1');
end;

procedure RunNetshChecked(const Params: string; const AllowFailure: Boolean);
var
  ResultCode: Integer;
begin
  if not Exec(ExpandConstant('{sys}\netsh.exe'), Params, '', SW_HIDE, ewWaitUntilTerminated, ResultCode) then
  begin
    if not AllowFailure then
      Log('ERROR: Failed to launch netsh.exe for: ' + Params);
  end
  else if (ResultCode <> 0) and (not AllowFailure) then
  begin
    Log(Format('ERROR: netsh.exe exited with code %d for: %s', [ResultCode, Params]));
  end;
end;

procedure ConfigureFirewallRules();
var
  ExePath: string;
begin
  ExePath := ExpandConstant('{app}\FlipPad.exe');
  // Unconditionally delete old rules first so unchecking a firewall task on upgrade removes stale exposure.
  RunNetshChecked('advfirewall firewall delete rule name="FlipPad Companion UDP (37284)"', True);
  RunNetshChecked('advfirewall firewall delete rule name="FlipPad Companion Web/WS (37285)"', True);
  RunNetshChecked('advfirewall firewall delete rule name="FlipPad Companion HTTPS/WSS (37286)"', True);
  RunNetshChecked('advfirewall firewall delete rule name="FlipPad Companion UDP Public (37284)"', True);
  RunNetshChecked('advfirewall firewall delete rule name="FlipPad Companion Web/WS Public (37285)"', True);
  RunNetshChecked('advfirewall firewall delete rule name="FlipPad Companion HTTPS/WSS Public (37286)"', True);

  if WizardIsTaskSelected('firewall') then
  begin
    RunNetshChecked('advfirewall firewall add rule name="FlipPad Companion UDP (37284)" dir=in action=allow protocol=UDP localport=37284 program="' + ExePath + '" profile=private', False);
    RunNetshChecked('advfirewall firewall add rule name="FlipPad Companion Web/WS (37285)" dir=in action=allow protocol=TCP localport=37285 program="' + ExePath + '" profile=private', False);
    RunNetshChecked('advfirewall firewall add rule name="FlipPad Companion HTTPS/WSS (37286)" dir=in action=allow protocol=TCP localport=37286 program="' + ExePath + '" profile=private', False);
  end;

  if WizardIsTaskSelected('firewallpublic') then
  begin
    RunNetshChecked('advfirewall firewall add rule name="FlipPad Companion UDP Public (37284)" dir=in action=allow protocol=UDP localport=37284 program="' + ExePath + '" profile=public', False);
    RunNetshChecked('advfirewall firewall add rule name="FlipPad Companion Web/WS Public (37285)" dir=in action=allow protocol=TCP localport=37285 program="' + ExePath + '" profile=public', False);
    RunNetshChecked('advfirewall firewall add rule name="FlipPad Companion HTTPS/WSS Public (37286)" dir=in action=allow protocol=TCP localport=37286 program="' + ExePath + '" profile=public', False);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    if not WizardIsTaskSelected('autostart') then
      RegDeleteValue(HKLM, 'Software\Microsoft\Windows\CurrentVersion\Run', 'FlipPadCompanion');
    ConfigureFirewallRules();
  end;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  DataDir: string;
begin
  if CurUninstallStep = usPostUninstall then
  begin
    DataDir := ExpandConstant('{userappdata}\FlipPad');
    if DirExists(DataDir) and (not UninstallSilent) then
    begin
      if MsgBox('Remove FlipPad saved paired devices, identity keys, and TLS CA certificate from "' + DataDir + '"?', mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES then
        DelTree(DataDir, True, True, True);
    end;
  end;
end;
