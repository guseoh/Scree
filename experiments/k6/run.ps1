param([string]$name,[int]$v,[string]$route='n-plus-one',[string]$duration='12s',[int]$rate=0,[int]$minutes=0,[bool]$capture=$true)
$ErrorActionPreference='Stop'
if ($name -notmatch '^[a-zA-Z0-9_-]+$' -or (Test-Path "$name.json") -or (Test-Path "$name.path")) {
    throw "Use a new run name"
}
$k=(Get-Command k6 -CommandType Application).Source
$c='http://127.0.0.1:18424/internal/scree/captures'
if($capture){
 $r=Invoke-RestMethod "$c/start" -Method Post -ContentType application/json -Body (@{label=$name;sqlFingerprintMode='NORMALIZED';bufferCapacity=32768}|ConvertTo-Json)
 $r.eventsPath |Set-Content "$name.path"
}
try {
 & $k run --no-usage-report --quiet -e "VUS=$v" -e "DUR=$duration" -e "LABEL=$name" -e "ROUTE=$route" -e "RATE=$rate" -e "MIN=$minutes" "$PSScriptRoot/orders.js" *> "$name.log"
 if($LASTEXITCODE){Get-Content "$name.log" -Tail 3;throw "k6 failed"}
} finally {
 if($capture){Invoke-RestMethod "$c/stop" -Method Post |Out-Null}
}
$m=(Get-Content "$name.json" -Raw|ConvertFrom-Json).metrics
$last=if($capture){Get-Content $r.eventsPath -Tail 1|ConvertFrom-Json}
"$name $($m.http_reqs.values.count) $([math]::Round($m.http_reqs.values.rate,1)) $([math]::Round($m.http_req_duration.values.'p(95)',2)) $($m.checks.values.fails) $($last.dropped)"
