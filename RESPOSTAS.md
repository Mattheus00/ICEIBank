# RESPOSTAS - ICEIBank Sprint 1

## Funcionalidade adicional

Implementei o endpoint GET /contas/{id}/historico.

Ele pega os eventos do arquivo .jsonl da agencia e filtra os que tem a ver com aquela conta (criar, deposito, saque, transferencia etc).

Escolhi isso porque facilita ver o que aconteceu em cada conta sem precisar abrir o log inteiro na mao.

---

## Parte B (6.4)

1) Por que usa max(contador_local, timestampRecebido) + 1?

Porque se so adotasse o timestamp recebido, o relogio local poderia voltar pra tras. Ex: se eu ja estou no 10 e recebo 3, nao faz sentido ir pra 3. O max garante que fica o maior dos dois, e o +1 marca o recebimento como um evento novo.

2) Agencia 0 no contador 10 recebe timestamp 3. Qual o novo valor?

max(10, 3) + 1 = 11.

Isso mostra que agencia que processa mais eventos fica com o contador maior. Quando uma mais lenta manda mensagem, a rapida nao diminui o relogio dela.

---

## Parte D (8.3)

1) Por que na transferencia local nao usa aoEnviar/aoReceber?

Porque e tudo na mesma agencia, no mesmo processo. Nao tem mensagem indo de um processo pro outro. Debito e credito sao so eventos locais. Entre agencias tem chamada REST, ai precisa anexar o timestamp no envio e atualizar no destino.

2) Depois da falha conhecida, o saldo da origem foi revertido?

Nao. O debito ja tinha sido feito e nao volta. O credito remoto nao acontece. Fica inconsistente de proposito nesse sprint, e registra TRANSFERENCIA_FALHOU no log.

3) Duas formas de corrigir no Sprint 4:

- 2PC: as duas agencias preparam e so confirmam se as duas toparem; se uma falhar, cancela.
- Saga: faz os passos em sequencia e, se der ruim no meio, roda uma compensacao (tipo estornar o debito).

---

## Parte E (10.3)

Observacao do teste:
Apareceram eventos com o mesmo timestampLamport em agencias diferentes. Sao concorrentes, um nao causou o outro. A ordem pela horaParede tambem nao bate necessariamente com a ordem do Lamport.

1) Se vejo timestamps diferentes, isso prova que um influenciou o outro?

Nao. Lamport garante so um lado: se A aconteceu antes de B causalmente, ts(A) < ts(B). O contrario nao vale. Pode ser so concorrente e o numero ficou diferente.

2) Lamport sozinho da pra saber com certeza se dois eventos sao concorrentes?

Nao. Por isso no Sprint 2 entra o relogio vetorial, que consegue mostrar melhor quando dois eventos sao independente.

---

## Parte F (11.3)

Decisoes:
- Login com usuario/senha em memoria: admin / admin123 (sem banco ainda).
- Token JWT com expiracao (5 minutos).
- A rota creditar-remoto nao usa o JWT do usuario. Usa o header X-Internal-Token entre as agencias. Achei melhor assim porque e chamada interna, nao precisa carregar o token da pessoa do frontend.

1) Autenticacao vs autorizacao?

Autenticacao e quem voce e. Autorizacao e o que voce pode fazer. No meu codigo eu verifico se o token e valido (autenticacao). Ainda nao tem regra de "so pode sacar da sua conta" - qualquer usuario logado consegue mexer nas contas da agencia.

2) Por que nao precisa consultar banco pra validar o JWT?

Porque a assinatura com a chave secreta ja prova se o token e verdadeiro. Isso escala melhor do que guardar sessao em memoria no servidor.

3) Se a chave secreta vazar?

Quem tiver a chave consegue fabricar token valido e se passar por usuario autenticado ate trocar a chave.

---

## Parte G (12.3)

1) Como o frontend lembra do token?

Depois do login salva no localStorage. Nas proximas requisicoes a funcao apiFetch coloca Authorization: Bearer com esse token.

2) Se o token expirar no meio do uso?

