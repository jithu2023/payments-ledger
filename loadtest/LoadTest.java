import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Load test against a running ledger. No dependencies, run with:
 *
 *   java loadtest/LoadTest.java http://localhost:8080 [transfers=20000] [concurrency=64] [accounts=200]
 *
 * Opens and funds accounts, fires random transfers (about 1 in 10 is a deliberate retry of an earlier
 * idempotency key), then prints throughput, latency percentiles and the reconciliation result.
 */
public class LoadTest {

    static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-f-]{36})\"");
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public static void main(String[] args) throws Exception {
        String base = args.length > 0 ? args[0] : "http://localhost:8080";
        int total = args.length > 1 ? Integer.parseInt(args[1]) : 20_000;
        int concurrency = args.length > 2 ? Integer.parseInt(args[2]) : 64;
        int accountCount = args.length > 3 ? Integer.parseInt(args[3]) : 200;

        List<String> accounts = new ArrayList<>();
        for (int i = 0; i < accountCount; i++) {
            String body = post(base + "/accounts", null, "{\"owner\":\"load-" + i + "\",\"currency\":\"INR\"}").body();
            Matcher m = ID.matcher(body);
            if (!m.find()) {
                throw new IllegalStateException("could not open account: " + body);
            }
            accounts.add(m.group(1));
            post(base + "/accounts/" + m.group(1) + "/deposits", "fund-" + m.group(1), "{\"amountMinor\":1000000}");
        }

        long[] latenciesNanos = new long[total];
        AtomicInteger next = new AtomicInteger();
        ConcurrentHashMap<Integer, AtomicInteger> statusCounts = new ConcurrentHashMap<>();
        List<String> sentKeys = Collections.synchronizedList(new ArrayList<>());
        ConcurrentHashMap<String, String> bodyByKey = new ConcurrentHashMap<>();
        Semaphore inFlight = new Semaphore(concurrency);

        long start = System.nanoTime();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < total; i++) {
                inFlight.acquire();
                pool.submit(() -> {
                    try {
                        ThreadLocalRandom r = ThreadLocalRandom.current();
                        String key;
                        String body;
                        if (sentKeys.size() > 100 && r.nextInt(10) == 0) {
                            key = sentKeys.get(r.nextInt(sentKeys.size())); // retry an earlier request
                            body = bodyByKey.get(key);
                        } else {
                            String from = accounts.get(r.nextInt(accounts.size()));
                            String to;
                            do {
                                to = accounts.get(r.nextInt(accounts.size()));
                            } while (to.equals(from));
                            key = UUID.randomUUID().toString();
                            body = "{\"fromAccountId\":\"" + from + "\",\"toAccountId\":\"" + to
                                    + "\",\"amountMinor\":" + r.nextLong(1, 50_000) + ",\"currency\":\"INR\"}";
                            bodyByKey.put(key, body);
                            sentKeys.add(key);
                        }
                        long t0 = System.nanoTime();
                        int status = post(base + "/transfers", key, body).statusCode();
                        latenciesNanos[next.getAndIncrement()] = System.nanoTime() - t0;
                        statusCounts.computeIfAbsent(status, s -> new AtomicInteger()).incrementAndGet();
                    } catch (Exception e) {
                        statusCounts.computeIfAbsent(-1, s -> new AtomicInteger()).incrementAndGet();
                    } finally {
                        inFlight.release();
                    }
                });
            }
        }
        double seconds = (System.nanoTime() - start) / 1e9;

        int done = next.get();
        long[] sorted = java.util.Arrays.copyOf(latenciesNanos, done);
        java.util.Arrays.sort(sorted);
        String reconciliation = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/admin/reconciliation")).build(),
                HttpResponse.BodyHandlers.ofString()).body();

        System.out.printf("transfers: %d, concurrency: %d, accounts: %d%n", total, concurrency, accountCount);
        System.out.printf("throughput: %.0f requests/s over %.1f s%n", done / seconds, seconds);
        System.out.printf("latency ms: p50 %.1f, p95 %.1f, p99 %.1f, max %.1f%n", pct(sorted, 50), pct(sorted, 95),
                pct(sorted, 99), sorted.length == 0 ? 0 : sorted[sorted.length - 1] / 1e6);
        System.out.println("responses by status (201 new, 200 replay, 422 insufficient funds, -1 client error): "
                + statusCounts);
        System.out.println("reconciliation: " + reconciliation);
        if (!reconciliation.contains("\"ok\":true") || statusCounts.containsKey(500) || statusCounts.containsKey(-1)) {
            System.exit(1);
        }
    }

    static double pct(long[] sorted, int p) {
        if (sorted.length == 0) {
            return 0;
        }
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, i)] / 1e6;
    }

    static HttpResponse<String> post(String url, String idempotencyKey, String json) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
