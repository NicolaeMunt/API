# GameVault: one database per API instance

Every deployment unit is a **pair**: one API instance plus one `mongod`.
All the `mongod`s form one MongoDB replica set (`rs0`):

```
                 nginx (least_conn, rate limit)
        ┌──────────┬─────┴─────┬──────────┐
      api-0      api-1       api-2  …   api-N          writes ─► PRIMARY (any pair)
        │ reads    │ reads     │ reads    │             reads  ─► own mongod
     mongo-0 ◄── mongo-1 ◄── mongo-2 … mongo-N
     (PRIMARY)  oplog replication (built into MongoDB)
                       ▲
                rs-controller  ── adds/removes members when pairs come and go
                       Redis (shared cache)
```

| Concern | Who handles it |
|---|---|
| Writes | the driver always sends them to the current **primary** |
| Reads | `readPreference=nearest&readPreferenceTags=member:<own mongod>`, falling back to any member if the own one is down, still syncing, or > 90 s behind (`maxStalenessSeconds=90`) |
| Copying data to replicas | `mongod` itself (initial sync + oplog) |
| Failover | replica-set election (a new primary in about 10 s) |
| Membership (add/remove when you scale) | **`replicaset-controller/`**, the "sync worker" |

Reads that feed a write (`update`, `delete`, duplicate check in `create`) are
forced to the primary in `GameRepository` (`@ReadPreference("primary")`), so a
lagging replica can't resurrect deleted games or let duplicates through.
`update` uses `@CachePut`, so a stale replica read can't refill the cache.

## Docker Compose

```bash
cd deploy/docker
./generate.sh 5                                  # 5 pairs -> docker-compose.yml + nginx.conf
docker compose up -d --build --remove-orphans
docker compose logs -f rs-controller             # watch it initiate the set
curl -i localhost/whoami                         # X-Instance-Id rotates across api-0..4
```

Scale to 7 pairs, or back to 3:

```bash
./generate.sh 7 && docker compose up -d --remove-orphans
./generate.sh 3 && docker compose up -d --remove-orphans
docker volume rm gamevault_mongo-3-data gamevault_mongo-4-data   # drop removed members' data
```

Inspect the set: `docker compose exec mongo-0 mongosh --eval "rs.status().members.map(m => [m.name, m.stateStr])"`

Notes:
- **Port 80 is taken** (e.g. by the host nginx from `deploy/nginx/gamevault`):
  `GAMEVAULT_PORT=8088 docker compose up -d`.
- **Project lives in WSL and you run `docker` from Windows**: the `nginx.conf`
  bind mount fails with `accessing specified distro mount service` unless
  Docker Desktop → Settings → Resources → WSL integration is enabled for the distro.
- nginx is recreated automatically when the pair count changes (the
  `gamevault.pairs` label changes), which loads the new upstream list.

## Kubernetes

Meant for a local cluster (Docker Desktop Kubernetes, kind or minikube).

```bash
docker build -t gamevault-api:local .
docker build -t gamevault-rs-controller:local deploy/replicaset-controller
# kind:     kind load docker-image gamevault-api:local gamevault-rs-controller:local
# minikube: minikube image load gamevault-api:local gamevault-rs-controller:local

kubectl apply -k deploy/k8s
kubectl -n gamevault get pods -w                 # gamevault-0..4 come up one by one (2/2 containers)
kubectl -n gamevault logs deploy/rs-controller -f
kubectl -n gamevault port-forward svc/nginx 8089:80   # then: curl -i localhost:8089/whoami
```

On Docker Desktop's Kubernetes, locally built images are visible to the
cluster directly; no image loading step is needed.

Each `gamevault-<n>` pod holds both containers (`api` and `mongod`). Scaling the
StatefulSet therefore creates or deletes API and database together:

```bash
kubectl -n gamevault scale statefulset gamevault --replicas=6
```

The controller reads `spec.replicas`, adds `gamevault-5` to the replica set,
and MongoDB copies the data to it. On scale-down, the PVC of the removed pod is
deleted (`persistentVolumeClaimRetentionPolicy.whenScaled: Delete`).

## Rules and limits

- **Scale down gradually.** Removing more than half of the voting members at
  once leaves the survivors without a majority, so they can't elect a primary.
  The controller recovers by force-reconfiguring after 30 s, but writes that
  only reached the removed members can be lost. Go 5 → 4 → 3, not 5 → 1.
- **Max 7 voters.** Pairs beyond the 7th join as non-voting members. They can
  still be read from but never become primary. They are promoted when room frees up.
- **Scaling the database scales the data.** Every new pair copies the whole
  dataset before it's used for reads (until then its API reads from other members).
- **Deleted-game cache window.** After `delete`, a `GET` that hits a replica
  that hasn't caught up yet (usually milliseconds) can re-cache the game until
  the TTL expires.
- **Lab setup, not production:** no MongoDB auth or keyFile, and no TLS.
  For production, use the MongoDB Kubernetes Operator and scale the API and the
  database independently.
