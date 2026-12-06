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

# 用 cmd 做重定向，避免 PowerShell 的编码转换破坏 SQL 文件
cmd /c "docker exec $Container mysqldump -u$User -p$Password --single-transaction --routines --triggers --databases $Database > `"$file`""
if ($LASTEXITCODE -ne 0) {
    throw "mysqldump 执行失败，请确认容器 $Container 正在运行"
}
if (-not (Test-Path $file) -or (Get-Item $file).Length -eq 0) {
    throw "备份文件为空: $file"
}

$size = [math]::Round((Get-Item $file).Length / 1MB, 2)
Write-Host "备份完成: $file ($size MB)"
