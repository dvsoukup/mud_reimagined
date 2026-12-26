---
name: start
description: >-
  Restart (or start) the MUD: Reimagined Kotlin server, build the C# client DLL, and launch the
  Godot 4.3 client directly against Client/ for fast development iteration. Use when the user asks
  to start or restart the game, server, and client, or invokes /start.
---

# Start MUD: Reimagined (Server + Godot Dev Client)

Cleanly stop any already-running server or client instances for this workspace, build the C# client assembly (`MudReimagined.dll`), start the Kotlin Ktor server, and launch Godot 4.3 directly against `Client/`.

## Steps

1. **Stop Any Already-Running Instances**
   - Call `manage_task` with `Action: "list"` and kill any existing server or client background tasks from the current conversation.
   - Terminate any running Godot game client or `MudReimagined` process and any external process still listening on server port `8085` (run with `BypassSandbox: true`):
     ```powershell
     Get-Process -Name "Godot_v4.3-stable_mono_win64*", "MudReimagined" -ErrorAction SilentlyContinue |
       Stop-Process -Force -ErrorAction SilentlyContinue
     Get-NetTCPConnection -LocalPort 8085 -State Listen -ErrorAction SilentlyContinue |
       Select-Object -ExpandProperty OwningProcess -Unique |
       ForEach-Object { Stop-Process -Id $_ -Force -ErrorAction SilentlyContinue }
     ```

2. **Build the C# Client Assembly (`MudReimagined.dll`)**
   - Run `dotnet build Client/MudReimagined.csproj` (with `BypassSandbox: true` if needed for NuGet/SDK cache access) so Protobuf C# codegen and `MudReimagined.dll` are up to date before launching Godot.
   - If the build fails, stop and report the compiler errors without launching Godot.

3. **Start the Kotlin Server**
   - Start the Ktor server on port `8085` as a background daemon with `IsDaemon: true`, `BypassSandbox: true`, and `WaitMsBeforeAsync: 10000`:
     ```powershell
     $env:SERVER_PORT = "8085"; .\Server\gradlew.bat -p Server run
     ```
   - Verify the server is listening on port `8085` (confirm `http://127.0.0.1:8085/health` returns `200 OK`).

4. **Launch Godot 4.3 Directly on `Client/`**
   - Locate `Godot_v4.3-stable_mono_win64.exe` (prefer `Get-Command godot`, falling back to `$env:LOCALAPPDATA\Microsoft\WinGet\Packages\GodotEngine.GodotEngine.Mono*`) and launch it visibly on the desktop as a **background daemon** (`IsDaemon: true`, `BypassSandbox: true`, `WaitMsBeforeAsync: 5000`) so Windows job cleanup does not terminate the Godot window when the command returns:
     ```powershell
     $godotExe = Get-ChildItem -Path "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\GodotEngine.GodotEngine.Mono*" -Filter "Godot_v4.3-stable_mono_win64.exe" -Recurse -ErrorAction SilentlyContinue |
       Select-Object -First 1 -ExpandProperty FullName
     if (-not $godotExe) {
       $godotExe = (Get-Command godot -ErrorAction Stop).Source
     }
     Start-Process -FilePath $godotExe -ArgumentList "--path", (Resolve-Path "Client") -Wait
     ```
   - Verify `Get-Process -Name "Godot_v4.3-stable_mono_win64*"` is actually running before reporting success.

5. **Report Status**
   - Confirm:
     - **Server:** running at `http://127.0.0.1:8085` (WebSocket `ws://localhost:8085/ws`, health `http://127.0.0.1:8085/health`)
     - **Client:** built `MudReimagined.dll` and verified Godot 4.3 is running visibly on `Client/`
   - Note briefly if any previous server/client processes were restarted.
