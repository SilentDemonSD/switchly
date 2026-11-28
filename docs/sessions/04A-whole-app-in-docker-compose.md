# Session 4A — The whole app, one command

**Previous:** [Session 3B — Spring Boot meets Postgres](03B-spring-boot-meets-postgres.md) · **Next:** [Session 4B — One flag, three environments](04B-environments-and-signup.md)

Until now, running Switchly meant two things: Postgres in Docker, and the Spring Boot app from your IDE.

By the end of this session, **one command** starts both:

```bash
docker compose up -d
```

The app that starts is the **reference app** — the instructor's latest version, published after every session. You don't need Java, Maven or an IDE to run it. If you fall behind, or your own code breaks, the working version is always one command away.

You'll still write and run **your own** code from your IDE, exactly as before.

|                         | Your own code                      | The reference app                         |
| ----------------------- | ---------------------------------- | ----------------------------------------- |
| What it is              | What you type in class             | The instructor's latest version           |
| How you start it        | IDE, or `./mvnw spring-boot:run`   | `docker compose up -d`                    |
| Address                 | `http://localhost:8080`            | `http://localhost:8080`                   |
| Its tables live in      | Postgres, schema `public`          | Postgres, schema `reference`              |

Both use port 8080, so **run one at a time**. Step 5 shows how to switch.

---

## Step 1 — Add the app to `docker-compose.yml`

Replace everything in `infra/docker-compose.yml` with:

```yaml
services:
  postgres:
    image: postgres:17
    container_name: switchly-postgres
    environment:
      POSTGRES_DB: switchly
      POSTGRES_USER: switchly
      POSTGRES_PASSWORD: switchly
    ports:
      - "15432:5432"
    volumes:
      - switchly-db-data:/var/lib/postgresql/data

  api:
    image: completeinterview/switchly-api:latest
    pull_policy: always
    container_name: switchly-api
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/switchly?currentSchema=reference
      SPRING_FLYWAY_SCHEMAS: reference
    ports:
      - "8080:8080"
    depends_on:
      - postgres
    restart: on-failure

volumes:
  switchly-db-data:
```

The `postgres` part is unchanged from session 3A. The new part is `api`:

| Line | Meaning |
| --- | --- |
| `image: completeinterview/switchly-api:latest` | The reference app, published on Docker Hub. It's built for both Windows and Mac. |
| `pull_policy: always` | Every time you run `docker compose up -d`, check Docker Hub for a newer version first. That's how you get the instructor's latest code without doing anything. |
| `container_name: switchly-api` | The name you'll see in `docker compose ps` and Docker Desktop. |
| `SPRING_DATASOURCE_URL: …postgres:5432…` | Where the database is — explained below. |
| `SPRING_FLYWAY_SCHEMAS: reference` | Flyway creates a schema called `reference` and builds the app's tables there. Explained in Step 4. |
| `"8080:8080"` | Your laptop's door 8080 → the container's door 8080. |
| `depends_on: - postgres` | Start Postgres before the app. |
| `restart: on-failure` | If the app crashes, Docker starts it again. Explained below. |

### Why `postgres:5432` and not `localhost:15432`?

Your own app runs **on your laptop**, so it reaches Postgres through your laptop's door: `localhost:15432`.

The reference app runs **inside a container**. Inside a container, `localhost` means _the container itself_ — and there's no Postgres in there. Instead, Docker Compose puts all the services in this file on one private network, where **each service can reach the others by its service name**. So from inside the `api` container, Postgres is simply `postgres`, on Postgres's own door, `5432`.

```
 your laptop
 ├── your own app (IDE) ──── localhost:15432 ──┐
 │                                             ▼
 └── Docker's private network          ┌──────────────┐
     ├── api ──── postgres:5432 ──────►│   postgres   │
     └── postgres                      └──────────────┘
```

> `15432` is only for things **outside** Docker. Containers talk to each other directly.

### How does an environment variable change the app's settings?

The app inside the image has the same `application.yaml` you wrote in session 3B — the one that says `localhost:15432`. We don't change the image. Instead, we give it an **environment variable**.

Spring Boot reads both, and **the environment variable wins**. The name is the same setting, written in capitals with underscores:

```
spring.datasource.url    ←→    SPRING_DATASOURCE_URL
spring.flyway.schemas    ←→    SPRING_FLYWAY_SCHEMAS
```

That's how one image can run anywhere: on your laptop, in Docker, and later on a real server. Only the settings change.

### Why `restart: on-failure`?