A API devolve 401. O frontend mostra o erro na tela, apaga o token e a pessoa precisa logar de novo.

3) Onde fica o MVC no frontend?

Model: os dados (token, url da agencia, JSON da API).
View: o HTML e o CSS.
Controller: o app.js, que pega o clique/submit e chama a API.

Nao e um MVC certinho de framework, mas da pra separar assim.

---

## Sprint 2 - funcionalidade adicional

Dead-letter: quando o credito remoto chega e a conta nao existe, a mensagem nao e descartada. Ela vai para a fila `fila-agencia-X.dlq` (exchange `iceibank.dlx`) e o log grava `CREDITO_REMOTO_FALHOU` e `DEAD_LETTER`.

Escolhi isso porque o teste de resiliencia do sprint mostra exatamente esse caso: a fila guarda a mensagem, mas a conta em memoria some se a agencia reinicia.

---

## Sprint 3 - funcionalidade adicional

Indicador de agencias ativas no app Flutter. A cada 3 segundos o app consulta `/health` das tres agencias e mostra se responde ou nao, o horario da ultima consulta e marca a lider (vindo do painel Bully).

Escolhi isso porque reaproveita o endpoint que ja existia e ajuda na demonstracao do failover: derruba a agencia 2 e o indicador muda sozinho. "Nao responde" e so a observacao do cliente - nao prova sozinho que o processo morreu.

---

## Parte B (6.4) - relogio vetorial

1) Se forem 10 agencias, cada mensagem carrega um vetor de 10 numeros. O tamanho cresce com o numero de processos. Para 3 ou 10 agencias isso e barato. Em um sistema enorme (milhares de processos) o vetor fica grande e custa mais para enviar e comparar. Por isso existe o relogio vetorial com versoes mais compactas, mas aqui nao e problema.

2) V1 = [3, 1, 0] e V2 = [3, 2, 0]. Posicao a posicao: 3<=3, 1<=2, 0<=0, e eles sao diferentes. Entao V1 aconteceu antes de V2.

3) V1 = [3, 1, 0] e V2 = [1, 3, 0]. Na posicao 0, 3 > 1. Na posicao 1, 1 < 3. Nenhum vetor e menor ou igual ao outro em todas as posicoes. Sao concorrentes.

---

## Parte C (7.5) - mensageria

1) Quando a agencia de destino volta, o RabbitMQ entrega a mensagem que ficou na fila. O credito so e aplicado se a conta ainda existir na memoria. Se a agencia reiniciou, a conta sumiu. A mensagem chega, o log mostra CREDITO_REMOTO_FALHOU e ela vai para a dead-letter. A mensageria nao falhou: a conta e que nao estava mais la.

2) Melhorou: a mensagem nao se perde se a agencia estiver fora do ar no momento da transferencia. A resposta 200 agora so significa "publiquei", nao "o dinheiro ja caiu". Continua aberto: conta so em memoria, e nao ha atomicidade (o debito ja foi feito mesmo se o credito falhar).

3) O consumidor da fila nao usa JWT porque nao passa pelo HTTP. Quem publica e outra agencia, usando a URL do CloudAMQP. No lab isso e aceitavel, mas se a URL vazar qualquer pessoa consegue publicar credito falso. A seguranca aqui e a senha do broker, nao o token do usuario.

---

## Parte D (8.3) - linha do tempo causal

1) O Lamport e um numero so. ts(A) < ts(B) nao prova que A causou B. O vetorial guarda o que cada agencia ja viu. Da para comparar posicao a posicao e concluir "antes" ou "concorrente" com certeza.

2) Criar uma conta na agencia 0 e criar outra na agencia 1, sem transferencia entre elas, gera dois vetores que o script marca como CONCORRENTES. Faz sentido: um nao causou o outro. Ja o debito da transferencia e o credito remoto nao devem aparecer nessa lista, porque o credito carrega o vetor do envio (aoReceber).

3) Comparar todos os pares e O(n^2). Com milhoes de eventos fica pesado. Daria para guardar so os vetores recentes, comparar por agencia, ou usar uma estrutura que descarte pares que ja se sabe que sao ordenados.

