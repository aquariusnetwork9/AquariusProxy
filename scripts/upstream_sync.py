"""Replay upstream ZenithProxy commits with AquariusProxy's renames applied, ready to merge.

usage: python scripts/upstream_sync.py <repo> <upstream_base> <upstream_target> <fork_copy_of_base> <branch>

Every upstream commit in base..target is rewritten (same author, date and message) on top of a
renamed copy of <upstream_base>, whose parent is <fork_copy_of_base> (the AquariusProxy commit with
the same tree). <branch> is pointed at the result. Merge it with:
    git merge <branch>
The next sync can pass the previous target as <upstream_base> and the previous branch tip as
<fork_copy_of_base> (it is then used as-is, without a second renamed base commit).
"""
import os
import re
import subprocess
import sys
import tempfile

repo, base, target, fork_copy, branch = sys.argv[1:6]


def git(*args, data=None, env=None):
    p = subprocess.run(["git", "-C", repo, *args], input=data, capture_output=True, env=env)
    if p.returncode:
        raise SystemExit(f"git {' '.join(args)}: {p.stderr.decode(errors='replace')}")
    return p.stdout


# Zenith-named classes/files that AquariusProxy renamed. Other identifiers (zenithCookies,
# zenithToServer, ZENITH_* env vars ...) were deliberately kept, so they are left alone.
NAMES = [
    "ZenithServerInfoBuilder", "ZenithProxyPlugin", "ZenithComponentLoggerProvider", "ZenithScheduledExecutor",
    "ZenithClientChannelInitializer", "ZenithServerChannelInitializer", "ZenithViaCommandSender",
    "ZenithViaConfig", "ZenithViaInitializer", "ZenithViaInjector", "ZenithViaLoader", "ZenithViaPlatform",
]
NAME_RE = re.compile(("\\b(" + "|".join(NAMES) + ")").encode())
UPSTREAM_URL = re.compile(rb"(rfresh2/ZenithProxy[^\s\"')<>]*)")


def rename_text(data):
    if b"\0" in data[:8000]:
        return data
    data = data.replace(b"com.zenith", b"com.aquarius").replace(b"com/zenith", b"com/aquarius")
    data = NAME_RE.sub(lambda m: m.group(1).replace(b"Zenith", b"Aquarius"), data)
    data = data.replace(b"update_zenith.py", b"update_aquarius.py")
    # build metadata embedded in the jar: AquariusProxy's build writes aquarius_commit/release/mc_version.txt
    data = re.sub(rb"\bzenith_(commit|release|mc_version)\.txt", rb"aquarius_\1.txt", data)
    # lowercase "zenithproxy" stays: AquariusProxy keeps zenithproxy.plugin.json so ZenithProxy plugins load
    # "ZenithProxy" -> "AquariusProxy", except inside upstream's own repository URLs
    parts = UPSTREAM_URL.split(data)
    parts[0::2] = [p.replace(b"ZenithProxy", b"AquariusProxy") for p in parts[0::2]]
    return b"".join(parts)


def rename_path(path):
    path = path.replace("com/zenith/", "com/aquarius/").replace("com.zenith/zenithproxy", "com.aquarius/aquariusproxy")
    d, _, f = path.rpartition("/")
    for n in NAMES:
        if f.startswith(n):
            f = n.replace("Zenith", "Aquarius") + f[len(n):]
    if f.startswith("ZenithProxy") and f.endswith(".java"):
        f = "Aquarius" + f[len("Zenith"):]
    if f == "update_zenith.py":
        f = "update_aquarius.py"
    return (d + "/" if d else "") + f


blob_cache = {}


class Blobs:
    """One long-running cat-file process; renamed blobs are written once and cached."""

    def __init__(self):
        self.p = subprocess.Popen(["git", "-C", repo, "cat-file", "--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE)

    def renamed(self, sha):
        if sha not in blob_cache:
            self.p.stdin.write(sha.encode() + b"\n")
            self.p.stdin.flush()
            size = int(self.p.stdout.readline().split()[2])
            data = self.p.stdout.read(size + 1)[:-1]
            new = rename_text(data)
            blob_cache[sha] = sha if new == data else git("hash-object", "-w", "--stdin", data=new).decode().strip()
        return blob_cache[sha]


blobs = Blobs()
tmp = tempfile.mkdtemp()


def renamed_tree(commit, n):
    env = dict(os.environ, GIT_INDEX_FILE=os.path.join(tmp, f"index{n}"))
    lines = []
    for rec in git("ls-tree", "-r", "-z", "--full-tree", commit).split(b"\0"):
        if not rec:
            continue
        meta, path = rec.split(b"\t", 1)
        mode, kind, sha = meta.decode().split()
        if kind == "blob" and mode != "120000":
            sha = blobs.renamed(sha)
        lines.append(f"{mode} {sha}\t".encode() + rename_path(path.decode()).encode())
    git("update-index", "-z", "--index-info", data=b"\0".join(lines) + b"\0", env=env)
    tree = git("write-tree", env=env).decode().strip()
    os.remove(env["GIT_INDEX_FILE"])
    return tree


def commit_like(src, tree, parent, message=None):
    fields = git("log", "-1", "--format=%an%x00%ae%x00%aD%x00%cn%x00%ce%x00%cD%x00%B", src).split(b"\0", 6)
    an, ae, ad, cn, ce, cd = (f.decode() for f in fields[:6])
    env = dict(os.environ, GIT_AUTHOR_NAME=an, GIT_AUTHOR_EMAIL=ae, GIT_AUTHOR_DATE=ad,
               GIT_COMMITTER_NAME=cn, GIT_COMMITTER_EMAIL=ce, GIT_COMMITTER_DATE=cd)
    if message is None:
        full = git("rev-parse", src).decode().strip()
        body = fields[6].rstrip(b"\n")
        # no #123 / @name links: a bare one points at the fork's own PRs, a rfresh2/ZenithProxy#123 one posts a
        # "referenced" notice on upstream's PR when pushed, and @name notifies people
        body = re.sub(rb"(?<![\w/])#(\d+)", rb"ZenithProxy PR \1", body)
        body = re.sub(rb"(?<![\w.`])@([A-Za-z0-9][\w/-]*)", rb"`@\1`", body)
        message = body + f"\n\nUpstream: rfresh2/ZenithProxy@{full}\n".encode()
    return git("commit-tree", tree, "-p", parent, data=message, env=env).decode().strip()


if git("rev-parse", fork_copy + "^{tree}") == git("rev-parse", base + "^{tree}"):
    parent = commit_like(base, renamed_tree(base, 0), fork_copy,
                         f"Upstream sync base: {base} with AquariusProxy's renames applied\n".encode())
    print("renamed base", parent)
else:
    parent = fork_copy
commits = git("rev-list", "--reverse", "--topo-order", f"{base}..{target}").decode().split()
for i, c in enumerate(commits, 1):
    parent = commit_like(c, renamed_tree(c, i), parent)
    if i % 50 == 0 or i == len(commits):
        print(f"{i}/{len(commits)}", flush=True)
git("branch", "-f", branch, parent)
print(branch, "->", parent)
