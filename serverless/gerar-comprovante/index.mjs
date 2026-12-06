import { S3Client, PutObjectCommand, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, PutCommand } from '@aws-sdk/lib-dynamodb';

// Função Lambda acionada por uma fila SQS. Cada mensagem é o resultado de uma
// transferência (publicado pela agência coordenadora via SNS). Para cada uma:
//   1. grava o comprovante (JSON) em um bucket S3;
//   2. registra um índice no DynamoDB, com chave txId.
// SQS entrega "pelo menos uma vez", então a função precisa ser IDEMPOTENTE:
// o S3 só é gravado se o objeto ainda não existe (If-None-Match), e o DynamoDB
// só se o txId ainda não existe; numa reentrega, o comprovante original é mantido.
const BUCKET = process.env.BUCKET || 'iceibank-comprovantes';
const TABELA = process.env.TABELA || 'comprovantes';
const ENDPOINT = process.env.AWS_ENDPOINT_URL; // definido no LocalStack; ausente na AWS real

const s3 = new S3Client({ forcePathStyle: Boolean(ENDPOINT) });
const dynamo = DynamoDBDocumentClient.from(new DynamoDBClient({}));

function lerEvento(corpo) {
  const externo = JSON.parse(corpo);
  // Sem "raw message delivery", o SNS embrulha o evento em um envelope com o campo Message.
  return externo.Message ? JSON.parse(externo.Message) : externo;
}

function jaExiste(erro) {
  return erro.name === 'PreconditionFailed' || erro.$metadata?.httpStatusCode === 412;
}

// Grava o comprovante só se ainda não existe; se já existe, devolve o original.
async function gravarComprovanteUmaVez(chave, novo) {
  try {
    await s3.send(
      new PutObjectCommand({
        Bucket: BUCKET,
        Key: chave,
        Body: JSON.stringify(novo),
        ContentType: 'application/json',
        IfNoneMatch: '*',
      })
    );
    return novo;
  } catch (erro) {
    if (!jaExiste(erro)) throw erro;
    const obj = await s3.send(new GetObjectCommand({ Bucket: BUCKET, Key: chave }));
    return JSON.parse(await obj.Body.transformToString());
  }
}

export async function handler(event) {
  const falhas = [];
  for (const registro of event.Records) {
    try {
      const ev = lerEvento(registro.body);
      const comprovante = await gravarComprovanteUmaVez(`comprovantes/${ev.txId}.json`, {
        ...ev,
        emitidoEm: new Date().toISOString(),
        mensagem: ev.resultado === 'COMMIT' ? 'Transferencia concluida.' : 'Transferencia nao realizada.',
      });
      try {
        await dynamo.send(
          new PutCommand({
            TableName: TABELA,
            Item: {
              txId: comprovante.txId,
              resultado: comprovante.resultado,
              valor: comprovante.valor,
              idOrigem: comprovante.idOrigem,
              idDestino: comprovante.idDestino,
              emitidoEm: comprovante.emitidoEm,
            },
            ConditionExpression: 'attribute_not_exists(txId)', // reentrega da mesma mensagem: ignora
          })
        );
      } catch (erro) {
        if (erro.name !== 'ConditionalCheckFailedException') throw erro;
      }
    } catch (erro) {
      console.error('falha ao processar', registro.messageId, erro);
      falhas.push({ itemIdentifier: registro.messageId }); // só esta mensagem volta para a fila
    }
  }
  return { batchItemFailures: falhas };
}
