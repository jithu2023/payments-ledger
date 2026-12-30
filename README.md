# payments-ledger

[![CI](https://github.com/jithu2023/payments-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/jithu2023/payments-ledger/actions/workflows/ci.yml)

A double-entry payments ledger in Java 21 and Spring Boot 3, backed by PostgreSQL.

I wanted to understand what actually goes into moving money correctly. Logging a payment is the easy part. The hard part is staying correct when a client retries a request, two requests hit the same account at once, or the message broker is down. This project is my attempt to build the core of a wallet or payments service properly, and to prove it with tests instead of just claiming it.

**What it guarantees**

- **Money is never created or destroyed.** Every completed transfer writes two ledger entries that sum to zero.
- **Retries are safe.** The same `Idempotency-Key` always returns the same result, even when 40 copies arrive at the same moment.
- **No overdrafts under concurrency.** A database constraint and row locks guarantee that 50 simultaneous withdrawals from an account that can afford 10 produce exactly 10 successes.
- **No deadlocks.** Accounts are always locked in a fixed order.
- **Events are never lost.** A transfer and its event are committed in the same transaction (transactional outbox).
- **It audits itself.** A reconciliation endpoint re-derives every balance from the ledger and reports any drift.

## Results from CI

Every push runs the full test suite against a real PostgreSQL 16, then starts the app and load-tests it. These numbers come from the latest run on a GitHub-hosted runner (4 vCPU, with the app and Postgres on the same VM):

| Load test | |
|---|---|
| Transfers | 20,000 (about 10% sent as deliberate retries), 64 concurrent clients, 200 accounts |
| Throughput | **1,234 requests/s** |
| Latency | p50 39.5 ms, p95 122.9 ms, p99 193.0 ms |
| Responses | 18,046 created, 1,954 idempotent replays, 0 errors |
| Reconciliation afterwards | **ok**: 201 accounts and 18,246 transfers checked, 0 balance mismatches, 0 unbalanced transfers, INR total = 0 |

| Test class | Tests | What it covers |
|---|---|---|
| `ConcurrencyTest` | 4 | random transfers across 32 threads, a hot account, opposite-direction transfers, 40 duplicate requests at once |
| `TransferApiTest` | 9 | HTTP behaviour, replays, key reuse, insufficient funds, validation, pagination, reconciliation |
| `OutboxTest` | 4 | events written atomically, relay ordering, broker outage |
| `TransferCommandTest` | 2 | request fingerprinting |

## How a transfer works

All of this happens in one database transaction:

```
POST /transfers   Idempotency-Key: abc-123
{ "fromAccountId": "...", "toAccountId": "...", "amount": 2500, "currency": "INR" }

1. Seen this key before?  -> return the stored result (200 + Idempotent-Replayed: true),
                             or 422 if the same key is reused for a different request
2. SELECT ... FROM accounts WHERE id IN (:a, :b) ORDER BY id FOR UPDATE
3. INSERT transfer ... ON CONFLICT (idempotency_key) DO NOTHING
                          -> lost a race with an identical request? return its result
4. Enough balance?  no -> store as REJECTED (422) so retries get the same answer
                    yes -> debit, credit, write 2 ledger entries, write outbox event,
                          mark COMPLETED (201)
```

A few decisions worth explaining:

**Money is stored as `BIGINT` in minor units.** For example, 2500 means ₹25.00. Floating point never touches an amount.

**Deposits are double-entry too.** Each currency has a system "external" account that is allowed to go negative. A deposit moves money from that account to the customer, so the sum of all balances per currency is always exactly zero. Reconciliation checks this.

**Overdraft protection lives in the database.** `CHECK (allow_negative OR balance_minor >= 0)` is the last line of defence. The application checks first so it can return a clean 422, but even a bug in the service code could not drive a customer balance negative.

**Rejections are stored.** If a transfer fails for insufficient funds and the client retries after the account is topped up, it still gets the original rejection. A retry should repeat the answer, not re-run the operation. A new attempt needs a new key.

**The key is bound to the request.** The server stores a SHA-256 of `(from, to, amount, currency)`. Reusing a key with a different body returns `422 idempotency-key-reused` instead of silently returning the wrong transfer.

## Why the lock order matters

Before writing the Java code, I tested the locking strategy directly against Postgres with a small Python script, [`experiments/lock_order.py`](experiments/lock_order.py). It runs 16 threads × 100 transfers between two accounts, half A→B and half B→A at the same time. The naive approach (lock the sender, then the receiver) fails as soon as both directions overlap:

| Locking strategy | A↔B transfers in both directions | Deadlocks (3 runs) |
|---|---|---|
| sender first, then receiver | 1,600 | **1,527 / 1,497 / 1,520** (about 1,500) |
| both accounts, `ORDER BY id` | 1,600 | **0 / 0 / 0** |

Postgres detects the deadlock and kills one transaction, so the data stays correct: the total balance is unchanged after every run. But each of those is a failed payment the user sees. Locking both rows in a single ordered statement removes the cycle completely. `ConcurrencyTest.oppositeDirectionTransfersDoNotDeadlock` keeps this from regressing.

To reproduce (needs Python 3 and `psycopg`, against a database with the Flyway schema applied):

```bash
pip install "psycopg[binary]"
python experiments/lock_order.py "dbname=ledger user=postgres"
```

The script lowers `deadlock_timeout` to 50 ms for its own sessions so Postgres reports each deadlock quickly. That changes how fast a deadlock is detected, not whether one happens. Exact counts vary with the machine and timing; the naive version deadlocks on most transfers, the ordered version never does.

## Transactional outbox

Publishing to a broker inside a database transaction has two failure modes. The commit succeeds but the publish fails, so the event is lost. Or the publish succeeds but the commit fails, so an event goes out for a transfer that never happened.

Instead, the transfer writes its `TransferCompleted` / `TransferRejected` event to an `outbox_events` table in the same transaction. A poller then publishes pending events:

```sql
SELECT ... FROM outbox_events WHERE published_at IS NULL
ORDER BY id LIMIT :batch FOR UPDATE SKIP LOCKED
```

`SKIP LOCKED` lets several app instances drain the outbox in parallel without picking up the same rows. Delivery is at-least-once, so consumers dedupe by event id. `OutboxTest` covers the broker being down: events stay pending and go out once it recovers.

## Reconciliation

`GET /admin/reconciliation` runs in a `REPEATABLE READ` snapshot and checks that:

- each account's stored balance equals the sum of its ledger entries,
- every completed transfer has exactly two entries summing to zero, and no other transfer has any,
- the total of all balances per currency is zero.

It returns 200 when everything holds and 500 with the offending accounts and transfers when something doesn't. One test edits a balance directly in SQL, bypassing the service, and checks that reconciliation catches it.

## API

| Method | Path | Notes |
|---|---|---|
| `POST` | `/accounts` | `{ "owner": "...", "currency": "INR" }` |
| `GET` | `/accounts/{id}` | balance in minor units |
| `POST` | `/accounts/{id}/deposits` | requires `Idempotency-Key` |
| `GET` | `/accounts/{id}/entries?beforeId=&limit=` | statement, newest first, keyset pagination |
| `POST` | `/transfers` | requires `Idempotency-Key`. 201 new, 200 replay, 422 rejected |
| `GET` | `/transfers/{id}` | |
| `GET` | `/transfers/{id}/entries` | the two ledger lines |
| `GET` | `/admin/reconciliation` | |

<a id="errors"></a>Errors follow RFC 9457 problem details, with a stable `code` field that clients can switch on: `invalid-request`, `invalid-amount`, `invalid-currency`, `idempotency-key-required`, `idempotency-key-reused`, `same-account`, `currency-mismatch`, `not-found`.

Statements use keyset pagination (`WHERE id < :beforeId ORDER BY id DESC`) rather than `OFFSET`, so page 500 costs the same as page 1.

## Running it

```bash
docker compose up --build                 # app on :8080, Postgres on :5432

# or with a local Postgres
createdb ledger
mvn spring-boot:run

mvn verify                                # tests (needs Postgres; see DB_URL in application.yml)
java loadtest/LoadTest.java http://localhost:8080 20000 64 200
```

The load test is a single dependency-free Java file. It uses virtual threads, sends about 10% of requests as retries, and fails if it sees an unexpected status or if reconciliation does not pass afterwards.

## Stack

Java 21 (virtual threads, records) · Spring Boot 3.4 · `JdbcClient` with hand-written SQL, no ORM, so every lock and constraint is visible · Flyway · PostgreSQL 16 · GitHub Actions

## What I would add next

- Multi-currency transfers with an FX leg booked through the system accounts
- Holds/authorisations (reserve now, capture later), the way card payments work
- A real broker (Kafka) behind the `EventPublisher` interface, with a consumer that dedupes by event id
- Partitioning `ledger_entries` by month once it gets large
