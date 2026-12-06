// Mostra, para cada agência, as transações 2PC (e Sagas) que ela conhece e em que
// estado estão. Uso (PowerShell):
//   $env:TOKEN_INTERNO="seu-segredo"; node agencia/transacoes.js
const TOKEN = process.env.TOKEN_INTERNO || '';
const HOSTS = (process.env.AGENCIAS_HOSTS || 'localhost,localhost,localhost').split(',');
const PORTA_BASE = Number(process.env.PORTA_BASE || 4000);

const AGENCIAS = [0, 1, 2].map((id) => ({
  id,
  url: process.env[`AGENCIA_URL_${id}`] || `http://${HOSTS[id] || 'localhost'}:${PORTA_BASE + id}`,
}));

for (const agencia of AGENCIAS) {
  console.log(`\n=== Agência ${agencia.id} (${agencia.url}) ===`);
  try {
    const resp = await fetch(`${agencia.url}/2pc/transacoes`, {
      headers: { 'x-token-interno': TOKEN },
      signal: AbortSignal.timeout(2000),
    });
    if (!resp.ok) {
      console.log(`  resposta ${resp.status} (token interno correto?)`);
      continue;
    }
    const { coordenacoes = [], participacoes = [], sagas = [], sagaEtapas = [] } = await resp.json();
    for (const c of coordenacoes) {
      console.log(`  [coordenador] ${String(c.txId).slice(0, 8)}  estado=${c.estado}  decisao=${c.decisao}`);
    }
    for (const p of participacoes) {
      const op = p.operacao || {};
      console.log(
        `  [participante] ${String(p.txId).slice(0, 8)}  ${op.tipo} conta ${op.idConta} valor ${op.valor}  estado=${p.estado}`
      );
    }
    for (const s of sagas) {
      console.log(
        `  [saga]         ${String(s.txId).slice(0, 8)}  ${s.idOrigem} -> ${s.idDestino} valor ${s.valor}  estado=${s.estado}`
      );
    }
    for (const e of sagaEtapas) {
      console.log(`  [saga-passo]   ${String(e.txId).slice(0, 8)}  ${e.tipo} conta ${e.idConta} valor ${e.valor}`);
    }
    if (coordenacoes.length + participacoes.length + sagas.length + sagaEtapas.length === 0) {
      console.log('  (nenhuma transação)');
    }
  } catch (erro) {
    console.log('  fora do ar');
  }
}
