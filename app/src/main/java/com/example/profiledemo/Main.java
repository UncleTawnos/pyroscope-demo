package com.example.profiledemo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.pyroscope.http.Format;
import io.pyroscope.javaagent.EventType;
import io.pyroscope.javaagent.PyroscopeAgent;
import io.pyroscope.javaagent.config.Config;
import io.pyroscope.labels.LabelsSet;
import io.pyroscope.labels.Pyroscope;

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
 * A tiny web app that emits Pyroscope profiling data.
 *
 * Clicking "Run pipeline" executes a chain of functions that call each other
 * in sequence. Each function sleeps for a base duration plus a smaller random
 * jitter (e.g. sleep(3s) + sleep(random[1-5]/10 s)) to simulate real-world
 * latency variation. Because most of the time is spent *sleeping*, the app
 * profiles in WALL-clock mode so that off-CPU (waiting) time shows up in the
 * flame graph as the nested call tree.
 */
public class Main {

    // A fixed pool of long-lived, named worker threads. They are pre-started before
    // the profiler so async-profiler's WALL engine registers them up front — freshly
    // spawned, mostly-sleeping threads can otherwise be missed by wall-clock sampling.
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(
            8, 8, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(),
            new ThreadPoolExecutor.AbortPolicy() {
            });
    private static final AtomicInteger ACTIVE = new AtomicInteger();

