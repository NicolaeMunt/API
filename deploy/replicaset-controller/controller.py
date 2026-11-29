"""
Replica-set controller for GameVault.

Every GameVault "pair" is one API instance plus one mongod. This worker keeps
the MongoDB replica set's membership equal to the number of pairs:

  * bootstrap  - when every member is up and none is initialised, run
                 replSetInitiate with all of them
  * scale up   - a new pair's mongod is added to the set (it then copies the
                 data from the others via MongoDB's initial sync + oplog)
  * scale down - members whose pair no longer exists are removed
  * tags       - each member is tagged {member: <name>} so its API instance can
                 read from it with readPreferenceTags=member:<name>

The data itself is replicated by mongod (primary -> oplog -> secondaries);
this worker only manages *who* is in the set. It changes at most one member
per iteration, because MongoDB only allows one voting-member change per
reconfig.

Modes (env MODE):
  static      - number of members comes from env MEMBERS (Docker Compose)
  kubernetes  - number of members = spec.replicas of the StatefulSet
"""

import json
import logging
import os
import ssl
import time
import urllib.request

from pymongo import MongoClient
from pymongo.errors import OperationFailure, PyMongoError

log = logging.getLogger("rs-controller")

RS_NAME = os.environ.get("RS_NAME", "rs0")
MODE = os.environ.get("MODE", "static")
INTERVAL = float(os.environ.get("INTERVAL_SECONDS", "5"))
# e.g. "mongo-{i}:27017" or "gamevault-{i}.gamevault-db.{ns}.svc.cluster.local:27017"
HOST_TEMPLATE = os.environ.get("HOST_TEMPLATE", "mongo-{i}:27017")
TAG_TEMPLATE = os.environ.get("TAG_TEMPLATE", "mongo-{i}")
NAMESPACE = os.environ.get("NAMESPACE", "default")
STATEFULSET = os.environ.get("STATEFULSET", "gamevault")
# When a big scale-down removes the majority of voters at once the set cannot
# elect a primary, so it cannot reconfigure itself. After this many seconds
# without a primary, and only if every missing voter is one that was scaled
# away, the controller force-reconfigures the survivors.
FORCE_AFTER = float(os.environ.get("FORCE_RECONFIG_AFTER_SECONDS", "30"))

MAX_VOTERS = 7  # MongoDB hard limit on voting members

_no_primary_since = None


# --------------------------------------------------------------------------
# desired state
# --------------------------------------------------------------------------

def desired_count() -> int:
    if MODE == "kubernetes":
        return statefulset_replicas()
    return int(os.environ["MEMBERS"])


def statefulset_replicas() -> int:
    """GET the StatefulSet from the API server using the pod's service account."""
    sa = "/var/run/secrets/kubernetes.io/serviceaccount"
    with open(f"{sa}/token") as f:
        token = f.read().strip()
    url = (f"https://kubernetes.default.svc/apis/apps/v1/namespaces/"
           f"{NAMESPACE}/statefulsets/{STATEFULSET}")
    req = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"})
    ctx = ssl.create_default_context(cafile=f"{sa}/ca.crt")
    with urllib.request.urlopen(req, context=ctx, timeout=5) as resp:
        return int(json.load(resp)["spec"]["replicas"])


def desired_members() -> list[tuple[str, str]]:
    """[(host, tag), ...] ordered by ordinal."""
    return [(HOST_TEMPLATE.format(i=i, ns=NAMESPACE), TAG_TEMPLATE.format(i=i, ns=NAMESPACE))
            for i in range(desired_count())]


# --------------------------------------------------------------------------
# mongo helpers
# --------------------------------------------------------------------------

def client(host: str) -> MongoClient:
    return MongoClient(host, directConnection=True,
                       serverSelectionTimeoutMS=2000, connectTimeoutMS=2000)


def hello(host: str) -> dict | None:
    try:
        with client(host) as c:
            return c.admin.command("hello")
    except PyMongoError:
        return None


def get_config(host: str) -> dict:
    with client(host) as c:
        cfg = c.admin.command("replSetGetConfig")["config"]
    cfg.pop("term", None)  # set by the server, must not be sent back
    return cfg


def reconfig(host: str, cfg: dict, force: bool = False) -> None:
    cfg["version"] += 1
    with client(host) as c:
        c.admin.command({"replSetReconfig": cfg, "force": force, "maxTimeMS": 30000})


def member_doc(_id: int, host: str, tag: str, voting: bool) -> dict:
    return {"_id": _id, "host": host, "tags": {"member": tag},
            "votes": 1 if voting else 0, "priority": 1 if voting else 0}


