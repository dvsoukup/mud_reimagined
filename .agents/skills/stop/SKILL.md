---
name: stop
description: >-
  Stop the MUD: Reimagined Kotlin server (port 8080) and close any running MudReimagined.exe
  client processes, verify port 8080 is free, and report what was stopped. Use when the user asks
  to stop, shut down, or kill the game, server, or client, or invokes /stop.
---

# Stop MUD: Reimagined (Server + Client .exe)

Cleanly stop the running Kotlin Ktor server and any open `MudReimagined.exe` client windows for this workspace, then verify both are stopped.

## Steps

1. **Stop Conversation Background Tasks**
   - Call `manage_task` with `Action: "list"` and kill any running server or client background tasks from the current conversation.

2. **Stop Host Client & Server Processes**
   - Run with `BypassSandbox: true` to terminate any running `MudReimagined` client processes and any process listening on port `8080`:
     ```powershell
     $stopped = @()

     $clientProcs = Get-Process -Name "MudReimagined" -ErrorAction SilentlyContinue
     foreach ($p in $clientProcs) {
       Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
       $stopped += "MudReimagined.exe (PID $($p.Id))"
     }

     $portPids = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue |
       Select-Object -ExpandProperty OwningProcess -Unique
     foreach ($pid in $portPids) {
       $proc = Get-Process -Id $pid -ErrorAction SilentlyContinue
       Stop-Process -Id $pid -Force -ErrorAction SilentlyContinue
       $stopped += "$($proc.ProcessName) on port 8080 (PID $pid)"
     }

     if ($stopped.Count -gt 0) {
       Write-Output ("Stopped: " + ($stopped -join ", "))
     } else {
       Write-Output "No running MudReimagined client or port 8080 server found."
     }
     ```

3. **Verify Clean Shutdown**
   - Confirm no `MudReimagined` process is running and port `8080` has no listening sockets:
     ```powershell
     $stillClient = Get-Process -Name "MudReimagined" -ErrorAction SilentlyContinue
     $stillPort = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue
     Write-Output ("Client running: " + [bool]$stillClient)
     Write-Output ("Port 8080 listening: " + [bool]$stillPort)
     ```

4. **Report Status**
   - Concisely report which server/client processes or background tasks were stopped (or note that nothing was running) and confirm port `8080` is free.
