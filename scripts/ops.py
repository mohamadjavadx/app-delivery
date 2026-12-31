"""Operator tools. Resolve the exact Compose model instead of sourcing .env."""
import datetime
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import sqlite3
import subprocess
import sys
import tarfile
import tempfile
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent.parent
PARTS = ("database", "files", "temp")
COMPOSE = ["docker", "compose", "-f", "compose.yaml"]


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def run(args, error, *, optional=False, **kw):
    result = subprocess.run(args, cwd=ROOT, stderr=subprocess.PIPE,
                            stdout=kw.pop("stdout", subprocess.PIPE), **kw)
    if result.returncode and optional:
        return None
    require(result.returncode == 0, error)
    return (result.stdout or b"").decode().strip()


def validate(cfg):
    env = cfg["environment"]
    url = env["PUBLIC_URL"]
    parsed = urlsplit(url)
    host = parsed.hostname or ""
    local = host in ("localhost", "127.0.0.1", "::1")
    require((parsed.scheme == "https" or (parsed.scheme == "http" and local))
            and parsed.username is None and "?" not in url and "#" not in url
            and (host == "::1" or re.fullmatch(r"[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?", host))
            and ".." not in host and not parsed.netloc.endswith(":")
            and parsed.port != 0 and len(parsed.path.rstrip("/")) <= 512
            and re.fullmatch(r"(/[A-Za-z0-9_~-][A-Za-z0-9._~-]*)*/?", parsed.path)
            and url == parsed.geturl() and not re.search(r"\s", url),
            "Set PUBLIC_URL to https://host or https://host/path (HTTP only on localhost).")
    ceiling = env["FILE_CEILING_MB"]
    require(ceiling.isdecimal() and 2 <= int(ceiling) <= 100000,
            "FILE_CEILING_MB must be 2–100000 in decimal MB.")
    heap = re.fullmatch(r"-Xms([1-9]\d*)([mMgG]) -Xmx([1-9]\d*)([mMgG])", env["JAVA_TOOL_OPTIONS"])
    require(heap, "Use JAVA_TOOL_OPTIONS=-Xms64m -Xmx512m (positive heap sizes in m or g).")
    sizes = [int(heap[i]) * (1024 if heap[i+1].lower() == "g" else 1) for i in (1,3)]
    require(0 < sizes[0] <= sizes[1], "Initial heap must not exceed maximum heap.")
    log = cfg["logging"]["options"]
    require(re.fullmatch(r"[1-9]\d*[kmg]", str(log["max-size"])) and
            re.fullmatch(r"[1-9]\d*", str(log["max-file"])),
            "Use LOG_MAX_SIZE=10m and a positive LOG_MAX_FILES count.")
    port = cfg["ports"][0]
    require(port["host_ip"] == "127.0.0.1" and port["target"] == 8080
            and len(cfg["ports"]) == 1 and 1 <= int(port["published"]) <= 65535,
            "Set HOST_PORT to one available port from 1 to 65535.")
    image = cfg["image"]
    require(re.fullmatch(r"[a-z0-9][a-z0-9._:/-]*:[A-Za-z0-9_][A-Za-z0-9._-]{0,127}(@sha256:[0-9a-f]{64})?", image)
            and image.split("@")[0].rsplit(":",1)[1] != "latest",
            "Set APP_IMAGE to a registry repository and APP_VERSION to a pinned version, never latest.")


