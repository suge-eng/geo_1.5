param(
    [string]$Container = "geo4-mysql",
    [string]$Database = "geo_backend",
    [string]$User = "root",
    [string]$Password = "123456",
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path (Split-Path -Parent $PSScriptRoot) "backups"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$timestamp = Get-Date -Format "yyyyMMdd_HHmmss"
$file = Join-Path $OutDir "${Database}_$timestamp.sql"

Write-Host "开始备份 $Database -> $file"

# 用 Start-Process 把 mysqldump 的 stdout/stderr 分别重定向到临时文件。
# 这样既不会被「命令行密码不安全」的警告打断，也不会被 PowerShell 的编码转换破坏 SQL。
$tempOut = [System.IO.Path]::GetTempFileName()
$tempErr = [System.IO.Path]::GetTempFileName()
$dockerArgs = @(
    "exec", $Container, "mysqldump", "-u$User", "-p$Password",
    "--single-transaction", "--routines", "--triggers", "--databases", $Database
)
$p = Start-Process docker -ArgumentList $dockerArgs -RedirectStandardOutput $tempOut -RedirectStandardError $tempErr -NoNewWindow -Wait -PassThru
if ($p.ExitCode -ne 0) {
    $errText = Get-Content $tempErr -Raw -ErrorAction SilentlyContinue
    Remove-Item $tempOut, $tempErr -ErrorAction SilentlyContinue
    throw "mysqldump 执行失败: $errText"
}
Copy-Item $tempOut $file -Force
Remove-Item $tempOut, $tempErr -ErrorAction SilentlyContinue

if (-not (Test-Path $file) -or (Get-Item $file).Length -eq 0) {
    throw "备份文件为空: $file"
}

$size = [math]::Round((Get-Item $file).Length / 1MB, 2)
Write-Host "备份完成: $file ($size MB)"