---

## Sprint 3 - Parte A (5.5 - Bully)

1) **Por que vence o maior ID? A regra poderia ser invertida?**

Cada agência consulta somente IDs maiores e desiste de se eleger quando algum responde. A maior agência ativa não encontra candidato superior e anuncia a coordenação. A regra poderia privilegiar o menor ID, desde que TODOS os participantes invertessem as comparações e a direção das mensagens. O importante é uma prioridade única, determinística e compartilhada.

2) **Mais de uma declaração de liderança na subida é um bug?**

Pode ser transitório: uma agência começa sozinha, assume, e depois outra de maior ID entra. A captura `historico-lideranca.png` registra 0 → 1 → 2 em uma rodada de subida. Isso demonstra mudanças durante a inicialização, mas não prova que os três processos tenham começado simultaneamente. Depois da comunicação estabilizar, todos devem reconhecer o maior ID ativo. Divergência persistente exige investigação. A correção rejeita anúncios inferiores ao próprio ID e repete a eleição se um candidato maior respondeu sem anunciar.

3) **Qual é o risco das rotas sem autenticação?**

É um risco real: um processo com acesso às portas pode disparar eleições ou enviar anúncios falsos, afetando disponibilidade e liderança. No laboratório as rotas Bully ficam públicas para o exercício; isso não seria adequado em produção. Seriam necessárias autenticação entre serviços e restrições de rede. JWT do usuário continua obrigatório nas operações bancárias.

---

## Sprint 3 - Parte B (6.4 - heartbeat e failover)

1) **Intervalo de 100 ms ou 60 segundos?**

100 ms detecta problemas mais cedo, mas aumenta tráfego, CPU e eleições desnecessárias diante de oscilações. 60 segundos reduz as consultas, mas demora para perceber uma queda. O código usa intervalo de 3 segundos e timeout HTTP de 1 segundo. A latência real de recuperação inclui espera até o próximo heartbeat, timeouts, eleição e anúncio; não é exatamente 3 segundos.

2) **É desejável a agência que retorna tomar a liderança?**

No Bully isso mantém a prioridade determinística, mas causa outra troca mesmo quando a líder atual funciona. Em um sistema no qual a líder coordena operações, a troca pode interromper trabalho em andamento ou exigir recuperação de transações. Nesta sprint a liderança é apenas informativa; não há coordenação bancária nem replicação de contas.

3) **O que ocorre se a rede demorar mais que o timeout?**

Uma agência viva pode ser suspeita de falha. Podem ocorrer eleições extras e divergência temporária. Receber OK de uma agência maior e não receber seu anúncio em 5 segundos agora deixa a liderança desconhecida; o heartbeat dispara nova eleição. Isso evita assumir a liderança apenas pelo anúncio ausente, mas não resolve partições de rede.

---

## Sprint 3 - Parte C (7.3 - histórico de lideranças)

1) **Quantas trocas ocorreram durante a subida e qual o custo?**

Na primeira sequência da captura existente `historico-lideranca.png`, a ordem é 0 → 1 → 2: duas trocas depois da primeira eleição. A imagem contém também outra rodada de subida e a passagem posterior de 2 para 1; não se deve contar tudo como uma única inicialização. As trocas geram chamadas de eleição/anúncio, gravações de logs e tempo até estabilizar. O histórico ordena por hora de parede para apresentação, sem provar ordem causal total entre máquinas. A captura é anterior às correções e deve ser renovada na validação integrada.

---

## Sprint 3 - Parte D (8.3 - app Flutter e liderança)

1) **Frequência de consulta e trade-off?**

O painel consulta a liderança a cada 3 segundos. É um compromisso entre atualização rápida e consumo de rede/bateria. Evita chamadas sobrepostas, pausa ao sair do primeiro plano e retoma ao retornar. A sincronização da fila é independente: tenta a cada 5 segundos enquanto a tela está ativa, além da abertura, retorno ao app e registro de uma operação.

2) **E se duas agências reportarem líderes diferentes?**

