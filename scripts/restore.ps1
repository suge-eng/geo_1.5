param(
    [Parameter(Mandatory = $true)]
    [string]$File,
    [string]$Container = "geo4-mysql",
    [string]$User = "root",
    [string]$Password = "123456"
)

$ErrorActionPreference = "Stop"
if (-not (Test-Path $File)) {
    throw "备份文件不存在: $File"
}

Write-Host "警告：恢复会覆盖现有数据，请确认已停止所有写请求。"
$confirm = Read-Host "输入 RESTORE 继续"
if ($confirm -ne "RESTORE") {
    Write-Host "已取消"
    exit 0
}

# 用 Start-Process 把备份文件作为 stdin 交给 mysql，保留原始字节，避免编码问题
$args = @("exec", "-i", $Container, "mysql", "-u$User", "-p$Password")
$p = Start-Process docker -ArgumentList $args -RedirectStandardInput $File -NoNewWindow -Wait -PassThru
if ($p.ExitCode -ne 0) {
    throw "恢复失败，请检查容器状态和备份文件"
}

Write-Host "恢复完成: $File"
Write-Host "下一步：启动服务，执行冒烟脚本 scripts\smoke-test.ps1"