# --------------------------------------------------------------------------
# reconcile
# --------------------------------------------------------------------------

def reconcile() -> None:
    global _no_primary_since

    desired = desired_members()
    desired_hosts = [h for h, _ in desired]
    tag_of = dict(desired)
    hellos = {h: hello(h) for h in desired_hosts}
    up = {h: r for h, r in hellos.items() if r is not None}

    # 1. bootstrap -----------------------------------------------------------
    if not any("setName" in r for r in up.values()):
        if len(up) < len(desired):
            log.info("waiting for all %d members before initiating (%d up)",
                     len(desired), len(up))
            return
        members = [member_doc(i, h, tag_of[h], i < MAX_VOTERS)
                   for i, h in enumerate(desired_hosts)]
        log.info("initiating replica set %s with %d members", RS_NAME, len(members))
        with client(desired_hosts[0]) as c:
            c.admin.command("replSetInitiate", {"_id": RS_NAME, "members": members})
        return

    # 2. locate the primary ------------------------------------------------
    primary = next((r["primary"] for r in up.values() if r.get("primary")), None)
    if primary is None:
        handle_no_primary(up, desired_hosts)
        return
    _no_primary_since = None

    cfg = get_config(primary)
    members = cfg["members"]
    in_cfg = {m["host"] for m in members}

    # 3a. remove a member whose pair is gone -------------------------------
    for m in members:
        if m["host"] not in tag_of:
            if m["host"] == primary:
                log.info("primary %s is being removed, stepping it down", primary)
                try:
                    with client(primary) as c:
                        c.admin.command("replSetStepDown", 60)
                except PyMongoError:
                    pass  # the connection drops when it steps down
                return
            log.info("removing member %s", m["host"])
            cfg["members"] = [x for x in members if x is not m]
            reconfig(primary, cfg)
            return

    voters = sum(1 for m in members if m.get("votes", 1) > 0)

    # 3b. add a new pair's mongod ------------------------------------------
    for h in desired_hosts:
        if h not in in_cfg and h in up:
            voting = voters < MAX_VOTERS
            new_id = max(m["_id"] for m in members) + 1
            log.info("adding member %s (%s)", h, "voting" if voting else "non-voting")
            members.append(member_doc(new_id, h, tag_of[h], voting))
            reconfig(primary, cfg)
            return

    # 3c. promote a non-voter if there is room ----------------------------
    if voters < MAX_VOTERS:
        for m in members:
            if m.get("votes", 1) == 0:
                log.info("promoting %s to voting member", m["host"])
                m["votes"], m["priority"] = 1, 1
                reconfig(primary, cfg)
                return

    # 3d. fix tags ---------------------------------------------------------
    changed = False
    for m in members:
        want = {"member": tag_of[m["host"]]}
        if m.get("tags") != want:
            m["tags"] = want
            changed = True
    if changed:
        log.info("updating member tags")
        reconfig(primary, cfg)


def handle_no_primary(up: dict, desired_hosts: list[str]) -> None:
    """No primary: usually an election in progress; possibly a lost majority."""
    global _no_primary_since
    now = time.monotonic()
    if _no_primary_since is None:
        _no_primary_since = now
    if now - _no_primary_since < FORCE_AFTER:
        log.info("no primary yet (election in progress?)")
        return

    survivor = next((h for h in desired_hosts if h in up), None)
    if survivor is None:
        log.warning("no member reachable")
        return

    cfg = get_config(survivor)
    missing = [m for m in cfg["members"]
               if m.get("votes", 1) > 0 and m["host"] not in up]
    if any(m["host"] in desired_hosts for m in missing):
        log.warning("no primary and a *desired* voter is down; not forcing")
        return

    log.warning("majority lost after scale-down; force-reconfiguring onto %s",
                ", ".join(h for h in desired_hosts if h in up))
    cfg["members"] = [m for m in cfg["members"] if m["host"] in desired_hosts]
    reconfig(survivor, cfg, force=True)
    _no_primary_since = None


def main() -> None:
    logging.basicConfig(level=logging.INFO,
                        format="%(asctime)s %(levelname)s %(message)s")
    log.info("starting (mode=%s, rs=%s)", MODE, RS_NAME)
    while True:
        try:
            reconcile()
        except OperationFailure as e:
            # e.g. a previous reconfig not yet committed: retry next round
            log.warning("mongo refused: %s", e.details.get("errmsg", e))
        except Exception as e:  # keep the worker alive no matter what
            log.warning("reconcile failed: %s", e)
        time.sleep(INTERVAL)


if __name__ == "__main__":
    main()
