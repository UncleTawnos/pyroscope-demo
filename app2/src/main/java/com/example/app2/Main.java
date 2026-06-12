package com.example.app2;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * APP2 — a checkout-style pipeline that emits Pyroscope profiling data.
 *
 * Unlike app1, this app contains NO Pyroscope code. Profiling is attached
 * entirely via the Java agent at startup:
 *
 *   java -javaagent:pyroscope.jar -jar profile-demo-app2.jar
 *
 * with PYROSCOPE_* environment variables configuring the agent (see Dockerfile
 * and docker-compose.yml). The functions sleep for a base duration plus a
 * smaller random jitter to simulate latency, so the WALL-clock flame graph
 * shows the nested call tree.
 */
public class Main {

    // Long-lived, named worker threads, pre-started so the WALL profiler registers them.
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            8, 8, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
    private static final AtomicInteger ACTIVE = new AtomicInteger();

    static {
        WORKERS.setThreadFactory(r -> {
            Thread t = new Thread(r, "checkout-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(env("HTTP_PORT", "8080"));

        // Threads exist before the agent begins profiling.
        WORKERS.prestartAllCoreThreads();

        HttpServer server = HttpServer.create(new java.net.InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", Main::handleIndex);
        server.createContext("/work/checkout", ex -> handleWork(ex, "checkout", 1, 3, Main::handleCheckout));
        server.createContext("/work/burst", ex -> handleWork(ex, "burst", 5, 1, Main::handleCheckout));
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.start();

        System.out.println("APP2 web UI listening on http://localhost:" + port
                + " (profiling via -javaagent; app=" + env("PYROSCOPE_APPLICATION_NAME", "profile-demo-app2") + ")");
    }

    // ---- HTTP handlers -----------------------------------------------------

    private static void handleIndex(HttpExchange ex) throws IOException {
        if (!"/".equals(ex.getRequestURI().getPath())) {
            respond(ex, 404, "text/plain", "not found");
            return;
        }
        respond(ex, 200, "text/html; charset=utf-8", PAGE);
    }

    private static void handleWork(HttpExchange ex, String label, int threads, int loops, Runnable work) throws IOException {
        for (int t = 0; t < threads; t++) {
            WORKERS.submit(() -> {
                ACTIVE.incrementAndGet();
                try {
                    for (int i = 0; i < loops; i++) work.run();
                } finally {
                    ACTIVE.decrementAndGet();
                }
            });
        }
        respond(ex, 202, "text/plain",
                "started '" + label + "': " + threads + " thread(s) x " + loops + " pass(es). active runs: " + ACTIVE.get()
                        + "\nOpen the flame graph for service 'profile-demo-app2' (profile type 'wall') in ~15-30s.");
    }

    // ---- The checkout pipeline: functions calling each other in sequence ---

    private static void handleCheckout() {
        validateCart();
        reservePayment();
        reserveInventory();
        createShipment();
        sendConfirmation();
    }

    private static void validateCart() {
        nap(1);                  // ~1.0-1.5s : check items/prices
    }

    private static void reservePayment() {
        nap(1);                  // ~1.0-1.5s : authorize
        callPaymentGateway();    // nested
    }

    /** Nested under reservePayment — the slow external dependency. */
    private static void callPaymentGateway() {
        nap(3);                  // ~3.0-3.5s : 3rd-party gateway round trip
    }

    private static void reserveInventory() {
        nap(1);                  // ~1.0-1.5s : decrement stock
    }

    private static void createShipment() {
        nap(2);                  // ~2.0-2.5s : create label / book carrier
        computeRoute();          // nested
    }

    private static void computeRoute() {
        nap(1);                  // ~1.0-1.5s : mostly waiting...
        crunch(400);             // ...plus a little real CPU work
    }

    private static void sendConfirmation() {
        nap(1);                  // ~1.0-1.5s : email / publish event
    }

    // ---- Timing helpers ----------------------------------------------------

    /** sleep(baseSeconds) + sleep(random[1-5]/10 s) — base latency plus jitter. */
    private static void nap(int baseSeconds) {
        try {
            Thread.sleep(baseSeconds * 1000L);
            Thread.sleep(ThreadLocalRandom.current().nextInt(1, 6) * 100L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A bit of genuine CPU work so the flame graph isn't 100% sleep. */
    private static void crunch(long millis) {
        long end = System.currentTimeMillis() + millis;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] data = "app2-checkout".getBytes(StandardCharsets.UTF_8);
            while (System.currentTimeMillis() < end) {
                data = md.digest(data);
            }
            sink(data.length);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---- misc --------------------------------------------------------------

    private static volatile long SINK;

    private static void sink(long v) {
        SINK = v;
    }

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return (v == null || v.isBlank()) ? def : v;
    }

    private static void respond(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static final String PAGE = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>Pyroscope Demo — APP2 (javaagent)</title>
              <style>
                body { font-family: system-ui, sans-serif; max-width: 760px; margin: 40px auto; padding: 0 16px; color: #1a1a1a; }
                h1 { margin-bottom: 4px; }
                p.sub { color: #666; margin-top: 0; }
                .badge { display:inline-block; background:#1f6feb; color:#fff; font-size:12px; padding:2px 8px; border-radius:6px; vertical-align:middle; }
                .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin: 24px 0; }
                button { font-size: 16px; padding: 16px; border: 1px solid #ccc; border-radius: 10px;
                         background: #fafafa; cursor: pointer; transition: background .1s; }
                button:hover { background: #efefef; }
                button small { display: block; color: #777; font-weight: normal; margin-top: 4px; }
                #log { white-space: pre-wrap; background: #111; color: #0f0; padding: 14px; border-radius: 10px;
                       min-height: 70px; font-family: ui-monospace, monospace; font-size: 13px; }
                code { background: #f0f0f0; padding: 1px 5px; border-radius: 4px; }
                .chain { background:#f7f7f7; border:1px solid #eee; border-radius:10px; padding:14px 18px; font-size:14px; }
                .chain ul { margin:6px 0; } .chain li { margin:2px 0; }
              </style>
            </head>
            <body>
              <h1>🛒 Pyroscope Demo — APP2 <span class="badge">profiled via -javaagent</span></h1>
              <p class="sub">A checkout pipeline. This app has <strong>no Pyroscope code</strong> — the agent is
              attached at startup with <code>-javaagent:pyroscope.jar</code> and configured via
              <code>PYROSCOPE_*</code> env vars. Each function sleeps a base time plus jitter, so the WALL-clock
              flame graph shows the nested call tree.</p>

              <div class="chain">
                <strong>Call sequence (base sleep, + 0.1–0.5s jitter each):</strong>
                <ul>
                  <li><code>handleCheckout()</code>
                    <ul>
                      <li><code>validateCart()</code> — 1s</li>
                      <li><code>reservePayment()</code> — 1s → <code>callPaymentGateway()</code> — 3s</li>
                      <li><code>reserveInventory()</code> — 1s</li>
                      <li><code>createShipment()</code> — 2s → <code>computeRoute()</code> — 1s + CPU</li>
                      <li><code>sendConfirmation()</code> — 1s</li>
                    </ul>
                  </li>
                </ul>
                Total ≈ 10–13s per pass.
              </div>

              <div class="grid">
                <button onclick="run('checkout')">Run checkout<small>1 thread × 3 passes (~35s)</small></button>
                <button onclick="run('burst')">Burst x5<small>5 concurrent passes</small></button>
              </div>

              <div id="log">Ready. Profiles flush to Pyroscope every ~10s.</div>

              <p class="sub" style="margin-top:24px">
                View in Grafana (<code>Explore → Pyroscope</code>) or the Pyroscope UI at <code>:4040</code>.
                Choose service <code>profile-demo-app2</code> and profile type <code>wall</code>.
              </p>

              <script>
                async function run(name) {
                  const log = document.getElementById('log');
                  log.textContent = 'starting ' + name + '...';
                  try {
                    const res = await fetch('/work/' + name, { method: 'POST' });
                    log.textContent = await res.text();
                  } catch (e) {
                    log.textContent = 'error: ' + e;
                  }
                }
              </script>
            </body>
            </html>
            """;
}