`depends_on` starts Postgres **first** — but "started" doesn't mean "ready". On a slow laptop, the app can try to connect while Postgres is still getting ready, fail, and stop. With `restart: on-failure`, Docker simply starts it again, a few seconds later, and by then Postgres is ready.

---

## Step 2 — Start everything

**Stop your own app first** if it's running in your IDE — the reference app needs port 8080.

Then, in your terminal:

```bash
cd infra
docker compose up -d
```

The first time, Docker downloads the reference app's image (around 200 MB):

```
 ✔ api Pulled
 ✔ Container switchly-postgres  Running
 ✔ Container switchly-api       Started
```

Check both are running:

```bash
docker compose ps
```

```
NAME                IMAGE                                   ...   STATUS          PORTS
switchly-api        completeinterview/switchly-api:latest   ...   Up 10 seconds   0.0.0.0:8080->8080/tcp
switchly-postgres   postgres:17                             ...   Up 2 days       0.0.0.0:15432->5432/tcp
```

Watch the app's log:

```bash
docker compose logs -f api
```

The `-f` means "follow" — keep showing new lines as they appear. You'll see the same kind of log as when you run the app yourself:

```
Creating schema "reference" ...
Migrating schema "reference" to version "1 - create organization project flag"
...
Started SwitchlyApiApplication in 3.6 seconds
```

Press `Ctrl + C` to stop **watching** the log. The app keeps running.

---

## Step 3 — Try it

```bash
curl http://localhost:8080/api/v1/orgs
```

```
[]
```

An empty list — the reference app has its own, empty tables. Create an organization:

```bash
curl -X POST http://localhost:8080/api/v1/orgs \
  -H "Content-Type: application/json" -d '{"name": "Zomato"}'
```

```bash
curl http://localhost:8080/api/v1/orgs
```

```
[{"id":"08a55352-…","name":"Zomato"}]
```

Now restart everything:

```bash
docker compose down
docker compose up -d
```

Wait a few seconds for the app to start (`docker compose logs api` should end with `Started SwitchlyApiApplication`), then:

```bash
curl http://localhost:8080/api/v1/orgs
```

Zomato is still there.

> **What can the reference app do?** Whatever the instructor has built so far. Right now, that's everything up to the last session. After each session, it learns the new things too.

---

## Step 4 — Where its data lives

Open psql (still in `infra`):

```bash
docker compose exec postgres psql -U switchly -d switchly
```

List the **schemas**:

```sql
\dn
```

```
        List of schemas
   Name    |       Owner
-----------+-------------------
 public    | pg_database_owner
 reference | switchly
(2 rows)
```

A **schema** is a folder of tables inside one database. Until now, everything you made lived in the default one, `public`. The reference app keeps its tables in its own schema, `reference`.

Look at its data — put the schema name in front of the table:

```sql
SELECT * FROM reference.organization;
```

```
                  id                  |  name
--------------------------------------+--------
 08a55352-7f1a-45b5-b190-f4145621a8d8 | Zomato
(1 row)
```

And your own tables are exactly where you left them:

```sql
\dt
```

`\dt` shows only `public` — your own app's tables, untouched.

### Why keep them apart?

The reference app is usually **ahead** of your code. After today, it will already have new tables and columns that you haven't written yet. If both apps shared one set of tables, the reference app would change them, and the next time you started your own app, it would fail — complaining about tables and columns your code doesn't know about. With separate schemas, they never touch each other.

Quit psql (`\q`).

---

## Step 5 — Switching between the reference app and your own code

All of these run in the `infra` folder:

| I want to…                                   | Run                                                                      |
| -------------------------------------------- | ------------------------------------------------------------------------ |
| Run the reference app                        | `docker compose up -d`                                                   |
| Work on **my own** code                      | `docker compose stop api`, then start your app from your IDE as usual    |
| Go back to the reference app                 | Stop your own app, then `docker compose up -d`                           |
| Get the instructor's newest version          | `docker compose up -d` — it checks for a new version every time          |
| Stop everything for the day                  | `docker compose down`                                                    |

`docker compose stop api` stops only the reference app. **Postgres keeps running** — your own app needs it.

---

## Step 6 — For the instructor: publishing the reference app

> **Students:** you can skip this step. It explains how the image you just used gets to Docker Hub.

At the end of every session, the instructor runs one script. It builds the app from the repository's `api` folder, for both Mac (arm64) and Windows (amd64), and pushes it to Docker Hub as `latest`.

`infra/push-api-image.sh`:

