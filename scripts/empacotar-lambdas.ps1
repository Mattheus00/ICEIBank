$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force -Path serverless/build | Out-Null

Compress-Archive -Path serverless/gerar-comprovante/index.mjs `
  -DestinationPath serverless/build/gerar-comprovante.zip -Force

Compress-Archive -Path serverless/consultar-comprovante/index.mjs `
  -DestinationPath serverless/build/consultar-comprovante.zip -Force

Write-Host "Zips em serverless/build/"
Get-ChildItem serverless/build/*.zip | Select-Object Name, Length
