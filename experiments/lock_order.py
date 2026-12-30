"""Lock-order experiment: why the ledger locks both accounts in one ordered statement.

Runs the same A<->B transfer workload against PostgreSQL twice:
  naive   - lock the sender, then the receiver (two separate SELECT ... FOR UPDATE)
  ordered - lock both accounts in one statement, ORDER BY id

Half the threads send A->B and half send B->A at the same time, which is
exactly the pattern that creates a lock cycle in the naive version.

Usage:  python lock_order.py "dbname=ledger"   (schema from src/main/resources/db/migration)

deadlock_timeout is lowered to 50 ms for these sessions only, so Postgres detects
each deadlock quickly instead of after the default 1 s. It changes how long a
deadlock takes to be found, not whether one happens.
"""
import sys, threading, uuid
import psycopg
from psycopg import errors

DSN = (sys.argv[1] if len(sys.argv) > 1 else "dbname=ledger") + " options='-c deadlock_timeout=50ms'"
THREADS, PER_THREAD, AMOUNT = 16, 100, 7


def setup():
    with psycopg.connect(DSN, autocommit=True) as c:
        c.execute("truncate outbox_events, ledger_entries, transfers, accounts cascade")
        a, b = uuid.uuid4(), uuid.uuid4()
        for acc in (a, b):
            c.execute("insert into accounts(id, owner, currency, balance_minor) values (%s, 'exp', 'INR', 1000000)", (acc,))
    return a, b


def transfer(conn, src, dst, ordered):
    with conn.transaction():
        cur = conn.cursor()
        if ordered:
            cur.execute("select id from accounts where id = any(%s) order by id for update", ([src, dst],))
        else:
            cur.execute("select id from accounts where id = %s for update", (src,))
            cur.execute("select id from accounts where id = %s for update", (dst,))
        cur.execute("update accounts set balance_minor = balance_minor - %s where id = %s", (AMOUNT, src))
        cur.execute("update accounts set balance_minor = balance_minor + %s where id = %s", (AMOUNT, dst))


def run(ordered):
    a, b = setup()
    counts = {"ok": 0, "deadlocks": 0, "other_errors": 0}
    lock = threading.Lock()

    def worker(i):
        src, dst = (a, b) if i % 2 else (b, a)
        with psycopg.connect(DSN) as conn:
            for _ in range(PER_THREAD):
                try:
                    transfer(conn, src, dst, ordered)
                    key = "ok"
                except errors.DeadlockDetected:
                    key = "deadlocks"
                except Exception:
                    key = "other_errors"
                with lock:
                    counts[key] += 1

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(THREADS)]
    for t in threads: t.start()
    for t in threads: t.join()
    with psycopg.connect(DSN) as c:
        total = c.execute("select sum(balance_minor) from accounts").fetchone()[0]
    return counts, total


if __name__ == "__main__":
    print(f"{THREADS} threads x {PER_THREAD} transfers = {THREADS * PER_THREAD} transfers, A<->B in both directions")
    for name, ordered in (("sender first, then receiver", False), ("both accounts, ORDER BY id", True)):
        counts, total = run(ordered)
        print(f"{name:30s} ok={counts['ok']:5d} deadlocks={counts['deadlocks']:4d} "
              f"other_errors={counts['other_errors']} total_balance_ok={total == 2_000_000}")
