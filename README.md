# Pyroscope + Grafana + demo apps

A local profiling playground:

- **Pyroscope** — continuous profiling backend (`:4040`)
- **Grafana** — UI with the Pyroscope datasource + dashboard pre-provisioned (`:3000`)
- **profile-demo** (`app/`) — Java web app, profiling started **programmatically** via the SDK (`:8888`)
- **profile-demo-app2** (`app2/`) — Java web app, profiling attached via **`-javaagent`** (no SDK in code) (`:8889`)

The two apps demonstrate the two ways to integrate the Pyroscope Java client.
See [Two ways to attach Pyroscope](#two-ways-to-attach-pyroscope) below.

## Run

```bash
docker compose up -d --build
```

| Service     | URL                              | Notes                                   |
|-------------|----------------------------------|-----------------------------------------|
| Demo app (SDK) | http://localhost:8888         | `profile-demo` — run the request pipeline |
| Demo app2 (javaagent) | http://localhost:8889  | `profile-demo-app2` — run the checkout pipeline |
| Pyroscope   | http://localhost:4040            | Native flame-graph UI                   |
| Grafana     | http://localhost:3000            | Login `admin` / `admin`                 |

Grafana comes pre-provisioned with:
- the **Pyroscope datasource** (uid `pyroscope`, pointing at `http://pyroscope:4040`), and
- a **dashboard** "Pyroscope Demo — profile-demo" in the **Pyroscope** folder
  (Dashboards → Pyroscope), with a time-series panel and a flame-graph panel.
  Use the **Service** dropdown to switch between `profile-demo` and
  `profile-demo-app2`, and the **Profile type** dropdown to switch between
  `wall` and `cpu`.

All ports bind to `0.0.0.0`, so they're reachable from other machines on your
network (use the host's IP). The demo apps use host ports **8888** / **8889**
(8080 was already taken on this machine); change them in `docker-compose.yml`
if you like.

## Two ways to attach Pyroscope

Both apps profile in WALL mode and ship to the same Pyroscope server; the only
difference is *how the agent is attached*.

| | `app/` (`profile-demo`) | `app2/` (`profile-demo-app2`) |
|---|---|---|
| Method | **SDK** — `PyroscopeAgent.start(...)` in `main()` | **`-javaagent`** — injected at JVM startup |
| Pyroscope in the code? | Yes (`io.pyroscope:agent` dependency + imports) | **No** — plain app, zero Pyroscope code |
| Config | `Config.Builder` in Java | `PYROSCOPE_*` env vars |
| Where set | `app/.../Main.java` | `app2/Dockerfile` + `docker-compose.yml` |

**app2** follows the
[Grafana "start Pyroscope as javaagent" guide](https://grafana.com/docs/pyroscope/latest/configure-client/language-sdks/java/#start-pyroscope-as-javaagent):
the agent jar (`io.pyroscope:agent`) is downloaded in the Dockerfile and the
JVM is started with `-javaagent:/opt/pyroscope.jar`. The agent is configured
purely through environment variables:

```yaml
PYROSCOPE_APPLICATION_NAME=profile-demo-app2
PYROSCOPE_SERVER_ADDRESS=http://pyroscope:4040
PYROSCOPE_FORMAT=jfr
PYROSCOPE_PROFILER_EVENT=wall      # wall-clock so sleeps show up; or itimer/cpu
PYROSCOPE_PROFILING_ENABLED=true
```

This is the recommended approach for apps you don't want to modify — no code
or build changes, just `-javaagent` + env vars.

## How it works

`app/` is a Maven project. It starts the Pyroscope Java SDK programmatically
(`PyroscopeAgent.start(...)`, JFR format) and serves a web UI.

Clicking a button runs `requestPipeline()`, a chain of functions that call each
other in sequence. Each function sleeps for a base duration plus a smaller
random jitter — `sleep(baseSeconds) + sleep(random[1-5]/10 s)` — to simulate
real-world latency with variation:

```
requestPipeline()
├── authenticate()        ~1s
├── fetchData()           ~1s
│   └── queryDatabase()   ~3s   (the slow dependency)
├── parseResponse()       ~1s
├── processRecords()      ~1s
│   ├── validateRecords() ~1s + a little real CPU work
│   └── enrichRecords()   ~2s
├── persist()             ~2s
└── notifyDownstream()    ~1s
```

### Why WALL-clock profiling

The app profiles in **WALL** mode (`PYROSCOPE_PROFILING_EVENT=WALL`). Most of the
time here is spent *sleeping*, which consumes no CPU — so CPU/ITIMER profiling
would show almost nothing. WALL mode samples threads regardless of state, so the
waiting time shows up as the nested call tree, with `queryDatabase` (~3s) the
widest frame.

The flame graph reflects the sleeps proportionally. Measured over a burst of 5
runs, subtree wall times line up with the base sleeps (e.g. `queryDatabase`
≈ 16s ≈ 5 × 3.3s).

> **Note:** the code wraps each run in a Pyroscope label
> (`Pyroscope.LabelsWrapper.run(new LabelsSet("endpoint", ...), ...)`), but
> dynamic labels only attach to samples in CPU/ITIMER mode — **not** WALL mode.
> Set `PYROSCOPE_PROFILING_EVENT=ITIMER` in `docker-compose.yml` if you want to
> filter by `endpoint=...`, but then the sleeps will no longer appear.

Profiles flush every ~10s. Click a button, wait ~15-30s, then open the flame
graph for service `profile-demo`, profile type `wall`. The **Burst x5** button
generates the densest flame graph.

## Stop

```bash
docker compose down          # keep data volumes
docker compose down -v       # also wipe Pyroscope/Grafana data
```