```bash
#!/usr/bin/env bash
# Builds the Switchly API image for both Mac (arm64) and Windows/Linux (amd64),
# and pushes it to Docker Hub as :latest.
#
# Before the first run:  docker login
# Then, at the end of every session:  ./infra/push-api-image.sh
set -euo pipefail

IMAGE="completeinterview/switchly-api:latest"
BUILDER="switchly-builder"
API_DIR="$(cd "$(dirname "$0")/../api" && pwd)"

# A builder that can make images for more than one platform. Created once, then reused.
if ! docker buildx inspect "$BUILDER" >/dev/null 2>&1; then
  docker buildx create --name "$BUILDER" --driver docker-container
fi

docker buildx build \
  --builder "$BUILDER" \
  --platform linux/amd64,linux/arm64 \
  --tag "$IMAGE" \
  --push \
  "$API_DIR"

echo "Pushed $IMAGE"
```

One-time setup:

```bash
docker login
chmod +x infra/push-api-image.sh
```

On Docker Hub, make sure the `switchly-api` repository is **Public** (repository → Settings → Visibility), so students can download it without logging in.

Then, at the end of every session, from the `switchly` folder:

```bash
./infra/push-api-image.sh
```

The first run takes several minutes — it downloads every Maven dependency inside a fresh builder. After that, only your code is rebuilt, so it's quick.

> **Why a special builder?** A normal `docker build` makes an image for the machine you're on only. An image built on a Mac (arm64) runs on a Mac but not on most Windows PCs (amd64). `docker buildx` with `--platform linux/amd64,linux/arm64` builds both and publishes them under one name; each laptop downloads the version that fits it.

---

## Your final structure

```
switchly/
├── api/                          (unchanged)
├── docs/
└── infra/
    ├── docker-compose.yml        ← new `api` service
    └── push-api-image.sh         ← new (for the instructor)
```

---

## New words

| Word | Meaning |
| --- | --- |
| **Reference app** | The instructor's latest version of Switchly, published as a Docker image after every session. |
| **Docker Hub** | A public website that stores Docker images, so anyone can download them. |
| **Pull** | Download an image. `pull_policy: always` = check for a newer one on every `up`. |
| **Service name** | The name of a service in `docker-compose.yml` (`postgres`, `api`). Containers use it to reach each other. |
| **Environment variable** | A setting given to a program from outside. `SPRING_DATASOURCE_URL` overrides `spring.datasource.url` from `application.yaml`. |
| **Schema** | A folder of tables inside one database. `public` is the default; the reference app uses `reference`. |

---

## If something goes wrong

| You see | Fix |
| --- | --- |
| `Ports are not available: exposing port TCP 0.0.0.0:8080 ... address already in use` | Your own app is still running on 8080. Stop it in your IDE, then `docker compose up -d` again. |
| `pull access denied for completeinterview/switchly-api, repository does not exist or may require 'docker login'` | The image hasn't been published yet, or the Docker Hub repository isn't public. Tell your instructor. |
| `toomanyrequests: You have reached your unauthenticated pull rate limit` | Docker Hub limits downloads from people who aren't logged in — and a whole class shares one Wi-Fi address. Create a free Docker Hub account, run `docker login`, and try again. |
| `no matching manifest for linux/amd64` (or `arm64`) | The image was pushed without the script, for one platform only. The instructor should run `./infra/push-api-image.sh`. |
| `docker compose ps` shows `switchly-api` as `Restarting`, or it's missing | Look at why: `docker compose logs api`. Scroll to the first `Caused by:` line. |
| `curl: (7) Failed to connect to localhost port 8080` | The app is still starting. Wait a few seconds, check `docker compose logs api` for `Started SwitchlyApiApplication`. |
| `curl` works, but you see an old version | `docker compose up -d` again — it pulls the newest version. |
| Your own app fails to start after using the reference app | Make sure your own `application.yaml` still says `localhost:15432/switchly` — **without** `?currentSchema=reference`. That setting belongs only in `docker-compose.yml`. |

---

## Checkpoint

- ✅ `docker compose up -d` starts both `switchly-postgres` and `switchly-api`.
- ✅ `curl http://localhost:8080/api/v1/orgs` answers, and what you create survives `docker compose down` / `up -d`.
- ✅ You can explain why the app inside Docker uses `postgres:5432` and not `localhost:15432`.
- ✅ You can explain how `SPRING_DATASOURCE_URL` changes the app's settings without changing the image.
- ✅ You know how to switch between the reference app and your own code (Step 5).

**Next:** stop the reference app (`docker compose stop api`) — in session 4B, your own code learns about environments and users.
