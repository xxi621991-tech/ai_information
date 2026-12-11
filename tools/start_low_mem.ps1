<#
.SYNOPSIS
低内存方式启动 AI 事件聚合后端（无需打开 VS Code），支持常规浏览模式与“开机补采完自动退出”模式。

.DESCRIPTION
1. 常规模式（默认）：限制 JVM 内存（默认最大堆 256MB + SerialGC），启动 5 秒后按高条数（默认每源 12 条）自动补采过夜资讯，
   并保持本地 HTTP 服务运行供前端浏览。
2. 补采退出模式（-CatchUpOnly）：执行一轮完整补采（采集 + 语义聚类 + 结构化提取），完成后自动优雅关闭 Spring/H2 并退出，
   平时不占任何本机内存。

.EXAMPLE
.\start_low_mem.ps1 -CatchUpOnly
.\start_low_mem.ps1 -CatchUpOnly -Limit 15
.\start_low_mem.ps1 -Limit 12 -MaxHeapMb 256
.\start_low_mem.ps1 -Rebuild -CatchUpOnly
#>
[CmdletBinding()]
param(
    [switch]$CatchUpOnly,
    [ValidateRange(1, 20)]
    [int]$Limit = 12,
    [ValidateRange(128, 1024)]
    [int]$MaxHeapMb = 256,
    [ValidateRange(1, 65535)]
    [int]$Port = 8080,
    [ValidateRange(0, 600000)]
    [int]$InitialDelayMs = 5000,
    [switch]$Rebuild
)

$ErrorActionPreference = 'Stop'

$implRoot = Split-Path -Parent $PSScriptRoot
$backendDir = Join-Path $implRoot 'backend'
$envFile = Join-Path $backendDir '.env'
$jarPath = Join-Path $backendDir 'target\ai-event-aggregation-backend-0.5.0-SNAPSHOT.jar'

if (-not (Test-Path -LiteralPath $backendDir)) {
    Write-Error "未找到后端目录: $backendDir"
    exit 1
}

if (-not (Test-Path -LiteralPath $envFile)) {
    Write-Error "未找到 backend/.env，请先按 backend/README.md 生成 APP_JWT_SECRET。"
    exit 1
}

# 防止并发打开同一 H2 文件数据库（backend/data/ai_events.mv.db）
$runningBackend = Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and ($_.CommandLine -match 'ai-event-aggregation-backend|AiEventAggregationApplication') }
if ($runningBackend) {
    $pids = ($runningBackend | ForEach-Object { $_.ProcessId }) -join ', '
    Write-Error "检测到后端已在运行 (PID: $pids)。为保护 H2 文件库，请勿同时启动第二个后端实例。"
    exit 1
}

if (-not $CatchUpOnly) {
    $portInUse = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
    if ($portInUse) {
        Write-Error "端口 $Port 已被占用，请先关闭占用进程或通过 -Port 指定其他端口。"
        exit 1
    }
}

if ($Rebuild -or -not (Test-Path -LiteralPath $jarPath)) {
    Write-Host "[低内存启动] 正在打包后端 JAR（跳过测试以节省内存与时间）..." -ForegroundColor Cyan
    Push-Location $backendDir
    try {
        & mvn -B -ntp package -DskipTests
        if ($LASTEXITCODE -ne 0) {
            Write-Error "Maven 打包失败 (退出码 $LASTEXITCODE)。"
            exit $LASTEXITCODE
        }
    } finally {
        Pop-Location
    }
}

$javaExe = 'D:\java\java21\bin\java.exe'
if (-not (Test-Path -LiteralPath $javaExe)) {
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if (-not $cmd) {
        Write-Error "未找到 Java 可执行文件，请检查 PATH 或 D:\java\java21\bin\java.exe。"
        exit 1
    }
    $javaExe = $cmd.Source
}

# 这里只配置即将启动的 Java 子进程。
# 工作目录固定到 backend，便于相对路径找到数据库和采集器。
$startInfo = New-Object System.Diagnostics.ProcessStartInfo
$startInfo.FileName = $javaExe
$startInfo.WorkingDirectory = $backendDir
$startInfo.UseShellExecute = $false

# 安全读取 backend/.env 到子进程环境变量（绝不打印任何键或值）
$hasJwtSecret = $false
foreach ($rawLine in [System.IO.File]::ReadLines($envFile)) {
    $line = $rawLine.Trim()
    if (-not $line -or $line.StartsWith('#')) { continue }
    $eqIndex = $line.IndexOf('=')
    if ($eqIndex -lt 1) { continue }
    $key = $line.Substring(0, $eqIndex).Trim()
    $val = $line.Substring($eqIndex + 1).Trim()
    if (($val.StartsWith('"') -and $val.EndsWith('"')) -or ($val.StartsWith("'") -and $val.EndsWith("'"))) {
        if ($val.Length -ge 2) { $val = $val.Substring(1, $val.Length - 2) }
    }
    if ($key) {
        $startInfo.Environment[$key] = $val
        if ($key -eq 'APP_JWT_SECRET' -and $val.Length -gt 0) { $hasJwtSecret = $true }
    }
}

if (-not $hasJwtSecret) {
    Write-Error "backend/.env 中缺少 APP_JWT_SECRET，已中止启动。"
    exit 1
}

$startInfo.Environment['APP_COLLECTOR_LIMIT'] = [string]$Limit
$startInfo.Environment['APP_COLLECTOR_SCHEDULE_ENABLED'] = 'true'
$startInfo.Environment['APP_COLLECTOR_INITIAL_DELAY_MS'] = [string]$InitialDelayMs

if ($CatchUpOnly) {
    $startInfo.Environment['APP_COLLECTOR_RUN_ONCE_AND_EXIT'] = 'true'
    $startInfo.Environment['PORT'] = '0'
} else {
    $startInfo.Environment['APP_COLLECTOR_RUN_ONCE_AND_EXIT'] = 'false'
    $startInfo.Environment['PORT'] = [string]$Port
}

# 控制本地 Java 内存与日志编码。
# 最大堆大小和类元数据空间是两项独立的限制。
$jvmArgs = @(
    '-Xms64m',
    "-Xmx${MaxHeapMb}m",
    '-XX:MaxMetaspaceSize=160m',
    '-XX:+UseSerialGC',
    '-Dstdout.encoding=UTF-8',
    '-Dstderr.encoding=UTF-8',
    '-Dlogging.charset.console=UTF-8',
    '-jar',
    "`"$jarPath`""
)
$startInfo.Arguments = ($jvmArgs -join ' ')

$modeText = if ($CatchUpOnly) { "单次补采并自动退出 (每源最多 $Limit 条)" } else { "低内存常驻服务 http://127.0.0.1:$Port (启动 $($InitialDelayMs/1000)s 后自动补采每源 $Limit 条)" }
Write-Host "[低内存启动] 模式: $modeText | JVM 堆上限: ${MaxHeapMb}MB (SerialGC)" -ForegroundColor Green

$proc = New-Object System.Diagnostics.Process
$proc.StartInfo = $startInfo
[void]$proc.Start()
# 脚本等 Java 结束后再返回同一个退出码，调用方能知道补采的最终结果。
$proc.WaitForExit()
exit $proc.ExitCode
