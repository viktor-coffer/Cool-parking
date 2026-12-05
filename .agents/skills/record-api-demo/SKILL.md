---
name: record-api-demo
description: Record a requested terminal video of a backend API feature using VHS and HTTPie. Use for basic or expanded endpoint demonstrations after implementation.
---

Use the feature context and the nearest passing API test or documented example. By default film one successful journey. Add alternatives or failures when requested. Derive the expected status and a visible result for each step from the contract.

Prepare the local service and disposable data off camera. Use a fresh fixture when replaying a mutation. Keep secrets out of the tape. Reuse VHS, HTTPie and FFmpeg; on Windows check the WinGet FFmpeg bin directory if it is missing from PATH.

Pipe the tape from memory to VHS. Write only a fresh MP4 under the project's ignored video directory (default `videos/`). Create the directory if needed. Adapt the example to the feature and expected response:

```powershell
@'
Output videos/items.mp4
Set Shell "powershell"
Set Width 1280
Set Height 720
Set FontSize 23
Set TypingSpeed 36ms
Hide
Type@4ms "function prompt { 'API> ' }; Set-PSReadLineOption -ContinuationPrompt '' -HistorySaveStyle SaveNothing; function http { Write-Host ''; http.exe --pretty=all --print=hb @args }; Clear-Host"
Enter
Wait+Line@15s /^API>\s*$/
Show
Type 'http POST :8080/items `'
Enter
Type '  name=demo `'
Enter
Type '  quantity:=2'
Sleep 1s
Enter
Wait+Screen@25s /HTTP\/1\.1 201/
Wait+Screen@10s /itemId/
Wait+Line@10s /^API>\s*$/
Sleep 4s
'@ | vhs
```

On Windows use PowerShell with PSReadLine. Put one HTTPie field per line and end each continued line with a backtick and no trailing space. Quote arguments only when their contents require it. Set an empty continuation prompt before filming. Keep the method, endpoint, payload and meaningful headers visible. The session-local `http` function adds a blank line before the response and supplies presentation options. Use 36 ms per character for the visible request. Keep the same 16:9 frame when paging long responses.

Match the status and a response field, then wait for the exact idle prompt. Clear the screen between requests to avoid matching stale results. Use Sleep for reading time only.

For responses taller than the viewport, replace the HTTPie invocation inside the function with `http.exe --pretty=format --print=hb @args | more.com`. Match the status on the first page. For each additional page wait for the pager prompt or a distinctive visible field, pause for reading, then send VHS `Space`. Size the sequence to the fixture and viewport. Match the final response value and idle prompt after the last page.

Check VHS exit status and wait diagnostics. Decode the MP4 with `ffmpeg -v error -xerror -i <video> -f null -` and inspect a frame for readability. Remove partial output from failed runs. Stop resources started for the demo and return a local video link.