class Deployment:
    def __init__(self):
        require(shutil.which("docker"), "Install Docker Engine and the Compose v2 plugin.")
        run(["docker", "info"], "Docker daemon unavailable. Check service status and operator permissions.")
        run(COMPOSE + ["version"], "Install the Docker Compose v2 plugin.")
        print("PASS Docker and Compose available")
        model = json.loads(run(COMPOSE + ["config", "--format", "json"],
            "Invalid Compose settings. Check .env, PUBLIC_URL, HOST_PORT, APP_VERSION and DATA_PATH. Run docker compose config --quiet."))
        cfg = self.cfg = model["services"]["delivery"]
        validate(cfg)
        print("PASS Compose, URL, JVM, port, logging and ceiling validated")
        self.image = cfg["image"]
        mount = cfg["volumes"][0]
        self.kind = mount["type"]
        self.source = mount["source"]
        require(mount["target"] == "/data" and "," not in self.source, "Use a dedicated path without commas.")
        if self.kind == "volume":
            self.source = model["volumes"][self.source]["name"]
        else:
            d = Path(self.source)
            require(d.is_dir() and not d.is_symlink() and d.resolve() not in [ROOT, *ROOT.parents]
                    and not d.resolve().is_relative_to(ROOT / "backups"),
                    "Create a dedicated DATA_PATH directory outside backups, owned by UID:GID 10001:10001.")
        self.cid = run(COMPOSE + ["ps", "-a", "-q", "delivery"], "Cannot inspect existing deployment.")
        self.running = False
        self.running_port = None
        self.helper = self.image
        if self.cid:
            info = json.loads(run(["docker","inspect",self.cid], "Cannot inspect current container."))[0]
            require(info["State"]["Status"] in ("created","running","exited") and not info["State"]["Paused"],
                    "Wait for stable container state before continuing.")
            self.running = info["State"]["Running"]
            self.helper = info["Image"]
            live = next(m for m in info["Mounts"] if m["Destination"] == "/data")
            actual = live.get("Name") if self.kind == "volume" else live.get("Source")
            require(actual == self.source and live["Type"] == self.kind,
                    "DATA_PATH differs from existing /data. Revert .env or migrate via a new project and restore.")
            ports = info["NetworkSettings"].get("Ports") or {}
            if self.running and ports.get("8080/tcp"):
                self.running_port = int(ports["8080/tcp"][0]["HostPort"])
        print("PASS Storage target", self.kind, self.source)

    def exists(self):
        return self.kind == "bind" or run(["docker","volume","inspect",self.source],"",optional=True) is not None

    def helper_args(self, script, write=False):
        require(self.exists(), "Volume does not exist. Confirm the Compose project and DATA_PATH.")
        mount = f"type={self.kind},src={self.source},dst=/data"
        if self.kind == "volume":
            mount += ",volume-nocopy"
        if not write:
            mount += ",readonly"
        # Read-only helpers must not consume confirmation from the operator's stdin.
        return ["docker","run","--rm",*(["-i"] if write else []),"--network","none","--user","10001:10001",
                "--mount",mount,"--entrypoint","/bin/bash",self.helper,"-euc","cd /data\n"+script]

    def inspect(self):
        # A read-only mount is intentional. Check permission bits for the runtime UID
        # separately since test -w also checks mount flags.
        result = run(self.helper_args(r'''
shopt -s nullglob dotglob
items=(*)
test ! -e .restore-in-progress
mode() {
  local uid gid perm bits
  read -r uid gid perm < <(stat -c '%u %g %a' "$1")
  bits=$((8#$perm))
  if [[ $uid == 10001 ]]; then bits=$((bits >> 6))
  elif [[ $gid == 10001 ]]; then bits=$((bits >> 3)); fi
  (( (bits & 2) != 0 ))
}
mode .
if (( ${#items[@]} )); then
  for dir in database files temp; do
    test -d "$dir" && test ! -L "$dir" && test -x "$dir" && test -r "$dir" || exit 1
    mode "$dir"
  done
  test -s database/delivery.db
  test -r database/delivery.db
  mode database/delivery.db
  test "$(stat -c %s database/totp.key)" = 32
  test -r database/totp.key
  echo existing
else
  echo empty
fi
df -Pk . | awk 'END {print $4}'
'''), "Cannot access data as UID 10001. Inspect permissions, database, key, files, temp and any interrupted restore.")
        state, kb = result.split()
        free = int(kb)*1024
        print("PASS Storage inspection (read-only),",state,free//1000000,"MB free")
        if free < max(1000000000,2*int(self.cfg["environment"]["FILE_CEILING_MB"])*1000000):
            print("WARNING Low disk space. Expand storage before new uploads.")
        return state,free

    def check(self):
        port = int(self.cfg["ports"][0]["published"])
        if port != self.running_port:
            with socket.socket() as sock:
                try:
                    sock.bind(("127.0.0.1",port))
                except OSError:
                    raise RuntimeError("HOST_PORT unavailable. Choose a free loopback port.")
        print("PASS Loopback port",port,"already in use by delivery" if port == self.running_port else "available")
        local = run(["docker","image","inspect",self.image],"",optional=True)
        if not local:
            run(["docker","manifest","inspect",self.image],
                "Image not available. Check registry login, APP_IMAGE and APP_VERSION or load the image locally.")
            print("PASS Registry manifest available. Run docker compose pull for local checks.")
        else:
            print("PASS Image available locally")
        if not self.exists():
            print("WARNING No named volume. Check project name. For a new installation run ./scripts/init.sh.")
            if shutil.disk_usage(ROOT).free < 1000000000:
                print("WARNING Less than 1 GB available on the project filesystem.")
        elif local or self.cid:
            if self.inspect()[0] == "empty":
                print("WARNING Empty mount. Verify DATA_PATH before running ./scripts/init.sh.")
        else:
            print("WARNING Pull the image then rerun check.sh to verify storage as UID 10001.")

    def stop(self):
        if self.running:
            run(COMPOSE+["stop","delivery"],"Could not stop delivery. Check docker compose ps.")
        if self.cid:
            require(run(["docker","inspect","--format","{{.State.Running}}",self.cid],
                        "Cannot confirm stop.") == "false","The application must be stopped.")

    def restart(self):
        if self.running:
            run(COMPOSE+["start","delivery"],"Restart failed. Run docker compose start delivery and inspect logs.")
            print("PASS Previous running state restored. Check docker compose ps for readiness.")


def digest(stream):
    stream.seek(0)
    h = hashlib.sha256()
    for block in iter(lambda: stream.read(1048576), b""):
        h.update(block)
    return h.hexdigest()


def verify(stream):
    """Never extract arbitrary tar members on the host. Check SQLite on a private copy."""
    stream.seek(0)
    sizes = {}
    with tempfile.TemporaryDirectory() as scratch:
        with tarfile.open(fileobj=stream,mode="r:gz") as archive:
            for entry in archive:
                name = entry.name
                parts = name.split("/")
                require(name not in sizes and len(parts) <= 2 and parts[0] in PARTS and
                        all(re.fullmatch(r"[a-zA-Z0-9_.-]+",p) and p not in (".","..") for p in parts) and
                        ((entry.isdir() and len(parts)==1) or (entry.isfile() and len(parts)==2)) and
                        not entry.mode & 0o7000,
                        "Unsafe or unexpected archive member. Use an original App Delivery backup.")
                sizes[name] = entry.size
                if parts[0] == "database" and len(parts) == 2 and parts[1].startswith("delivery.db"):
                    with archive.extractfile(entry) as src, (Path(scratch)/parts[1]).open("xb") as out:
                        shutil.copyfileobj(src,out)
        require(all(part in sizes for part in PARTS) and sizes.get("database/totp.key")==32
                and sizes.get("database/delivery.db",0)>0, "Missing key, database or data directories.")
        db = sqlite3.connect(str(Path(scratch)/"delivery.db"))
        try:
            require(db.execute("PRAGMA integrity_check").fetchall()==[("ok",)],"SQLite integrity check failed.")
            require(db.execute("PRAGMA user_version").fetchone()==(1,), "Use the matching deployment tools for this database schema.")
            for key, size in db.execute("SELECT storage,bytes FROM builds"):
                require(sizes.get("files/"+key)==size,"Published file missing or truncated.")
        finally:
            db.close()
    stream.seek(0)
    return sum(sizes.values())


def backup(dep):
    folder = ROOT/"backups"
    require(not folder.is_symlink(),"Refusing a symlinked backup directory.")
    folder.mkdir(mode=0o700,exist_ok=True)
    require(not folder.stat().st_mode & 0o077, "Run chmod 700 backups before continuing.")
    require(dep.kind != "bind" or not folder.resolve().is_relative_to(Path(dep.source).resolve()),
            "Choose a DATA_PATH outside the backups directory.")
    require(dep.inspect()[0]=="existing","Nothing to back up. Confirm the correct data mount.")
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    target = folder/f"app-delivery-{stamp}.tar.gz"
    partial = target.with_suffix(".partial")
    try:
        with partial.open("xb") as out:
            run(dep.helper_args("tar -czf - database files temp"),
                "Backup failed. Check disk space and permissions for UID 10001.",stdout=out)
            os.fsync(out.fileno())
        with partial.open("rb") as src:
            verify(src)
            checksum = digest(src)
        with Path(str(target)+".sha256").open("x") as sidecar:
            sidecar.write(checksum+"  "+target.name+"\n")
        partial.rename(target)
        print("PASS Verified backup",target)
    finally:
        partial.unlink(missing_ok=True)


# Keep the old tree intact until extraction and validation succeed. A failed
# swap leaves a marker that prevents accidental bootstrap or partial startup.
RESTORE = r'''
umask 077
mkdir .restore-in-progress
stage=.restore-in-progress
mkdir "$stage/new" "$stage/old"
tar --extract --gzip --file=- --directory="$stage/new" --no-same-owner --same-permissions
for item in database files temp; do
  test -d "$stage/new/$item"
  test -w "$stage/new/$item"
done
test -s "$stage/new/database/delivery.db"
test -s "$stage/new/database/totp.key"
for item in database files temp; do
  if [[ -d $item ]]; then mv "$item" "$stage/old/"; fi
  mv "$stage/new/$item" .
done
rm -rf -- "$stage"
'''


def restore(dep,path):
    require(path.is_file() and not path.is_symlink(),"Supply the path to a trusted .tar.gz backup.")
    sidecar = Path(str(path)+".sha256")
    require(sidecar.is_file(),"Missing .sha256 file. Transfer the archive and checksum together.")
    with path.open("rb",buffering=0) as src:
        require(digest(src) == sidecar.read_text()[:64],"Backup checksum mismatch. No changes made.")
        size = verify(src)
        print("PASS Archive checksum, SQL integrity and published file sizes")
        if not dep.exists():
            require(not dep.cid,"Missing volume for existing container. Investigate before restoring.")
            run(COMPOSE+["create","delivery"],"Cannot prepare empty volume. Check the image and permissions.")
        state,free = dep.inspect()
        require(free > size + 16777216,"Not enough disk space for staged restore.")
        if state == "existing":
            require(input("Existing data will be replaced. Type RESTORE to continue: ")=="RESTORE","Restore cancelled.")
        resume = True
        try:
            dep.stop()
            require(dep.inspect()[0]==state,"Storage changed during preflight. Retry.")
            if state=="existing":
                backup(dep)
            resume = False
            run(dep.helper_args(RESTORE,write=True),
                "Restore stopped. Leave delivery stopped. Inspect .restore-in-progress and the safety backup.", stdin=src)
            resume = True
            print("PASS Restored. Verify readiness, TOTP and a download.")
        finally:
            if resume:
                dep.restart()


def main():
    os.umask(0o077)
    signal.signal(signal.SIGTERM,lambda *_: sys.exit(1))
    command = sys.argv[1]
    require(len(sys.argv) == (3 if command=="restore" else 2),"Expected only the backup path for restore, no arguments otherwise.")
    require(sys.version_info >= (3,9),"Install Python 3.9 or newer.")
    # Serialize operator actions without writing a lock file or touching live data.
    lock = os.open(ROOT,os.O_RDONLY)
    fcntl.flock(lock,fcntl.LOCK_EX | fcntl.LOCK_NB)
    dep = Deployment()
    if command == "check":
        dep.check()
    elif command == "init":
        require(not dep.running,"Stop delivery before first initialization.")
        run(COMPOSE+["run","--rm","-T","--no-deps","delivery","init"],
            "Initialization refused. Confirm the target is empty and writable as UID 10001 and the image is available.")
        print("PASS Storage initialized. Restrict access until first TOTP enrollment.")
    elif command == "backup":
        require(dep.exists(),"No volume found. Check project name and DATA_PATH.")
        try:
            dep.stop()
            backup(dep)
        finally:
            dep.restart()
    elif command == "restore":
        restore(dep,Path(sys.argv[2]).resolve())
    else:
        raise RuntimeError("Unknown operation.")


if __name__=="__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError, sqlite3.Error, EOFError, tarfile.TarError,
            KeyError, IndexError, StopIteration) as exc:
        sys.exit("ERROR " + (str(exc) if isinstance(exc, RuntimeError) else
            f"{type(exc).__name__}. Check .env, available disk space, archive and permissions."))
