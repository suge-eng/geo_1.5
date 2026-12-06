$ErrorActionPreference = "Continue"
foreach ($p in 8080..8084) {
    try {
        $r = Invoke-RestMethod "http://localhost:$p/actuator/health" -TimeoutSec 3
        "{0}  UP    {1}" -f $p, $r.status
    } catch {
        "{0}  DOWN" -f $p
    }
}
