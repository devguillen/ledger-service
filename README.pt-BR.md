# Ledger Service

[![CI](https://github.com/devguillen/ledger-service/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/devguillen/ledger-service/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devguillen/ledger-service/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/devguillen/ledger-service/actions/workflows/codeql.yml)
![Java 25](https://img.shields.io/badge/Java-25-f89820)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-336791)
![Kafka 4](https://img.shields.io/badge/Kafka-4-231f20)

[English](README.md) · **Português**

O backend de uma carteira digital, construído sobre um **ledger de partidas dobradas**. Clientes
abrem contas e mandam dinheiro uns para os outros; operadores depositam, criam reservas no estilo
cartão de crédito, capturam ou cancelam essas reservas e estornam transações. O difícil é o que ele
se recusa a fazer: gastar o mesmo dinheiro duas vezes, pagar de novo numa retentativa, perder um
evento ou deixar um saldo divergir sem ninguém perceber.

![O dashboard do Grafana que vem no projeto, durante o teste de carga](docs/images/grafana.png)

<sub>O dashboard do Grafana que vem no projeto, durante o teste de carga descrito abaixo.</sub>

## O que ele promete, e a prova

| Promessa | Prova |
|---|---|
| Nada de gasto duplo | 50 saques de 100 chegam ao mesmo tempo numa conta com 1.000: exatamente 10 passam |
| Retentativa nunca paga duas vezes | 30 requisições idênticas ao mesmo tempo: 1 transação e 29 replays |
| Correto sob carga | 19.800 transferências a 60 por segundo num runner do GitHub: 0 erros, p95 de 12 ms, e as 26.600 transações da rodada fecham no centavo ([teste de carga](docs/load-test.md)) |
| Deploy sem parada | Uma réplica da versão antiga respondeu 3.001 de 3.001 transferências enquanto a nova migrava o mesmo banco |
| Os testes percebem erros | 192 bugs injetados no domínio por teste de mutação: 191 foram pegos, e o último não muda nada |
| O passo a passo funciona | O CI sobe toda a stack abaixo e roda a demonstração a cada mudança |

## Como as peças se encaixam

```mermaid
flowchart TB
  client["Clientes e operadores"] -->|"REST + JWT<br/>Idempotency-Key"| web
  subgraph service["ledger-service"]
    direction LR
    web["Adaptador web"] --> app["Casos de uso"] --> domain["Domínio<br/>Java puro"]
    relay["Relay do outbox"]
  end
  app -->|"uma transação: saldos,<br/>lançamentos, evento, chave"| pg[("PostgreSQL")]
  pg --> relay
  relay -->|"em ordem,<br/>at-least-once"| kafka[["Kafka"]]
```

Tudo o que uma requisição muda é gravado em **uma única transação do banco**: os saldos, os
lançamentos, o evento a publicar e a chave de idempotência. O ArchUnit garante que as dependências
apontem para dentro. Mais diagramas, incluindo a vida de uma transferência, estão em
[docs/architecture.md](docs/architecture.md); a spec de design e os planos de implementação estão
em [docs/superpowers](docs/superpowers).

**Pouco tempo? Leia estes quatro:**

1. [`JdbcAccountRepository.lockAll`](src/main/java/dev/guillen/ledger/adapters/out/persistence/JdbcAccountRepository.java):
   a única consulta que evita tanto o gasto duplo quanto o deadlock (o
   [ADR-0002](docs/adr/0002-pessimistic-ordered-row-locking.md) explica por quê).
2. [`IdempotencyService`](src/main/java/dev/guillen/ledger/application/idempotency/IdempotencyService.java):
   por que repetir é seguro mesmo se a primeira tentativa caiu no meio.
3. [`ConcurrencyIT`](src/test/java/dev/guillen/ledger/concurrency/ConcurrencyIT.java): as corridas,
   contra um PostgreSQL de verdade.
4. [O teste de carga](docs/load-test.md): como o profiling dobrou a vazão, de 88 para 174
   transferências/s.

## Os problemas difíceis

| Problema | Como é resolvido | Prova |
|---|---|---|
| Duas requisições gastam o mesmo dinheiro | Linhas travadas com `SELECT … ORDER BY id FOR NO KEY UPDATE` numa única transação do banco ([ADR-0002](docs/adr/0002-pessimistic-ordered-row-locking.md)) | `ConcurrencyIT`: 50 saques paralelos de 100 numa conta com 1.000 → exatamente 10 passam |
| Deadlock entre transferências opostas | Locks sempre em ordem crescente de id; reservas antes de contas | Sem o `ORDER BY`, o teste falha com "deadlock detected" do Postgres |
| Retentativa paga duas vezes | Chave de idempotência reservada **dentro** da transação de negócio ([ADR-0003](docs/adr/0003-idempotency-semantics.md)) | 30 requisições idênticas simultâneas → 1 transação e 29 replays |
| Dinheiro criado ou destruído | Lançamentos com sinal somam zero, verificado no domínio e de novo por um trigger diferido no commit ([ADR-0004](docs/adr/0004-signed-double-entry-minor-units.md)) | Teste de propriedade: 1.000 sequências aleatórias de operações preservam todas as invariantes |
| Histórico reescrito | Tabelas que só aceitam inserção (triggers bloqueiam `UPDATE`/`DELETE`/`TRUNCATE`); correções viram estornos | `DatabaseGuardsIT` |
| Evento perdido, fantasma ou fora de ordem | Outbox transacional + relay com um único publicador para o Kafka, entrega at-least-once, em ordem por agregado ([ADR-0005](docs/adr/0005-transactional-outbox.md)) | `OutboxRelayIT` consome o tópico real |

<details>
<summary><b>Mais sete</b>: entrada estrita, reconciliação, trilha de auditoria, deploy gradual, sobrecarga, monitoramento que não fica mudo, contrato da API</summary>

| Problema | Como é resolvido | Prova |
|---|---|---|
| O serviço adivinha o que uma requisição ambígua quis dizer | JSON estrito: campo desconhecido ou repetido, `"100"` ou `10.5` como valor, `42` como texto, ou conteúdo depois do corpo dá `400`, nunca é convertido. Só JSON é lido ou escrito, decidido antes de qualquer efeito (`415`/`406`). Uma única `Idempotency-Key` e cada parâmetro de query uma vez | `InputValidationApiIT`, `MediaTypesApiIT`, `AccountsApiIT` |
| Divergência silenciosa | Job de reconciliação recalcula as invariantes e exporta uma métrica que dispara alerta | `ReconciliationIT` corrompe um saldo e espera o alarme |
| "Quem moveu esse dinheiro?" | Toda transação registra quem a iniciou, e toda reserva quem a autorizou e quem a encerrou; o domínio não cria nenhuma sem autor ([ADR-0007](docs/adr/0007-audit-trail.md)) | `AuditTrailApiIT` |
| Um deploy quebra as réplicas que ainda estão na versão anterior | As migrações só expandem: defaults e um trigger de compatibilidade para a versão anterior, índices criados com `CONCURRENTLY`, constraints adicionadas como `NOT VALID` e validadas depois ([runbook](docs/runbook.md#releases-with-migrations)) | `MigrationUpgradeIT` atualiza um banco populado e continua escrevendo do jeito antigo |
| Sobrecarga vira engarrafamento | Timeouts de lock e de statement respondem rápido com `503 TEMPORARILY_UNAVAILABLE`; repetir com a mesma `Idempotency-Key` é seguro; corpos acima de 64 KB são recusados com `413` antes de serem lidos | `BackPressureApiIT`, `RequestBodyLimitApiIT` |
| A rede de proteção falha em silêncio | A reconciliação e o relay do outbox exportam quando terminaram pela última vez, e alertas disparam quando eles param; uma métrica nunca mostra um 0 saudável que não mediu | `MicrometerLedgerMetricsTest`, `OutboxBacklogTest` |
| A API muda sem ninguém perceber | O contrato OpenAPI é versionado em [docs/openapi.json](docs/openapi.json); qualquer mudança vira um diff revisável | `OpenApiContractIT` |

</details>

## Como rodar

Requisito: Docker. O Java 25 só é necessário para rodar os testes fora do Docker.

```bash
docker compose up -d --build     # postgres, kafka, provedor de identidade, serviço, prometheus, grafana
./scripts/demo.sh                # tour ponta a ponta: contas, depósito, transferência, retentativa, reserva, estorno
```

![Saída do scripts/demo.sh](docs/images/demo.svg)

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
./gradlew check     # precisa de Docker: formatação, 460+ testes, regras de arquitetura, cobertura ≥ 85%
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

Este é um projeto de portfólio: nunca movimentou dinheiro real. Ficaram fora de escopo de propósito:
câmbio, tarifas, KYC, frontend e multi-região. Os próximos passos naturais, cada um com o caminho
documentado:

- contas de liquidação fragmentadas para mais vazão de depósitos (ADR-0002)
- relay via CDC (ADR-0005)
- rate limiting no gateway