    static {
        WORKERS.setThreadFactory(r -> {
            Thread t = new Thread(r, "pipeline-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public static void main(String[] args) throws IOException {
        String serverAddress = env("PYROSCOPE_SERVER_ADDRESS", "http://localhost:4040");
        String appName = env("PYROSCOPE_APPLICATION_NAME", "profile-demo");
        // WALL captures sleeping/waiting time; CPU/ITIMER would only show on-CPU work.
        EventType event = EventType.valueOf(env("PYROSCOPE_PROFILING_EVENT", "WALL").toUpperCase());
        int port = Integer.parseInt(env("HTTP_PORT", "8080"));

        // Create the worker threads up front so they exist before profiling begins.
        WORKERS.prestartAllCoreThreads();

        PyroscopeAgent.start(
                new Config.Builder()
                        .setApplicationName(appName)
                        .setProfilingEvent(event)
                        .setFormat(Format.JFR)
                        .setServerAddress(serverAddress)
                        .build()
        );
        System.out.println("Pyroscope profiling -> " + serverAddress + " (app=" + appName + ", event=" + event + ")");

        HttpServer server = HttpServer.create(new java.net.InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", Main::handleIndex);
        // pipeline: one thread, run the chain 3x (~45s) so a single click is densely sampled.
        server.createContext("/work/pipeline", ex -> handleWork(ex, "pipeline", 1, 3, Main::requestPipeline));
        // burst: 5 concurrent threads, one pass each.
        server.createContext("/work/burst", ex -> handleWork(ex, "burst", 5, 1, Main::requestPipeline));
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.start();

        System.out.println("Web UI listening on http://localhost:" + port);
    }

    // ---- HTTP handlers -----------------------------------------------------

    private static void handleIndex(HttpExchange ex) throws IOException {
        if (!"/".equals(ex.getRequestURI().getPath())) {
            respond(ex, 404, "text/plain", "not found");
            return;
        }
        respond(ex, 200, "text/html; charset=utf-8", PAGE);
    }

    /**
     * Run the workload on {@code threads} background threads, {@code loops} passes each.
     * The work is wrapped in a Pyroscope label ("endpoint"); note that dynamic labels only
     * attach to samples in CPU/ITIMER mode, not WALL mode (the default here).
     */
    private static void handleWork(HttpExchange ex, String label, int threads, int loops, Runnable work) throws IOException {
        for (int t = 0; t < threads; t++) {
            WORKERS.submit(() -> {
                ACTIVE.incrementAndGet();
                try {
                    Pyroscope.LabelsWrapper.run(new LabelsSet("endpoint", label), () -> {
                        for (int i = 0; i < loops; i++) work.run();
                    });
                } finally {
                    ACTIVE.decrementAndGet();
                }
            });
        }
        respond(ex, 202, "text/plain",
                "started '" + label + "': " + threads + " thread(s) x " + loops + " pass(es). active runs: " + ACTIVE.get()
                        + "\nOpen the flame graph for service 'profile-demo' (profile type 'wall') in ~15-30s.");
    }

    // ---- The pipeline: functions calling each other in sequence ------------

    /** Top-level request flow — calls each stage in order. */
    private static void requestPipeline() {
        authenticate();
        String raw = fetchData();
        Record[] parsed = parseResponse(raw);
        Record[] processed = processRecords(parsed);
        persist(processed);
        notifyDownstream();
    }

    private static void authenticate() {
        nap(1);                 // ~1.0-1.5s : verify an auth token
    }

    private static String fetchData() {
        nap(1);                 // ~1.0-1.5s : open connection / send request
        return queryDatabase(); // nested call
    }

    /** Nested under fetchData — appears as a child frame in the flame graph. */
    private static String queryDatabase() {
        nap(3);                 // ~3.0-3.5s : the slow dependency
        return "rows:1000";
    }

    private static Record[] parseResponse(String raw) {
        nap(1);                 // ~1.0-1.5s : deserialize
        Record[] out = new Record[256];
        for (int i = 0; i < out.length; i++) out[i] = new Record(i, raw);
        return out;
    }

    private static Record[] processRecords(Record[] in) {
        nap(1);                 // ~1.0-1.5s : orchestration overhead
        validateRecords(in);    // nested
        enrichRecords(in);      // nested
        return in;
    }

    private static void validateRecords(Record[] in) {
        nap(1);                 // ~1.0-1.5s : mostly waiting...
        crunch(400);            // ...plus a little real CPU work (shows as on-CPU frames)
    }

    private static void enrichRecords(Record[] in) {
        nap(2);                 // ~2.0-2.5s : call an enrichment service
    }

    private static void persist(Record[] in) {
        nap(2);                 // ~2.0-2.5s : write to storage
    }

    private static void notifyDownstream() {
        nap(1);                 // ~1.0-1.5s : publish an event
    }

    // ---- Timing helpers ----------------------------------------------------

    /**
     * Sleep for a base number of seconds plus a smaller random jitter, i.e.
     * sleep(baseSeconds) + sleep(random[1-5]/10 s). Models latency with jitter.
     */
    private static void nap(int baseSeconds) {
        try {
            Thread.sleep(baseSeconds * 1000L);                                  // fixed base
            Thread.sleep(ThreadLocalRandom.current().nextInt(1, 6) * 100L);     // 0.1s .. 0.5s jitter
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A bit of genuine CPU work so the flame graph isn't 100% sleep. */
    private static void crunch(long millis) {
        long end = System.currentTimeMillis() + millis;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] data = "pyroscope-demo".getBytes(StandardCharsets.UTF_8);
            while (System.currentTimeMillis() < end) {
                data = md.digest(data);
            }
            sink(data.length);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private record Record(int id, String source) {}

    // ---- misc --------------------------------------------------------------

    private static volatile long SINK;

    private static void sink(long v) {
        SINK = v; // prevent the JIT from optimizing the work away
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
              <title>Pyroscope Profiling Demo</title>
              <style>
                body { font-family: system-ui, sans-serif; max-width: 760px; margin: 40px auto; padding: 0 16px; color: #1a1a1a; }
                h1 { margin-bottom: 4px; }
                p.sub { color: #666; margin-top: 0; }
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
              <h1>🔥 Pyroscope Profiling Demo</h1>
              <p class="sub">Runs a chain of functions that call each other in sequence. Each function
              sleeps a base time plus a small random jitter, so the WALL-clock flame graph shows the
              nested call tree with realistic latency.</p>

              <div class="chain">
                <strong>Call sequence (base sleep, + 0.1–0.5s jitter each):</strong>
                <ul>
                  <li><code>requestPipeline()</code>
                    <ul>
                      <li><code>authenticate()</code> — 1s</li>
                      <li><code>fetchData()</code> — 1s → <code>queryDatabase()</code> — 3s</li>
                      <li><code>parseResponse()</code> — 1s</li>
                      <li><code>processRecords()</code> — 1s → <code>validateRecords()</code> 1s + CPU, <code>enrichRecords()</code> 2s</li>
                      <li><code>persist()</code> — 2s</li>
                      <li><code>notifyDownstream()</code> — 1s</li>
                    </ul>
                  </li>
                </ul>
                Total ≈ 13–16s per pass.
              </div>

              <div class="grid">
                <button onclick="run('pipeline')">Run pipeline<small>1 thread × 3 passes (~45s)</small></button>
                <button onclick="run('burst')">Burst x5<small>5 concurrent passes</small></button>
              </div>

              <div id="log">Ready. Profiles flush to Pyroscope every ~10s.</div>

              <p class="sub" style="margin-top:24px">
                View in Grafana (<code>Explore → Pyroscope</code>) or the Pyroscope UI at <code>:4040</code>.
                Choose service <code>profile-demo</code> and profile type <code>wall</code> — the nested
                sleeps show up as the call tree, e.g. <code>queryDatabase</code> (~3s) is the widest leaf.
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
