# Ledger Service

[English](README.md)

Uma carteira digital sobre um **ledger de partidas dobradas**. Foi construída no padrão que um time
de pagamentos de uma big tech espera: correta sob concorrência, idempotente, auditável, observável
e documentada.

- Clientes abrem contas e movimentam dinheiro entre elas.
- Operadores (trilhos de pagamento, back office) fazem depósitos, criam reservas no estilo cartão
  de crédito, capturam ou cancelam essas reservas e estornam transações.
- Cada centavo é contabilizado num diário que só aceita inserções e cujos lançamentos sempre somam
  zero.

**Stack:** Java 25 · Spring Boot 4.1 · PostgreSQL 17 · Kafka 4 (KRaft) · Flyway · Spring JDBC ·
OAuth2 JWT · Micrometer / Prometheus / Grafana · OpenTelemetry · Testcontainers · jqwik ·
ArchUnit · k6 · GitHub Actions.

## O que torna o projeto interessante

| Problema | Como é resolvido | Prova |
|---|---|---|
| Duas requisições gastam o mesmo dinheiro | Linhas travadas com `SELECT … ORDER BY id FOR NO KEY UPDATE` numa única transação do banco ([ADR-0002](docs/adr/0002-pessimistic-ordered-row-locking.md)) | `ConcurrencyIT`: 50 saques paralelos de 100 numa conta com 1.000 → exatamente 10 passam |
| Deadlock entre transferências opostas | Locks sempre em ordem crescente de id; reservas antes de contas | Sem o `ORDER BY`, o teste falha com "deadlock detected" do Postgres |
| Retentativa paga duas vezes | Chave de idempotência reservada **dentro** da transação de negócio ([ADR-0003](docs/adr/0003-idempotency-semantics.md)) | 30 requisições idênticas simultâneas → 1 transação e 29 replays |
| O serviço adivinha o que uma requisição ambígua quis dizer | JSON estrito: campo desconhecido ou repetido, `"100"` ou `10.5` como valor, `42` como texto, ou conteúdo depois do corpo dá `400`, nunca é convertido. Só JSON é lido ou escrito, decidido antes de qualquer efeito (`415`/`406`). Uma única `Idempotency-Key` e cada parâmetro de query uma vez | `InputValidationApiIT`, `MediaTypesApiIT`, `AccountsApiIT` |
| Dinheiro criado ou destruído | Lançamentos com sinal somam zero, verificado no domínio e de novo por um trigger diferido no commit ([ADR-0004](docs/adr/0004-signed-double-entry-minor-units.md)) | Teste de propriedade: 1.000 sequências aleatórias de operações preservam todas as invariantes |
| Histórico reescrito | Tabelas que só aceitam inserção (triggers bloqueiam `UPDATE`/`DELETE`/`TRUNCATE`); correções viram estornos | `DatabaseGuardsIT` |
| Evento perdido, fantasma ou fora de ordem | Outbox transacional + relay com um único publicador para o Kafka, entrega at-least-once, em ordem por agregado ([ADR-0005](docs/adr/0005-transactional-outbox.md)) | `OutboxRelayIT` consome o tópico real |
| Divergência silenciosa | Job de reconciliação recalcula as invariantes e exporta uma métrica que dispara alerta | `ReconciliationIT` corrompe um saldo e espera o alarme |
| "Quem moveu esse dinheiro?" | Toda transação registra quem a iniciou, e toda reserva quem a autorizou e quem a encerrou; o domínio não cria nenhuma sem autor ([ADR-0007](docs/adr/0007-audit-trail.md)) | `AuditTrailApiIT` |
| Um deploy quebra as réplicas que ainda estão na versão anterior | As migrações só expandem: defaults e um trigger de compatibilidade para a versão anterior, índices criados com `CONCURRENTLY`, constraints adicionadas como `NOT VALID` e validadas depois ([runbook](docs/runbook.md#releases-with-migrations)) | `MigrationUpgradeIT` atualiza um banco populado e continua escrevendo do jeito antigo |
| Sobrecarga vira engarrafamento | Timeouts de lock e de statement respondem rápido com `503 TEMPORARILY_UNAVAILABLE`; repetir com a mesma `Idempotency-Key` é seguro; corpos acima de 64 KB são recusados com `413` antes de serem lidos | `BackPressureApiIT`, `RequestBodyLimitApiIT` |
| A rede de proteção falha em silêncio | A reconciliação e o relay do outbox exportam quando terminaram pela última vez, e alertas disparam quando eles param; uma métrica nunca mostra um 0 saudável que não mediu | `MicrometerLedgerMetricsTest`, `OutboxBacklogTest` |
| A API muda sem ninguém perceber | O contrato OpenAPI é versionado em [docs/openapi.json](docs/openapi.json); qualquer mudança vira um diff revisável | `OpenApiContractIT` |

Diagramas: [docs/architecture.md](docs/architecture.md). Spec de design e plano de implementação:
[docs/superpowers](docs/superpowers).

## Como rodar

Requisito: Docker. O Java 25 só é necessário para rodar os testes fora do Docker.

```bash
docker compose up -d --build     # postgres, kafka, provedor de identidade, serviço, prometheus, grafana
./scripts/demo.sh                # tour ponta a ponta: contas, depósito, transferência, retentativa, reserva, estorno
```

| URL | O quê |
|---|---|
| http://localhost:18080/swagger-ui.html | Documentação da API (OpenAPI) |
| http://localhost:18081/actuator/health | Saúde (porta de gerenciamento) |
| http://localhost:13000 | Grafana, dashboard "Ledger Service" |
| http://localhost:19090 | Prometheus, com as regras de alerta carregadas |

Para obter um token do provedor de identidade simulado (`client_id` = `alice`, `bob` ou
`operator`):

```bash
TOKEN=$(curl -s -X POST http://localhost:18090/default/token \
  -d grant_type=client_credentials -d client_id=alice -d client_secret=x | python3 -c "import sys,json;print(json.load(sys.stdin)['access_token'])")

curl -s -X POST http://localhost:18080/v1/accounts \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"currency":"BRL"}'
```

## A API em resumo

Todos os valores são **inteiros em centavos**. Todo `POST` exige `Idempotency-Key`. Os erros seguem
o [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) (problem details), com um `code` estável e o
`traceId` da requisição.

| Endpoint | Quem | O quê |
|---|---|---|
| `POST /v1/accounts` · `GET /v1/accounts?limit=&cursor=` · `GET /v1/accounts/{id}` | cliente | Abrir, listar (mais antigas primeiro, paginação por keyset) e consultar as próprias carteiras |
| `GET /v1/accounts/{id}/entries?limit=&cursor=` | dono / operador | Extrato com saldo corrente, paginação por keyset |
| `POST /v1/transfers` | dono da origem | Transferência P2P |
| `POST /v1/withdrawals` | dono | Saída de dinheiro para a liquidação |
| `POST /v1/deposits` | operador | Entrada de dinheiro vinda da liquidação |
| `GET /v1/transactions/{id}` | partes / operador | Transação com seus lançamentos |
| `POST /v1/transactions/{id}/reversal` | operador | Estorno por transação compensatória, no máximo uma vez |
| `POST /v1/holds` · `POST /v1/holds/{id}/capture` · `POST /v1/holds/{id}/void` · `GET /v1/holds/{id}` | operador | Reserva em duas fases: autorizar → capturar (parcial permitido) / cancelar / expirar |

O contrato completo, com todos os códigos de status e quais campos da resposta são obrigatórios
ou podem ser nulos, está em [docs/openapi.json](docs/openapi.json) (também servido em
`/v3/api-docs`); um teste confere as respostas reais contra ele. Operadores veem quem iniciou cada
transação (`initiatedBy`); clientes, não. Os limites de texto contam caracteres (code points
Unicode), então um emoji conta como um. Toda mudança também é publicada no Kafka: veja
[docs/events.md](docs/events.md).

Exemplo de erro (os campos e textos da API são em inglês):

```json
{
  "type": "https://ledger.guillen.dev/problems/insufficient-funds",
  "title": "Insufficient funds",
  "status": 422,
  "detail": "Account 0199… has insufficient available funds for a debit of 1001",
  "code": "INSUFFICIENT_FUNDS",
  "traceId": "6af548b9eb0f71d9ca568833ae7e4940"
}
```

## Testes

```bash
./gradlew check     # precisa de Docker: formatação, 400+ testes, regras de arquitetura, cobertura ≥ 85%
./gradlew pitest    # teste de mutação do domínio; falha abaixo de 99 %
```

| Camada | O que roda |
|---|---|
| Unitário | Dinheiro, motor de lançamentos, máquina de estados da reserva, cursores, fingerprints, UUIDv7 |
| Propriedade (jqwik) | Sequências aleatórias de operações e saltos no tempo preservam G1–G4 e T1 |
| Arquitetura (ArchUnit) | O domínio depende só do JDK; adaptadores nunca dependem uns dos outros |
| Integração (Testcontainers) | Cada endpoint via HTTP real, com JWT RS256 real, PostgreSQL e Kafka |
| Concorrência | Gasto duplo com 32 threads, corridas de idempotência, tempestade de transferências, corridas de reserva |
| Proteções do banco | Triggers de append-only, trigger de balanceamento, CHECKs, estorno único |
| Migrações | Atualização de um banco populado pela release anterior, que depois continua escrevendo; `MigrationRulesTest` verifica em toda migração nova se há locks que bloqueariam o tráfego |
| Contrato da API | O documento OpenAPI servido precisa bater com [docs/openapi.json](docs/openapi.json), e as respostas reais precisam seguir esse contrato |
| Mutação (PIT) | 191 de 192 mutantes do domínio são mortos; o sobrevivente é equivalente |
| Regras de alerta (promtool) | Os alertas disparam quando devem e ficam quietos durante um deploy |
| Carga (k6) | [docs/load-test.md](docs/load-test.md) |

## Operação

- **Métricas:** `ledger_transactions_posted_total{type}`, `ledger_holds_total{event}`,
  `ledger_outbox_pending`, `ledger_reconciliation_mismatches`, além das métricas padrão de HTTP,
  JVM e pool de conexões.
- **Alertas:** [ops/prometheus/alerts.yml](ops/prometheus/alerts.yml). Cada alerta aponta para o
  [runbook](docs/runbook.md).
- **Logs:** JSON estruturado (ECS) nos containers. Toda linha traz `traceId` / `spanId`.
- **Jobs** (seguros em todas as réplicas): relay do outbox (um publicador por vez), expiração de
  reservas, reconciliação (uma réplica por intervalo) e limpezas por retenção (em lotes limitados,
  então um acúmulo sempre é escoado).
- **Auditoria:** as consultas de "quem fez o quê" estão no
  [runbook](docs/runbook.md#audit-who-did-what).
- **Cadeia de suprimentos:** toda action do CI e toda imagem base estão fixadas por um hash
  imutável (o Dependabot as mantém atualizadas), e o CI escaneia a imagem do container com o Trivy e
  falha em vulnerabilidades HIGH ou CRITICAL que tenham correção.

## Estrutura do projeto

```
src/main/java/dev/guillen/ledger
├── domain/          Java puro: Money, Account, LedgerTransaction, Ledger, Hold, eventos
├── application/     casos de uso + portas (sem imports de framework)
├── adapters/in/     web (REST, segurança, erros), agendamento
├── adapters/out/    persistência (JdbcClient), outbox (Kafka), métricas, ids
└── config/          ligação dos componentes
src/main/resources/db/migration   schema Flyway com proteções no banco
docs/                arquitetura, ADRs, contrato da API, eventos, runbook, teste de carga, spec e plano
ops/                 configuração do Prometheus, do Grafana e do provedor de identidade
```

## Escopo e próximos passos

Ficaram fora de escopo de propósito: câmbio, tarifas, KYC, frontend e multi-região. Os próximos
passos naturais, cada um com o caminho documentado:

- contas de liquidação fragmentadas para mais vazão de depósitos (ADR-0002)
- relay via CDC (ADR-0005)
- rate limiting no gateway