O painel tenta a agência preferida e usa outra se houver falha. Exibe a observação recebida, sua origem e horário, sem inventar uma votação no cliente. Durante uma transição pode apresentar um estado temporário; o próximo polling reflete uma observação mais recente. Se a divergência persistir, a próxima consulta não garante resolução: é preciso verificar eleição e conectividade.

3) **O que foi reaproveitado do frontend web?**

API REST, JWT, particionamento por `id % 3`, operações e interpretação dos erros. No Flutter foram separados cliente HTTP, repositórios, sessão e widgets. Foi necessário tratar ciclo de vida do app, endereço do host no emulador, cache persistente, fila, saldo provisório e reconciliação após falhas de rede. Transferências continuam online; uma resposta de transferência remota indica publicação para processamento, não confirmação de crédito.

---

## Sprint 3 - Parte E (9.6 - sincronização no backend)

1) **Por que comparar o vetor inteiro em vez do saldo?**

O saldo pode voltar ao valor anterior após depósito e saque, apesar de terem ocorrido eventos. O vetor registra avanço do estado observado por cada agência e permite detectar essa mudança. Vetores diferentes resultam em HTTP 409, mesmo se os saldos coincidirem.

2) **Por que outra conta também pode causar conflito?**

O vetor é compartilhado pela agência, incluindo eventos bancários e de eleição. É uma simplificação conservadora: qualquer avanço pode invalidar a versão conhecida. Para detectar mudanças por conta seriam necessárias versões associadas a cada conta e regras para propagá-las nas operações, inclusive transferências entre contas/agências.

3) **O que fazer com o estado devolvido no 409?**

Mostrar o conflito e o saldo atual, preservar a operação e bloquear as seguintes daquela agência até a decisão da pessoa. Descartar é explícito; Nova tentativa obtém o estado atual e mantém a posição da operação na fila. Uma simples consulta de saldo não troca seu vetor-base. O avanço automático é permitido apenas após um recibo de sucesso, para operações seguintes ainda não enviadas com a mesma base. Uma alteração externa entre os envios ainda deve causar 409.

Detalhes da implementação: comparação, saldo e incremento usam o monitor do próprio relógio, compartilhado com eventos Bully. Nenhuma chamada de rede é feita dentro desse monitor. O recibo de `operacaoId` é guardado antes de escrever o log, para permitir reconciliação mesmo se o log falhar depois da alteração de saldo. A deduplicação continua em memória e não sobrevive ao reinício do backend.

---

## Sprint 3 - Parte F (10.3 - offline-first)

1) **Armazenamento escolhido e alternativas?**

SharedPreferences com JSON por usuário, para manter compatibilidade com Chrome e Android no exercício. Sqflite, Hive e Drift são alternativas; SQLite/Drift permitem modelagem e transações mais adequadas para uma fila maior, e exigem considerar o suporte web. O armazenamento atual serializa alterações dentro do mesmo isolate e verifica o retorno das gravações, mas não oferece transação entre múltiplas abas/processos nem as garantias de um banco transacional. O uso de uma única instância do app é a configuração de demonstração.

2) **Comportamento da tela no conflito e justificativa?**

A captura existente `app-conflito.png` mostra a pendência em conflito, saldo confirmado/provisório e as ações Descartar/Nova tentativa. Na versão corrigida o bloqueio da agência permanece também na próxima tentativa automática e após reabrir o app. Outras agências podem sincronizar. Isso preserva a decisão da pessoa em vez de reaplicar silenciosamente contra uma versão diferente. A nova versão precisa de evidência integrada atualizada.

3) **Qual o risco da UI otimista e como reduzi-lo?**

A pessoa pode confundir uma estimativa local com dinheiro efetivamente disponível. Por isso a tela separa saldo confirmado e provisório e identifica pendências/conflitos. Depósitos e saques são persistidos com ID e vetor antes do primeiro envio, mesmo online; timeout conserva o mesmo ID para reconciliação. Uma operação já enviada com resultado incerto não pode ser descartada até confirmar seu resultado. O saldo provisório é uma estimativa, especialmente durante respostas perdidas; não garante saldo disponível no servidor. Transferências offline não foram implementadas.

