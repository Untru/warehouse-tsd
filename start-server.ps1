param(
    [int]$Port = 8080,
    [string]$BindHost = "127.0.0.1"
)

Write-Host "Запуск Warehouse BFF на http://$BindHost`:$Port ..." -ForegroundColor Cyan
python "$PSScriptRoot\warehouse-bff\run.py" --host $BindHost --port $Port
