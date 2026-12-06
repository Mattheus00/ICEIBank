# ICEIBank

Banco particionado em 3 agências (Java 21 + Spring Boot).  
Sprint 4: persistência atômica, Docker Compose, Two-Phase Commit (2PC), LocalStack e Saga opcional.

## Pré-requisitos

- Docker Desktop (WSL 2) com `docker` e `docker compose` no PATH
- Conta LocalStack (plano Hobby) e Auth Token no `.env`
- Node.js (só para `agencia/transacoes.js`)

```powershell
Copy-Item .env.example .env
# Edite .env: TOKEN_INTERNO e LOCALSTACK_AUTH_TOKEN
```

## Subir as 3 agências (containers)

```powershell
cd c:\Users\Matheus\Documents\ICEIBank
docker compose up --build -d
docker compose ps
```

Portas: `4000`, `4001`, `4002`. Volumes `dados-0/1/2` preservam o estado em `/dados`.

Login JWT: `admin` / `admin123`  
Partição: conta `id % 3`. A **líder Bully** coordena o 2PC.

### Transferência (2PC)

Qualquer agência aceita `POST /transferencias` (JWT). Se não for a líder, encaminha para ela.

- `200` + `resultado=COMMIT`
- `422` + `resultado=ABORT` (motivos)
- `503` sem líder / coordenador inacessível. Neste último caso a resposta traz `txId` e `"resultado":"INDETERMINADO"`: nada foi aplicado ou o 2PC resolverá sozinho.

`GET /transferencias/{txId}` (JWT) devolve o resultado real de uma transferência, consultando a agência que a coordenou. Responde 404 se nenhuma agência a conhece, ou 503 se alguma estiver fora do ar.

Saga (funcionalidade extra): body com `"modo":"SAGA"`. Responde `200` (COMMIT), `422` (ABORT, com débito compensado se houve) ou `202` (`PENDENTE`, quando o resultado de um passo ainda é desconhecido). Outro valor de `modo` dá `400`.

### Rotas internas (token `x-token-interno`)

Protegidas: `POST /bully/eleicao`, `POST /bully/coordenador`, `/2pc/**`, `/saga/**`.  
Públicas: `GET /bully/lider`, `/health`, `/auth/login`.

### Injeção de falhas (Parte D)

```powershell
docker compose down
$env:FALHA_2PC_0 = "participante-apos-votar"
docker compose up -d
# pontos: participante-apos-votar | participante-antes-de-aplicar |
#         coordenador-antes-de-decidir | coordenador-apos-decidir
docker compose exec agencia-0 sh -c "rm -f /dados/falha-*"
Remove-Item Env:FALHA_2PC_0
```

### Observabilidade

```powershell
$env:TOKEN_INTERNO = "troque-este-segredo"
node agencia/transacoes.js
. .\scripts\sprint4.ps1
$t = Login-Icei 0
Soma-Saldos $t @(0,1)
```

## Nuvem local (LocalStack)

```powershell
.\scripts\empacotar-lambdas.ps1
docker compose --profile nuvem up --build -d
Invoke-RestMethod http://localhost:4566/_localstack/health
docker compose exec localstack sh /scripts/init.sh
```

Fluxo: SNS → SQS → Lambda `gerar-comprovante` → S3 + DynamoDB.  
Consulta: Lambda `consultar-comprovante` via API Gateway (URL impressa pelo `init.sh`).

Se o LocalStack estiver parado, a transferência 2PC continua; só o comprovante falha (`NUVEM_PUBLICACAO_FALHOU`).

## Testes unitários

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21_windows-x64_bin\jdk-21.0.8"
$env:TOKEN_INTERNO = "troque-este-segredo"
mvn -f agencia/pom.xml test
```

## App Flutter (`app_mobile/`)

Não muda neste sprint. Transferência agora pode demorar mais ou voltar `422`/`503`; o cliente já mostra o campo `erro`.

```powershell
$env:PATH = "C:\Users\Matheus\flutter\bin;$env:PATH"
cd app_mobile
flutter run -d chrome
```

## Evidências

`evidencias/sprint1/` … `evidencias/sprint4/` (ver lista em `Roteiro-4.md` §4.2).

## Limitações (didáticas)

- Persistência grava o arquivo inteiro a cada mudança (não é WAL de produção).
- Relógio vetorial não é persistido (reinicia em zero).
- Bloqueio clássico do 2PC se o coordenador cair após votos SIM.
- Comprovante SNS é melhor esforço (sem outbox neste sprint).