**Validação e evidências:** as imagens existentes são anteriores às correções. Reproduzir reconexão com a tela aberta (sem apertar Sincronizar), conflito com duas pendências, expiração do JWT e reinício do app. Capturar `Get-Date` junto das evidências. Desconectar o cliente sem derrubar a agência, pois reiniciar o backend apaga contas e recibos.

---

## Sprint 4 - funcionalidade adicional

**Saga com compensação.** `POST /transferencias` aceita `"modo":"SAGA"` (qualquer outro valor de `modo` é rejeitado com 400). A líder debita, tenta creditar e, se o crédito for **recusado de forma definitiva** (HTTP 4xx, por exemplo conta inexistente), estorna o débito (`/saga/debitar`, `/saga/creditar`, `/saga/estornar`).

- O estado de cada Saga (`INICIADA`, `DEBITADO`, `PENDENTE_CREDITO`, `COMPENSANDO`, `CONCLUIDA`, `COMPENSADA`, `ABORTADA`) é gravado em `estado-agencia-N.json`, então uma compensação pendente sobrevive a um reinício e é retomada pela tarefa periódica.
- Se o resultado de um passo é desconhecido (timeout, queda), a Saga **não** compensa às cegas: o crédito fica `PENDENTE_CREDITO` e é refeito de forma idempotente; o cliente recebe 202 com `"resultado":"PENDENTE"` e pode consultar `GET /transferencias/{txId}`.
- Cada passo aplicado fica em `sagaEtapas` com conta e valor reais. O estorno só devolve dinheiro se houver um débito da mesma Saga com a mesma conta e valor; se o débito nunca chegou, grava um cancelamento que impede um débito tardio. Repetir um passo com dados diferentes dá 409.

Comparação no código:
- **2PC:** reserva na fase 1; commit atômico na fase 2; participantes em dúvida não decidem sozinhos (podem bloquear).
- **Saga:** o débito já aparece no saldo antes do crédito; em falha há janela intermediária + estorno; não há bloqueio de reserva, mas a compensação pode demorar enquanto uma agência estiver fora do ar.

Evidência: `evidencias/sprint4/extra-saga.png`.

---

## Sprint 4 - Parte A (persistência e containers)

1) Gravar em temporário + `fsync` + rename evita arquivo definitivo pela metade. Se a agência cair no meio de uma sobrescrita direta, o JSON pode ficar truncado e o próximo boot não carrega o estado.

2) Sem volume, `docker compose down` + `up` apaga o disco efêmero do container: contas somem. No meio de um 2PC, o participante esqueceria a promessa (voto SIM) e poderia aplicar de novo ou perder a reserva — o protocolo quebraria.

3) Sim: após reinício o vetor volta a `[0,0,0]`. Cenário: agência 0 registra evento `[5,2,1]`, cai, sobe e gera `[1,0,0]`. Nos logs mesclados, um evento novo parece “antes” de outro causalmente anterior. Correção simples: persistir o vetor no mesmo `estado-agencia-N.json` (ou carregar o máximo visto nos logs).

4) Token compartilhado autentica “quem conhece o segredo”, não identidade por agência. Quem vazá-lo chama qualquer rota interna. Mais robusto: mTLS entre containers, rede Docker interna sem portas públicas para `/2pc`, ou JWT de serviço curto por peer. Na implementação, o token válido concede a autoridade `ROLE_INTERNO`, exigida pelo Spring Security em `/bully/**`, `/2pc/**` e `/saga/**` (só `GET /bully/lider` é público). A decisão usa o caminho já decodificado, então variações como `/%32pc/...` não escapam do filtro, e um JWT de cliente nunca basta para uma rota interna.

A gravação atômica percorre o buffer inteiro, faz `fsync` do arquivo e do diretório (no Linux) e exige rename atômico, sem cair para uma troca não atômica. Se a gravação falhar, a memória volta ao último estado gravado, para que nenhuma decisão ou saldo não durável fique visível.

