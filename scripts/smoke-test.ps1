param(
    [string]$HostName = "localhost"
)

$ErrorActionPreference = "Stop"
$failed = New-Object System.Collections.Generic.List[string]

Write-Host "=== 1. 检查 5 个服务的健康端点 ==="
foreach ($port in 8080..8084) {
    $url = "http://${HostName}:$port/actuator/health"
    try {
        $response = Invoke-RestMethod -Uri $url -TimeoutSec 5
        if ($response.status -eq "UP") {
            Write-Host "[OK]   $url"
        } else {
            Write-Host "[FAIL] $url -> $($response.status)"
            $failed.Add($url)
        }
    } catch {
        Write-Host "[FAIL] $url -> $($_.Exception.Message)"
        $failed.Add($url)
    }
}

Write-Host "=== 2. 检查任务池接口 ==="
try {
    $pool = Invoke-RestMethod -Uri "http://${HostName}:8080/api/rpa/pool" -TimeoutSec 5
    Write-Host "[OK]   /api/rpa/pool -> code=$($pool.code)"
} catch {
    Write-Host "[FAIL] /api/rpa/pool -> $($_.Exception.Message)"
    $failed.Add("/api/rpa/pool")
}

if ($failed.Count -gt 0) {
    Write-Host ""
    Write-Host "冒烟测试失败，共 $($failed.Count) 项："
    $failed | ForEach-Object { Write-Host "  - $_" }
    exit 1
}

Write-Host ""
Write-Host "冒烟测试全部通过"
