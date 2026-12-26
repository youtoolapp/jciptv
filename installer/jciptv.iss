; Builds JCIPTV-Setup.exe from the packaged Windows app:
;   ISCC /DVersion=1.1.1 /DSource=<folder holding JCIPTV.exe> /DOut=<folder> installer\jciptv.iss
#ifndef AppName
  #define AppName "JCIPTV"
#endif
#ifndef Id
  #define Id "8E0C6A52-3B0F-4C1D-9C57-6A1F2D7B4E90"
#endif
; Login, favourites and settings. Kept apart from the program, so updating never touches them.
#ifndef Data
  #define Data "{localappdata}\JCIPTV"
#endif
#ifndef Squeeze
  #define Squeeze "lzma2/max"
#endif

[Setup]
; Never change the id: it is how an update finds the version already installed.
AppId={{{#Id}}
AppName={#AppName}
AppVersion={#Version}
AppVerName={#AppName} {#Version}
AppPublisher=JCIPTV
VersionInfoVersion={#Version}
DefaultDirName={autopf}\{#AppName}
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
DisableProgramGroupPage=yes
DisableDirPage=auto
WizardStyle=modern
SetupIconFile=..\assets\icon.ico
UninstallDisplayIcon={app}\JCIPTV.exe
Compression={#Squeeze}
SolidCompression=yes
CloseApplications=force
RestartApplications=no
OutputDir={#Out}
OutputBaseFilename={#AppName}-Setup

[Tasks]
Name: desktop; Description: "Put a shortcut on the Desktop"

[InstallDelete]
; File names change between versions, so clear out the old program first.
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "{#Source}\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{autoprograms}\{#AppName}"; Filename: "{app}\JCIPTV.exe"; WorkingDir: "{app}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\JCIPTV.exe"; WorkingDir: "{app}"; Tasks: desktop

[Run]
Filename: "{app}\JCIPTV.exe"; WorkingDir: "{app}"; Description: "Open JCIPTV"; Flags: nowait postinstall skipifsilent

; After an update from inside the app, open it again.
Filename: "{app}\JCIPTV.exe"; WorkingDir: "{app}"; Flags: nowait; Check: Updating

[Code]
function Updating: Boolean;
begin
  Result := ExpandConstant('{param:update|no}') = 'yes';
end;

procedure CurUninstallStepChanged(Step: TUninstallStep);
var Remove: Boolean;
begin
  if (Step <> usPostUninstall) or not DirExists(ExpandConstant('{#Data}')) then exit;
  if UninstallSilent then Remove := ExpandConstant('{param:removedata|no}') = 'yes'
  else Remove := MsgBox('Also remove your login, favourites and settings from this PC?' + #13#10#13#10 + 'Choose No to keep them for next time.', mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES;
  if Remove then DelTree(ExpandConstant('{#Data}'), True, True, True);
end;