---

## Sprint 4 - Parte B (participante)

1) Se gravasse depois de responder SIM e caísse entre as duas etapas, o coordenador poderia ter recebido SIM sem promessa em disco: no restart o participante não saberia que se comprometeu.

2) Idempotente = repetir preparar/decidir não duplica efeito. A rede (timeouts + reentrega) pode reenviar a mesma mensagem; sem idempotência, débito/crédito dobrariam. Um preparar repetido com conta, valor ou coordenador diferentes do original é rejeitado com 409, em vez de receber o voto antigo. As rotas internas validam a entrada (`tipo` DEBITO/CREDITO, valor finito e positivo, coordenador válido, `decisao` COMMIT/ABORT) e respondem 400 sem mudar estado.

3) Abortar sozinho após SIM quebraria o coordenador que já pode ter decidido COMMIT com base nesse voto. Só o coordenador (ou consulta a ele) resolve a dúvida.

4) Sem reserva, duas transferências simultâneas poderiam ambas “ver” o mesmo saldo e ambas votar SIM, ultrapassando o dinheiro real. A reserva trava o valor no preparar.

---

## Sprint 4 - Parte C (coordenador)

1) Gravar a decisão antes de comunicar é o ponto sem volta: se cair depois, ao voltar ainda sabe COMMIT/ABORT e reentrega. Ordem inversa: participantes poderiam aplicar COMMIT e o coordenador, ao voltar sem registro, presumiria ABORT — inconsistência. Por isso `/2pc/status` lê sob o mesmo monitor em que a decisão é gravada: um participante nunca vê uma decisão que ainda não está no disco.

2) Aborto presumido na fase 1 é seguro porque COMMIT nunca foi gravado/enviado. Presumir COMMIT seria inseguro: algum participante pode ter votado NAO ou nem ter preparado.

3) Não há problema: a líder chama `preparar`/`decidir` em si mesma via HTTP (ou o mesmo processo). Cada papel usa seu mapa (`coordenacoes` vs `participacoes`).

4) O Sprint 2 debitava e depois publicava no RabbitMQ: o dinheiro podia sumir se a mensagem se perdesse. O 2PC garante atomicidade entre agências (tudo ou nada). Custo: mais latência (2 fases), e disponibilidade pior (bloqueio se o coordenador cair após SIM).

---

## Sprint 4 - Parte D (falhas)

| Cenário | Feito | Esperado | Observado | Invariante |
| ------- | ----- | -------- | --------- | ---------- |
| 1 participante fora na fase 1 | sim | ABORT por timeout; reserva liberada | 422 com motivo "Agência não respondeu a tempo."; `reservado0=0` | soma intacta |
| 2 participante-apos-votar | sim | ABORT + `2PC_RESOLVIDA_POR_CONSULTA` | log `2PC_RESOLVIDA_POR_CONSULTA` + `2PC_ABORT_APLICADO`; saldos iguais | ok |
| 3 coordenador-antes-de-decidir | sim | `2PC_ABORTO_PRESUMIDO` + reservas liberadas | cliente 503; líder registrou aborto presumido e reentregou ABORT; `BLOQUEADA` depois `ABORT_APLICADO` | saldos iguais, reservas 0 |
| 4 coordenador-apos-decidir | sim | COMMIT após restart (cliente pode ver 503) | `2PC_DECISAO_COMMIT` + falha injetada; ao voltar `DECISAO_ENVIADA` + `CONCLUIDA`; saldo -20/+20 | soma total preservada |
| 5 bloqueio | sim | `2PC_BLOQUEADA...`, `reservado>0`, saque 422 | `reservado0=12`, saque do saldo total → 422; após `start` líder, `reservado0=0` | ok |

