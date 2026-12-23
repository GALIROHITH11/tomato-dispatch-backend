param([string]$Url = "http://localhost:8080")
$secret = "whsec_aiopen_r2_test"

function Call($method, $path, $token, $body, $extra = @{}) {
    $h = @{}
    foreach ($k in $extra.Keys) { $h[$k] = $extra[$k] }
    if ($token) { $h["Authorization"] = "Bearer $token" }
    $p = @{ UseBasicParsing = $true; Method = $method; Uri = "$Url$path"; ContentType = "application/json"; Headers = $h }
    if ($body) { $p.Body = $body }
    try {
        $r = Invoke-WebRequest @p
        return [pscustomobject]@{ Code = [int]$r.StatusCode; Json = ($r.Content | ConvertFrom-Json) }
    } catch {
        return [pscustomobject]@{ Code = [int]$_.Exception.Response.StatusCode; Json = $null }
    }
}
function Check($name, $got, $want) {
    if ("$got" -eq "$want") { Write-Host "PASS  $name" -ForegroundColor Green }
    else { Write-Host "FAIL  $name (got $got, wanted $want)" -ForegroundColor Red }
}
function Sign($payload, $t) {
    $h = New-Object System.Security.Cryptography.HMACSHA256
    $h.Key = [Text.Encoding]::UTF8.GetBytes($secret)
    $bytes = $h.ComputeHash([Text.Encoding]::UTF8.GetBytes("$t.$payload"))
    return (($bytes | ForEach-Object { $_.ToString("x2") }) -join "")
}
function Pay($orderId, $amount, $eventId, $sigOverride) {
    $payload = '{"id":"' + $eventId + '","type":"payment.succeeded","data":{"order_id":"' + $orderId + '","amount":' + $amount + '}}'
    $t = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $sig = if ($sigOverride) { $sigOverride } else { Sign $payload $t }
    return Call "POST" "/api/payments/webhook" $null $payload @{ "X-Signature" = "t=$t,v1=$sig" }
}

$actors = (Call "POST" "/api/eval/actors" $null '{"riders":1,"restaurants":1,"customers":1,"near":{"lat":12.97,"lng":77.59},"rider_capacity":2}').Json
$cust = $actors.customers[0].token
$rest = $actors.restaurants[0]
$rider = $actors.riders[0].token

$body = '{"restaurant_id":"' + $rest.id + '","items":[{"name":"Biryani","quantity":2,"price":250}],"delivery_location":{"lat":12.98,"lng":77.6}}'
$key = [guid]::NewGuid().ToString()

$a = Call "POST" "/api/orders" $cust $body @{ "Idempotency-Key" = $key }
Check "create order" $a.Code 201
Check "order total" (([decimal]$a.Json.total) -eq 500) $true
$id = $a.Json.id
$b = Call "POST" "/api/orders" $cust $body @{ "Idempotency-Key" = $key }
Check "same key returns same order" "$($b.Code) $($b.Json.id)" "200 $id"
$c = Call "POST" "/api/orders" $cust ($body -replace "Biryani", "Dosa") @{ "Idempotency-Key" = $key }
Check "same key, different body rejected" $c.Code 422
Check "missing key rejected" (Call "POST" "/api/orders" $cust $body).Code 400
Check "rider cannot place order" (Call "POST" "/api/orders" $rider $body @{ "Idempotency-Key" = "x1" }).Code 403
Check "no token" (Call "GET" "/api/orders/$id" $null $null).Code 401

Check "accept before payment blocked" (Call "POST" "/api/orders/$id/status" $rest.token '{"status":"ACCEPTED"}').Code 409
Check "forged webhook rejected" (Pay $id 500 "evt_$key" ("0" * 64)).Code 401
Check "wrong amount rejected" (Pay $id 499 "evt_bad_$key" $null).Code 422
Check "valid webhook accepted" (Pay $id 500 "evt_$key" $null).Code 200
Check "replayed webhook rejected" (Pay $id 500 "evt_$key" $null).Code 409
Check "payment recorded" (Call "GET" "/api/orders/$id" $cust $null).Json.payment_status "PAID"

Check "customer cannot accept" (Call "POST" "/api/orders/$id/status" $cust '{"status":"ACCEPTED"}').Code 403
Check "restaurant accepts" (Call "POST" "/api/orders/$id/status" $rest.token '{"status":"ACCEPTED"}').Json.status "ACCEPTED"
Check "accept twice is illegal" (Call "POST" "/api/orders/$id/status" $rest.token '{"status":"ACCEPTED"}').Code 409
Check "restaurant cannot mark PICKED_UP" (Call "POST" "/api/orders/$id/status" $rest.token '{"status":"PICKED_UP"}').Code 403
Check "restaurant marks READY" (Call "POST" "/api/orders/$id/status" $rest.token '{"status":"READY"}').Json.status "READY"
Check "unassigned rider cannot pick up" (Call "POST" "/api/orders/$id/status" $rider '{"status":"PICKED_UP"}').Code 403

$k2 = [guid]::NewGuid().ToString()
$o2 = (Call "POST" "/api/orders" $cust $body @{ "Idempotency-Key" = $k2 }).Json.id
Check "customer cancels own order" (Call "POST" "/api/orders/$o2/status" $cust '{"status":"CANCELLED"}').Json.status "CANCELLED"
Check "cancelled order cannot move" (Call "POST" "/api/orders/$o2/status" $rest.token '{"status":"ACCEPTED"}').Code 409
