; FlipPad Windows Companion — Native Rust Single-Binary Installer (Inno Setup 6)
; Usage: iscc /DAppVersion=1.0.0 /DStageDir=..\stage-rust /DOutputBaseFilename=FlipPad-Rust-Setup-x64 installer\flippad-setup.iss

#define MyAppName "FlipPad Companion"
#ifndef AppVersion
  #ifdef MyAppVersion
    #define AppVersion MyAppVersion
  #else
    #define AppVersion "1.0.0"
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
UninstallDisplayIcon={app}\FlipPad.exe

[Tasks]
Name: "desktopicon"; Description: "Create a Desktop shortcut"; GroupDescription: "Shortcuts:"
Name: "autostart"; Description: "Start FlipPad silently in System Tray with Windows"; GroupDescription: "Startup:"
Name: "firewall"; Description: "Allow FlipPad through Windows Firewall (Private LAN)"; GroupDescription: "Network:"

[InstallDelete]
; Clean up files left behind by legacy Node.js installations on upgrade
Type: filesandordirs; Name: "{app}\runtime"
Type: filesandordirs; Name: "{app}\src"
Type: files; Name: "{app}\package.json"
Type: files; Name: "{app}\setup-firewall.ps1"

[Files]
Source: "{#StageDir}\FlipPad.exe"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#MyAppName}"; Filename: "{app}\FlipPad.exe"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\FlipPad.exe"; Tasks: desktopicon
Name: "{group}\Uninstall {#MyAppName}"; Filename: "{uninstallexe}"

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "FlipPadCompanion"; ValueData: """{app}\FlipPad.exe"" --minimized"; Flags: uninsdeletevalue; Tasks: autostart

[Run]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion UDP (37284)"""; Flags: runhidden waituntilterminated; Tasks: firewall
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""FlipPad Companion UDP (37284)"" dir=in action=allow protocol=UDP localport=37284 profile=private,domain"; Flags: runhidden waituntilterminated; Tasks: firewall
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion Web/WS (37285)"""; Flags: runhidden waituntilterminated; Tasks: firewall
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""FlipPad Companion Web/WS (37285)"" dir=in action=allow protocol=TCP localport=37285 profile=private,domain"; Flags: runhidden waituntilterminated; Tasks: firewall
Filename: "{app}\FlipPad.exe"; Description: "Launch {#MyAppName}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion UDP (37284)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallUDP"
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall delete rule name=""FlipPad Companion Web/WS (37285)"""; Flags: runhidden waituntilterminated; RunOnceId: "DelFirewallTCP"