Evidências: cenário 1 em [`participante-ausente.txt`](evidencias/sprint4/participante-ausente.txt); cenário 2 em [`falha-participante.png`](evidencias/sprint4/falha-participante.png) e [`.txt`](evidencias/sprint4/falha-participante.txt); cenário 3 em [`falha-coordenador.png`](evidencias/sprint4/falha-coordenador.png) e [`.txt`](evidencias/sprint4/falha-coordenador.txt); cenário 4 em [`coordenador-apos-decidir.png`](evidencias/sprint4/coordenador-apos-decidir.png) e [`.txt`](evidencias/sprint4/coordenador-apos-decidir.txt); cenário 5 em [`bloqueio.png`](evidencias/sprint4/bloqueio.png) e [`.txt`](evidencias/sprint4/bloqueio.txt); falha antes de aplicar em [`antes-de-aplicar.txt`](evidencias/sprint4/antes-de-aplicar.txt).

1) Não há inconsistência: a decisão do coordenador (ABORT) vence; o participante em dúvida consulta `/2pc/status` e aplica ABORT, liberando a reserva.

2) É falha de **disponibilidade (liveness)**: a safety (não commit divergente) se mantém; o progresso para.

3) Para um banco real é problemático (cliente pensa que falhou, mas o dinheiro moveu). Mitigação implementada: a agência de entrada gera o `txId` antes de encaminhar à líder, e o 503 de coordenador inacessível devolve esse `txId` com `"resultado":"INDETERMINADO"` (nada foi aplicado ou o 2PC resolverá sozinho). O cliente consulta `GET /transferencias/{txId}` (ou o comprovante da Parte F) antes de tentar de novo. No cenário 4 a consulta devolveu `COMMIT` depois que a líder voltou.

4) A nova líder **não** herda as coordenacões da antiga. Quem resolve é a líder antiga ao voltar (`recuperar` + reentrega) ou os participantes consultando o coordenador original gravado na participação. Faltaria: transferência de log de coordenação / eleição de coordenador de recuperação.

---

## Sprint 4 - Parte E (observabilidade)

1) Sim, cresce sem limite. Política: arquivar/apagar `CONCLUIDA`/`ABORTADO` após TTL, mas **não** apagar cedo demais: um participante em dúvida ainda pode perguntar; apagar cedo demais força aborto presumido indevido se a decisão era COMMIT.

2) O vetor mostra ordem causal entre “voto SIM”, “decisão” e “aplicação” mesmo com relógios de parede dessincronizados ou logs intercalados de containers diferentes.

---

## Sprint 4 - Parte F (LocalStack)

1) Idempotência: `ConditionExpression: attribute_not_exists(txId)` no Put do DynamoDB, e `PutObject` condicional no S3 (`IfNoneMatch: '*'`). Numa reentrega o S3 responde 412, a função lê o comprovante já gravado e o índice usa o mesmo `emitidoEm`; o comprovante original nunca é sobrescrito. Cenário: SQS reentrega a mesma mensagem após timeout da Lambda (testado reenviando a mensagem à fila: `emitidoEm` preservado).

2) `batchItemFailures` devolve só as mensagens que falharam; as outras do lote são confirmadas. Lançar exceção no handler inteiro reprocessaria o lote todo, inclusive as já gravadas com sucesso (desperdício; ainda protegido pela idempotência, mas pior).

3) Aceitável só como melhor esforço didático. Com **outbox**: gravar a decisão e um registro `outbox` no mesmo `estado.salvar()`; um poller publica no SNS e marca como enviado — sobrevive à queda entre decidir e publicar.

4) Containers: bom para estado longo, líder Bully, 2PC e sockets. Serverless: bom para picos de comprovantes, sem servidor ocioso; cold start e limite de tempo atrapalham coordenação 2PC (que precisa de timers, reentrega e estado durável entre invocações).

5) Na AWS real: IAM fine-grained, quotas, cold start maior, custos por request, eventual consistency em alguns serviços, e VPC/security groups — o LocalStack simplifica permissões e latência.

---

## Sprint 4 - cenários de teste (rascunho operacional)

Antes de cada cenário: anotar `Soma-Saldos`. Depois: nenhuma reserva presa e soma igual (exceto COMMIT bem-sucedido, em que a soma total de todas as contas permanece igual — dinheiro só muda de conta).
