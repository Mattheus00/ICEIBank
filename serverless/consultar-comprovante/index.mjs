import { S3Client, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, GetCommand } from '@aws-sdk/lib-dynamodb';

const BUCKET = process.env.BUCKET || 'iceibank-comprovantes';
const TABELA = process.env.TABELA || 'comprovantes';
const ENDPOINT = process.env.AWS_ENDPOINT_URL;

const s3 = new S3Client({ forcePathStyle: Boolean(ENDPOINT) });
const dynamo = DynamoDBDocumentClient.from(new DynamoDBClient({}));

async function streamParaString(stream) {
  const chunks = [];
  for await (const chunk of stream) {
    chunks.push(typeof chunk === 'string' ? Buffer.from(chunk) : chunk);
  }
  return Buffer.concat(chunks).toString('utf-8');
}

export async function handler(event) {
  const txId = event.pathParameters?.txId || event.queryStringParameters?.txId;
  if (!txId) {
    return {
      statusCode: 400,
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ erro: 'Informe txId.' }),
    };
  }

  try {
    const item = await dynamo.send(
      new GetCommand({
        TableName: TABELA,
        Key: { txId },
      })
    );
    if (!item.Item) {
      return {
        statusCode: 404,
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ erro: 'Comprovante não encontrado.' }),
      };
    }

    let comprovante = item.Item;
    try {
      const obj = await s3.send(
        new GetObjectCommand({
          Bucket: BUCKET,
          Key: `comprovantes/${txId}.json`,
        })
      );
      comprovante = JSON.parse(await streamParaString(obj.Body));
    } catch (_) {
      // índice no DynamoDB basta se o S3 falhar
    }

    return {
      statusCode: 200,
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(comprovante),
    };
  } catch (erro) {
    console.error(erro);
    return {
      statusCode: 500,
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ erro: 'Falha ao consultar comprovante.' }),
    };
  }
}
