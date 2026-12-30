; Optional Inno Setup script for KOY SHARE Windows installer
#define MyAppName "KOY SHARE"
#define MyAppVersion "1.0.0"
#define MyAppPublisher "KOY SHARE"
#define MyAppExeName "KOY-SHARE.exe"

[Setup]
AppId={{8F3B9B24-6A4D-4F1E-B78F-1A2B3C4D5E6F}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={localappdata}\Programs\KOY SHARE
DefaultGroupName={#MyAppName}
OutputDir=..\..\dist
OutputBaseFilename=KOY-SHARE-Setup-Inno
SetupIconFile=assets\koy_share.ico
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
PrivilegesRequired=lowest

[Files]
Source: "..\..\dist\KOY-SHARE-Portable.exe"; DestDir: "{app}"; DestName: "{#MyAppExeName}"; Flags: ignoreversion

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Additional icons:"

[Run]
Filename: "{app}\{#MyAppExeName}"; Description: "Launch {#MyAppName}"; Flags: nowait postinstall skipifsilent
