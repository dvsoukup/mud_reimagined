---
name: start
description: >-
  Restart (or start) the MUD: Reimagined Kotlin server and launch the standalone Windows client
  executable (Client/builds/windows/MudReimagined.exe). Use when the user asks to start or restart
  the game, server, and client, or invokes /start.
---

# Start MUD: Reimagined (Server + Client .exe)

Cleanly stop any already-running server or client instances for this workspace, start the Kotlin Ktor server, and launch the standalone Windows `.exe` client.

## Steps

1. **Stop Any Already-Running Instances**
   - Call `manage_task` with `Action: "list"` and kill any existing server or client background tasks from the current conversation.
   - Terminate any running `MudReimagined` client process and any external process still listening on server port `8080` (run with `BypassSandbox: true`):
     ```powershell
     Stop-Process -Name "MudReimagined" -Force -ErrorAction SilentlyContinue
     Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue |
       Select-Object -ExpandProperty OwningProcess -Unique |
       ForEach-Object { Stop-Process -Id $_ -Force -ErrorAction SilentlyContinue }
     ```

2. **Start the Kotlin Server**
   - Start the Ktor server as a background daemon with `IsDaemon: true`, `BypassSandbox: true`, and `WaitMsBeforeAsync: 10000`:
     ```powershell
     .\Server\gradlew.bat -p Server run
     ```
   - Verify the server is listening on port `8080` (check daemon status output for `Responding at` or confirm `http://127.0.0.1:8080/health` responds).

3. **Launch the Client `.exe`**
   - Target executable: `Client\builds\windows\MudReimagined.exe`.
   - If `Client\builds\windows\MudReimagined.exe` does not exist yet (or if the user asked to rebuild first), export it first with Godot 4.3 headless:
     ```powershell
     New-Item -ItemType Directory -Path "Client\builds\windows" -Force | Out-Null
     $godotExe = Get-ChildItem -Path "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\GodotEngine.GodotEngine.Mono*" -Filter "*console.exe" -Recurse | Select-Object -First 1 -ExpandProperty FullName
     & $godotExe --headless --path Client --export-release "Windows Desktop" "builds/windows/MudReimagined.exe"
     ```
   - Launch the `.exe` visibly on the desktop with `BypassSandbox: true`:
     ```powershell
     Start-Process -FilePath (Resolve-Path "Client\builds\windows\MudReimagined.exe") -WorkingDirectory (Resolve-Path "Client\builds\windows")
     ```

4. **Report Status**
   - Confirm:
     - **Server:** running at `http://127.0.0.1:8080` (WebSocket `ws://localhost:8080/ws`, health `http://127.0.0.1:8080/health`)
     - **Client:** launched `Client/builds/windows/MudReimagined.exe`
   - Note briefly if any previous server/client processes were restarted or if the `.exe` was re-exported.
