<#
.SYNOPSIS
  Serves sender/index.html on http://127.0.0.1:8765 for emulator access via 10.0.2.2:8765
#>
param([int]$Port = 8765)

$ErrorActionPreference = 'Stop'
$Project = Split-Path (Split-Path $PSScriptRoot)
$SenderDir = Join-Path $Project 'sender'
$Index = Join-Path $SenderDir 'index.html'
if (-not (Test-Path $Index)) { throw "Missing $Index" }

$prefix = "http://127.0.0.1:$Port/"
$listener = [System.Net.HttpListener]::new()
$listener.Prefixes.Add($prefix)
try {
  $listener.Start()
} catch {
  throw "Cannot bind $prefix — is the port in use? $_"
}

Write-Host "Serving $SenderDir"
Write-Host "  Host browser:     http://127.0.0.1:$Port/"
Write-Host "  Emulator Chrome:  http://10.0.2.2:$Port/"
Write-Host "Ctrl+C to stop."
Write-Host ""

function Get-ContentType([string]$path) {
  switch -Regex ($path) {
    '\.html?$' { 'text/html; charset=utf-8'; break }
    '\.webmanifest$' { 'application/manifest+json; charset=utf-8'; break }
    '\.js$' { 'application/javascript; charset=utf-8'; break }
    '\.css$' { 'text/css; charset=utf-8'; break }
    '\.png$' { 'image/png'; break }
    '\.svg$' { 'image/svg+xml'; break }
    default { 'application/octet-stream' }
  }
}

try {
  while ($listener.IsListening) {
    $ctx = $listener.GetContext()
    $req = $ctx.Request
    $res = $ctx.Response
    try {
      $rel = [Uri]::UnescapeDataString($req.Url.AbsolutePath.TrimStart('/'))
      if ([string]::IsNullOrWhiteSpace($rel) -or $rel.EndsWith('/')) { $rel += 'index.html' }
      $rel = $rel -replace '/', [IO.Path]::DirectorySeparatorChar
      $file = [IO.Path]::GetFullPath((Join-Path $SenderDir $rel))
      $root = [IO.Path]::GetFullPath($SenderDir)
      if (-not $file.StartsWith($root, [StringComparison]::OrdinalIgnoreCase) -or -not (Test-Path -LiteralPath $file)) {
        $res.StatusCode = 404
        $bytes = [Text.Encoding]::UTF8.GetBytes('Not found')
      } else {
        $bytes = [IO.File]::ReadAllBytes($file)
        $res.ContentType = Get-ContentType $file
        $res.StatusCode = 200
      }
      $res.ContentLength64 = $bytes.Length
      $res.OutputStream.Write($bytes, 0, $bytes.Length)
    } catch {
      $res.StatusCode = 500
    } finally {
      $res.OutputStream.Close()
    }
  }
} finally {
  $listener.Stop()
}
