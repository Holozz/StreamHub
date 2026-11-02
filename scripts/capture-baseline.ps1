param(
    [string[]]$ComposeFiles=@('docker-compose.yml','docker-compose.capacity.yml'),
    [string]$Prometheus='http://localhost:9090',
    [string]$OutputDirectory='load-tests/results'
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$out=Join-Path $root $OutputDirectory
New-Item -ItemType Directory -Force $out | Out-Null
$compose=@('compose')
foreach($file in $ComposeFiles){$compose+=@('-f',(Join-Path $root $file))}
$ids=& docker @compose ps -q
if ($LASTEXITCODE -ne 0) {throw 'Cannot capture a baseline without the running Docker environment.'}
$snapshot=@{utc=[DateTime]::UtcNow.ToString('o');commit=(& git -C $root rev-parse HEAD);dirty=[bool](& git -C $root status --porcelain);compose=$ComposeFiles;containers=@();queries=@{}}
foreach($id in $ids) {
    $container=(& docker inspect $id | ConvertFrom-Json)[0]
    $safe=@($container.Config.Env | Where-Object {$_ -match '^(JAVA_OPTS|JAVA_OPT_EXT|JVM_XMX|AUTH_DB_POOL_MAX_SIZE|USER_DB_POOL_MAX_SIZE|LIVE_DB_POOL_MAX_SIZE|ROCKETMQ_CONSUME_THREAD_MAX|STREAMHUB_TRAFFIC_MAX_INFLIGHT|STREAMHUB_MAX_SESSIONS|STREAMHUB_SEND_THREADS|STREAMHUB_SEND_NODE_BYTES|CHAT_ROOM_RATE|GATEWAY_IP_RATE)='})
    $snapshot.containers+=@{name=$container.Name;image=$container.Image;nanoCpus=$container.HostConfig.NanoCpus;memory=$container.HostConfig.Memory;parameters=$safe}
}
foreach($query in @('up','hikaricp_connections_pending','streamhub_realtime_send_bytes','streamhub_mq_consumer_lag','streamhub_mq_outbox_oldest_age_seconds','jvm_memory_used_bytes')) {
    $snapshot.queries[$query]=Invoke-RestMethod "$Prometheus/api/v1/query?query=$([Uri]::EscapeDataString($query))"
}
$file=Join-Path $out ([DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ')+'-baseline.json')
$snapshot | ConvertTo-Json -Depth 15 | Set-Content $file
Write-Output $file
