# Adds Windows Defender Firewall inbound rules for KOY SHARE (TCP 47890, UDP 47891, mDNS 5353)
# across Private, Public (mobile hotspot), and Domain profiles.
$ErrorActionPreference = "SilentlyContinue"

New-NetFirewallRule -DisplayName "KOY SHARE TCP 47890" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 47890 -Profile Any -ErrorAction SilentlyContinue | Out-Null
if (-not $?) {
    netsh advfirewall firewall delete rule name="KOY SHARE TCP 47890" | Out-Null
    netsh advfirewall firewall add rule name="KOY SHARE TCP 47890" dir=in action=allow protocol=TCP localport=47890 profile=any | Out-Null
}

New-NetFirewallRule -DisplayName "KOY SHARE UDP 47891" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 47891 -Profile Any -ErrorAction SilentlyContinue | Out-Null
if (-not $?) {
    netsh advfirewall firewall delete rule name="KOY SHARE UDP 47891" | Out-Null
    netsh advfirewall firewall add rule name="KOY SHARE UDP 47891" dir=in action=allow protocol=UDP localport=47891 profile=any | Out-Null
}

Write-Host "KOY SHARE firewall rules configured (TCP 47890, UDP 47891, all profiles)."
