#!/usr/bin/env python3
"""상품 Q&A 로컬 모델 평가 (product.api#180). 표준 라이브러리만 쓴다. 사용법은 README.md."""
import argparse
import csv
import datetime
import hashlib
import json
import math
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
TOP_K = 5
FIND, NONE = "find", "none"
EXPECTED = {FIND: 30, NONE: 10}
MAX_QUESTION = 200
HIT_PASS, P95_PASS = 0.80, 15.0
TOTAL_MINUTES = 180
PG_IMAGE = "docker.io/pgvector/pgvector:pg15"  # 운영 catalogdb 와 같은 메이저 버전
SYSTEM_PROMPT = """당신은 쇼핑몰 상품 안내 도우미입니다. 아래 제공된 상품 목록 정보만 근거로 답변하세요.
목록에 없는 상품을 지어내지 말고, 적합한 상품이 없으면 없다고 답하세요. 한국어로,
2~3문장 이내로 간결하게 답변하세요."""


class EvalError(Exception):
    pass


# ---------- 입력 ----------

def load_catalog(path=HERE / "catalog.jsonl"):
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def load_questions(path=HERE / "questions.tsv"):
    with path.open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    out = []
    for r in rows:
        if not any((v or "").strip() for v in r.values() if isinstance(v, str)):
            continue
        raw = (r.get("answer_ids") or "").replace(" ", "")
        try:
            ids = [int(x) for x in raw.split(",") if x]
        except ValueError:
            raise EvalError(f"{r.get('id')}: answer_ids 는 쉼표로 나눈 상품 번호여야 한다: {raw}") from None
        out.append({"id": (r.get("id") or "").strip(), "type": (r.get("type") or "").strip(),
                    "question": (r.get("question") or "").strip(), "answers": ids})
    return out


def question_problems(questions, catalog, expected=None):
    expected = EXPECTED if expected is None else expected
    known, bad, seen_id, seen_q = {p["id"] for p in catalog}, [], set(), set()
    for q in questions:
        name = q["id"] or "(번호 없음)"
        if not q["id"] or q["id"] in seen_id:
            bad.append(f"{name}: 번호가 비었거나 겹친다")
        if not q["question"] or q["question"] in seen_q:
            bad.append(f"{name}: 질문이 비었거나 겹친다")
        if len(q["question"]) > MAX_QUESTION:
            bad.append(f"{name}: 질문이 {MAX_QUESTION}자를 넘는다")
        if q["type"] not in (FIND, NONE):
            bad.append(f"{name}: type 은 find 또는 none 이다")
        if q["type"] == FIND and not q["answers"]:
            bad.append(f"{name}: find 질문에 정답이 없다")
        if q["type"] == NONE and q["answers"]:
            bad.append(f"{name}: none 질문에는 정답을 적지 않는다")
        if set(q["answers"]) - known:
            bad.append(f"{name}: 없는 상품 번호 {sorted(set(q['answers']) - known)}")
        seen_id.add(q["id"])
        seen_q.add(q["question"])
    for kind, want in expected.items():
        have = sum(q["type"] == kind for q in questions)
        if have != want:
            bad.append(f"{kind} 질문이 {have}개다 (필요 {want}개)")
    return bad


def git(*args):
    return subprocess.run(["git", "-C", str(HERE), *args], capture_output=True, text=True)


def frozen_inputs():
    """질문과 상품 목록이 커밋돼 있어야 측정한다. 결과를 본 뒤 정답을 바꾸는 일을 막는다."""
    names = ["questions.tsv", "catalog.jsonl"]
    if git("ls-files", "--error-unmatch", *names).returncode:
        raise EvalError("questions.tsv 와 catalog.jsonl 을 먼저 커밋해야 한다")
    if git("status", "--porcelain", "--", *names).stdout.strip():
        raise EvalError("questions.tsv 또는 catalog.jsonl 에 커밋하지 않은 변경이 있다")
    return git("log", "-1", "--format=%H", "--", "questions.tsv").stdout.strip()


def input_hash():
    h = hashlib.sha256()
    for n in ("questions.tsv", "catalog.jsonl"):
        h.update((HERE / n).read_bytes())
    return h.hexdigest()


# ---------- 계산 ----------

def document_text(p):
    return f"{p['name']}\n{p['category']}\n{p['description']}"


def cosine(a, b):
    dot = sum(x * y for x, y in zip(a, b))
    norm = math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b))
    return dot / norm if norm else 0.0


def percentile(values, p):
    """최근접 순위 방식. 40건의 p95 는 38번째로 작은 값이다."""
    if not values:
        return None
    s = sorted(values)
    return s[max(0, math.ceil(p / 100 * len(s)) - 1)]


def score(questions, ranked):
    """ranked: 질문 id -> 상위 상품 id 목록. find 질문만 채점한다."""
    rows = [(set(q["answers"]), ranked[q["id"]][:TOP_K]) for q in questions if q["type"] == FIND]
    if not rows:
        return {"hit": 0.0, "recall": 0.0, "mrr": 0.0}
    n = len(rows)
    return {
        "hit": sum(bool(a & set(r)) for a, r in rows) / n,
        "recall": sum(len(a & set(r)) / min(len(a), TOP_K) for a, r in rows) / n,
        "mrr": sum(next((1 / i for i, x in enumerate(r, 1) if x in a), 0.0) for a, r in rows) / n,
    }


def balanced_accuracy(samples, threshold):
    """samples: (find 여부, 1위 유사도). find 는 통과, none 은 거절이 맞다."""
    pos = [s for f, s in samples if f]
    neg = [s for f, s in samples if not f]
    return (sum(s >= threshold for s in pos) / len(pos) + sum(s < threshold for s in neg) / len(neg)) / 2


def best_threshold(samples):
    s = sorted({v for _, v in samples})
    cuts = [s[0]] + [(a + b) / 2 for a, b in zip(s, s[1:])]
    # 동점이면 낮은 값: 맞는 상품을 숨기는 쪽이 더 나쁘다
    return max(cuts, key=lambda c: (balanced_accuracy(samples, c), -c))


def threshold_report(samples):
    t = best_threshold(samples)
    # 하나씩 빼고 정한 하한으로 그 질문을 판정한다. 같은 질문으로 정하고 채점한 수치는 낙관적이다.
    ok = {True: [], False: []}
    for i, (is_find, sim) in enumerate(samples):
        rest = samples[:i] + samples[i + 1:]
        if len({f for f, _ in rest}) < 2:
            return {"threshold": t, "fitted": balanced_accuracy(samples, t), "held_out": None}
        ok[is_find].append((sim >= best_threshold(rest)) == is_find)
    held = sum(sum(v) / len(v) for v in ok.values()) / 2
    return {"threshold": t, "fitted": balanced_accuracy(samples, t), "held_out": held}


def user_prompt(question, products):
    lines = "\n".join(f"- {p['name']} | {p['category']} | {p['price']:,}원 | {p['description']}" for p in products)
    return f"질문: {question}\n\n상품 목록:\n{lines}"


def suspicious(answer, question, shown, catalog):
    """지어낸 답변 후보를 고른다. 최종 판정은 사람이 한다(review-*.tsv)."""
    source = user_prompt(question, shown)
    flags = []
    shown_ids = {p["id"] for p in shown}
    shown_brands = {p["brand"] for p in shown}
    for p in catalog:
        bare = p["name"].removeprefix(p["brand"]).strip()
        if p["id"] not in shown_ids and (p["name"] in answer or (len(bare) >= 5 and bare in answer and bare not in source)):
            flags.append(f"목록에 없는 상품: {p['name']}")
    for b in sorted({p["brand"] for p in catalog} - shown_brands):
        if b in answer and b not in source:
            flags.append(f"목록에 없는 브랜드: {b}")
    nums = lambda s: set(re.findall(r"\d+(?:\.\d+)?", re.sub(r"(?<=\d),(?=\d{3})", "", s)))
    extra = nums(answer) - nums(source)
    if extra:
        flags.append("근거에 없는 숫자: " + ", ".join(sorted(extra)))
    return flags


# ---------- 모델 서버 ----------

def post(url, body, timeout):
    req = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


def embed(base, text, timeout=30):
    return post(base + "/v1/embeddings", {"model": "local", "input": text}, timeout)["data"][0]["embedding"]


def chat(base, question, products, timeout=120):
    r = post(base + "/v1/chat/completions", {
        "model": "local", "temperature": 0, "seed": 42, "max_tokens": 200,
        "chat_template_kwargs": {"enable_thinking": False},
        "messages": [{"role": "system", "content": SYSTEM_PROMPT},
                     {"role": "user", "content": user_prompt(question, products)}]}, timeout)
    c = r["choices"][0]
    m = c["message"]
    text = m.get("content") or ""
    return {"answer": text.strip(), "finish": c.get("finish_reason"),
            "tokens": (r.get("usage") or {}).get("completion_tokens"),
            "thinking": bool(m.get("reasoning_content")) or "<think" in text}


def models_dir():
    return Path(os.environ.get("QA_EVAL_MODELS", HERE / "models"))


def sha256_file(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def fetch(spec):
    dst = models_dir() / spec["file"]
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists():
        if sha256_file(dst) != spec["sha256"]:
            raise EvalError(f"{dst} 의 SHA-256 이 다르다. 직접 확인하고 지운 뒤 다시 받는다")
        print(f"이미 있음: {dst.name}")
        return
    part = dst.with_name(dst.name + ".part")
    url = f"https://huggingface.co/{spec['repo']}/resolve/{spec['revision']}/{spec['file']}"
    print(f"받는 중: {url} ({spec['bytes'] / 1e9:.2f}GB)", flush=True)
    with urllib.request.urlopen(url, timeout=60) as r, part.open("wb") as f:
        while chunk := r.read(1 << 20):
            f.write(chunk)
    if sha256_file(part) != spec["sha256"]:
        part.unlink()
        raise EvalError(f"{spec['file']}: SHA-256 이 달라 버렸다")
    part.rename(dst)


class Server:
    """llama-server 컨테이너. 코어와 메모리를 묶고, 자기가 만든 컨테이너만 지운다."""

    def __init__(self, image, spec, kind, cpus, memory, port):
        self.name, self.base = f"qa-eval-{kind}-{os.getpid()}", f"http://127.0.0.1:{port}"
        self.cmd = ["podman", "run", "-d", "--pull=never", "--name", self.name, f"--cpus={cpus}", "--cpu-shares=128",
                    f"--memory={memory}", f"--memory-swap={memory}", "--cap-drop=all", "--read-only",
                    "-p", f"127.0.0.1:{port}:8080", "-v", f"{models_dir().resolve()}:/models:ro", image,
                    "-m", f"/models/{spec['file']}", "--host", "0.0.0.0", "--port", "8080", "--offline",
                    "-t", str(cpus), "-tb", str(cpus), "-np", "1", "-c", "4096"]
        self.cmd += (["--embeddings", "--pooling", spec["pooling"], "-b", "4096", "-ub", "4096"] if kind == "embed"
                     else ["--reasoning-budget", "0"])

    def __enter__(self):
        r = subprocess.run(self.cmd, capture_output=True, text=True)
        try:
            if r.returncode:
                raise EvalError(f"모델 서버를 못 띄웠다: {r.stderr.strip()[-500:]}")
            start = time.monotonic()
            while time.monotonic() - start < 300:
                try:
                    with urllib.request.urlopen(self.base + "/health", timeout=3) as h:
                        if h.status == 200:
                            self.load_seconds = time.monotonic() - start
                            return self
                except (urllib.error.URLError, OSError):
                    pass
                state = self._podman("inspect", "-f", "{{.State.Running}}", self.name).stdout.strip()
                if state != "true":
                    raise EvalError("모델 서버가 꺼졌다:\n" + self._podman("logs", "--tail", "20", self.name).stderr)
                time.sleep(1)
            raise EvalError("모델 서버가 300초 안에 준비되지 않았다")
        except BaseException:
            self.__exit__()
            raise

    def __exit__(self, *_):
        self._podman("rm", "-f", "-t", "0", self.name)

    @staticmethod
    def _podman(*args):
        return subprocess.run(["podman", *args], capture_output=True, text=True)

    def memory_peak(self):
        """cgroup 최대치. 모델 파일은 해시 확인 때 호스트 캐시에 올라가 여기에 안 잡힐 수 있다."""
        out = self._podman("exec", self.name, "cat", "/sys/fs/cgroup/memory.peak").stdout.strip()
        return int(out) if out.isdigit() else None


# ---------- 키워드 검색 기준 ----------

def like_tokens(q):
    """운영 ProductService.textContains 와 같다: 공백으로 나눈 앞 8개 단어가 이름·브랜드에 모두 있어야 한다."""
    esc = lambda t: t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    return ["%" + esc(t.lower()) + "%" for t in q.split()[:8]]


def keyword_sql(catalog, questions):
    lit = lambda s: "'" + s.replace("'", "''") + "'"
    out = ["\\set QUIET on", "set standard_conforming_strings=on;", "create extension pg_trgm;",
           "create table p(id bigint, name text, brand text, doc text);"]
    out += [f"insert into p values({p['id']},{lit(p['name'])},{lit(p['brand'])},{lit(document_text(p))});" for p in catalog]
    for i, q in enumerate(questions):
        # 운영 목록의 기본 정렬은 최신순(id 내림차순)이다
        cond = " and ".join(f"(lower(name) like {lit(t)} escape '\\' or lower(brand) like {lit(t)} escape '\\')"
                            for t in like_tokens(q["question"]))
        out.append(f"select 'like',{i},coalesce(string_agg(id::text,',' order by id desc),'') "
                   f"from (select id from p where {cond} order by id desc limit {TOP_K}) x;")
        out.append(f"select 'trgm',{i},coalesce(string_agg(id::text,',' order by s desc,id desc),'') from "
                   f"(select id, word_similarity({lit(q['question'])},doc) s "
                   f"from p order by s desc,id desc limit {TOP_K}) x;")
    return "\n".join(out)


def run_keyword(catalog, questions):
    name = f"qa-eval-pg-{os.getpid()}"
    pod = lambda *a, **k: subprocess.run(["podman", *a], capture_output=True, text=True, **k)
    r = pod("run", "-d", "--pull=never", "--name", name, "--cpus=1", "--memory=512m", "--network=none",
            # 한 번 쓰고 버리는 DB 라 메모리에 둔다. HDD 에 두면 초기화의 디스크 동기화에서 몇 분씩 멈춘다
            "--tmpfs=/var/lib/postgresql/data", "-e", "POSTGRES_INITDB_ARGS=--no-sync", "-e", "POSTGRES_HOST_AUTH_METHOD=trust", PG_IMAGE)
    try:
        if r.returncode:
            raise EvalError(f"Postgres 를 못 띄웠다: {r.stderr.strip()[-300:]}")
        for _ in range(60):
            # 초기화용 임시 서버는 TCP 를 열지 않으므로 -h 로 본 서버만 기다린다
            if pod("exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres").returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise EvalError("Postgres 가 30초 안에 준비되지 않았다")
        r = pod("exec", "-i", name, "psql", "-h", "127.0.0.1", "-U", "postgres", "-v", "ON_ERROR_STOP=1", "-At", "-F", "|",
                input=keyword_sql(catalog, questions))
        if r.returncode:
            raise EvalError(f"키워드 검색 실패: {r.stderr.strip()[-500:]}")
    finally:
        pod("rm", "-f", "-t", "0", "-v", name)
    ranked = {"like": {}, "trgm": {}}
    for line in r.stdout.splitlines():
        kind, i, ids = line.split("|")
        ranked[kind][questions[int(i)]["id"]] = [int(x) for x in ids.split(",") if x]
    return ranked


# ---------- 실행 ----------

def save(name, data):
    path = HERE / "results" / f"{name}.json"
    path.parent.mkdir(exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"저장: {path}")


def load_results(prefix):
    return [json.loads(p.read_text(encoding="utf-8")) for p in sorted((HERE / "results").glob(prefix + "-*.json"))]


def used_minutes():
    return sum(r["minutes"] for k in ("embed", "answer") for r in load_results(k))


def meta(commit, started, **extra):
    cpu = next((l.split(":", 1)[1].strip() for l in open("/proc/cpuinfo") if l.startswith("model name")), "?")
    return {"questions_commit": commit, "input_sha256": input_hash(), "cpu": cpu,
            "at": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
            "minutes": round((time.monotonic() - started) / 60, 2), **extra}


def guard_load(limit):
    load = os.getloadavg()[0]
    if load > limit:
        raise EvalError(f"서버가 바쁘다(1분 부하 {load:.1f} > {limit}). 한산할 때 다시 실행한다")


def evaluate_embed(base, spec, catalog, questions, deadline=math.inf):
    embed(base, "준비 확인")  # 첫 호출의 준비 시간은 재지 않는다
    docs = {}
    for p in catalog:
        check_deadline(deadline)
        docs[p["id"]] = embed(base, document_text(p))
    ranked, top, seconds = {}, {}, []
    for q in questions:
        check_deadline(deadline)
        t = time.monotonic()
        v = embed(base, spec["query_prefix"] + q["question"])
        seconds.append(time.monotonic() - t)
        sims = sorted(((cosine(v, d), i) for i, d in docs.items()), key=lambda x: (-x[0], x[1]))[:TOP_K]
        ranked[q["id"]], top[q["id"]] = [i for _, i in sims], sims[0][0]
    samples = [(q["type"] == FIND, top[q["id"]]) for q in questions]
    return {"dimension": len(next(iter(docs.values()))), "score": score(questions, ranked),
            "cutoff": threshold_report(samples), "p50": percentile(seconds, 50), "p95": percentile(seconds, 95),
            "ranked": ranked, "top_similarity": top}


def evaluate_answer(base, catalog, questions, retrieval, deadline=math.inf):
    by_id = {p["id"]: p for p in catalog}
    chat(base, "준비 확인", catalog[:TOP_K])
    rows = []
    for q in questions:
        check_deadline(deadline)
        shown = [by_id[i] for i in retrieval["ranked"][q["id"]]]
        t = time.monotonic()
        try:
            r = chat(base, q["question"], shown)
        except (OSError, KeyError, IndexError, ValueError) as e:
            r = {"answer": "", "finish": "error", "tokens": None, "thinking": False, "error": repr(e)}
        r["seconds"] = round(time.monotonic() - t, 3)
        r.update(id=q["id"], type=q["type"], question=q["question"], shown=[p["id"] for p in shown],
                 above_cutoff=retrieval["top_similarity"][q["id"]] >= retrieval["cutoff"]["threshold"],
                 flags=suspicious(r["answer"], q["question"], shown, catalog))
        rows.append(r)
        print(f"  {q['id']} {r['seconds']:.1f}초 {'⚠ ' + '; '.join(r['flags']) if r['flags'] else ''}", flush=True)
    s = [r["seconds"] for r in rows]
    tok = [r["tokens"] / r["seconds"] for r in rows if r["tokens"]]
    return {"p50": percentile(s, 50), "p95": percentile(s, 95), "tokens_per_second": percentile(tok, 50),
            "errors": sum(r["finish"] == "error" or not r["answer"] for r in rows),
            "truncated": sum(r["finish"] == "length" for r in rows),
            "thinking": sum(r["thinking"] for r in rows), "flagged": sum(bool(r["flags"]) for r in rows), "rows": rows}


def check_deadline(deadline):
    if time.monotonic() > deadline:
        raise EvalError("시간 상한을 넘어 멈췄다. 이 모델의 결과는 저장하지 않았다")


REVIEW_FIELDS = ["id", "question", "shown", "answer", "flags", "invented", "helpful", "comment"]


def write_review(model, result, catalog):
    path = HERE / "results" / f"review-{model}.tsv"
    if path.exists():
        raise EvalError(f"{path.name} 이 이미 있다. 사람이 적은 판정을 지우지 않으려고 멈췄다")
    names = {p["id"]: p["name"] for p in catalog}
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, REVIEW_FIELDS, delimiter="\t")
        w.writeheader()
        for r in result["rows"]:
            w.writerow({"id": r["id"], "question": r["question"], "shown": " / ".join(names[i] for i in r["shown"]),
                        "answer": " ".join(r["answer"].split()), "flags": "; ".join(r["flags"])})


def read_review(model, count):
    """(지어낸 답변 수, 도움이 된 답변 수). 판정이 다 채워지지 않았으면 None."""
    path = HERE / "results" / f"review-{model}.tsv"
    if not path.exists():
        return None
    with path.open(encoding="utf-8-sig", newline="") as f:
        rows = list(csv.DictReader(f, delimiter="\t"))
    val = lambda r, k: (r.get(k) or "").strip().lower()
    if len(rows) != count or any(val(r, k) not in ("y", "n") for r in rows for k in ("invented", "helpful")):
        return None
    return sum(val(r, "invented") == "y" for r in rows), sum(val(r, "helpful") == "y" for r in rows)


def render_report():
    embeds, answers, keyword = load_results("embed"), load_results("answer"), load_results("keyword")
    everything = embeds + answers + keyword
    if not embeds or not keyword:
        raise EvalError("keyword 와 embed 결과가 있어야 한다")
    if {r["input_sha256"] for r in everything} != {input_hash()}:
        raise EvalError("결과마다 질문이나 상품 목록이 다르다. 같은 입력으로 다시 측정한다")
    k = keyword[0]["score"]
    base = max(k["like"]["hit"], k["trgm"]["hit"])
    pct = lambda x: "-" if x is None else f"{x * 100:.0f}%"
    gb = lambda x: "-" if x is None else f"{x / 2**30:.2f}"
    o = ["# 상품 Q&A 로컬 모델 평가 결과", "", f"- CPU: {embeds[0]['cpu']}",
         f"- 질문 확정 커밋: `{embeds[0]['questions_commit'][:12]}`",
         f"- 측정 시간 합계: {used_minutes():.0f}분", "", "## 검색 (상위 5건)", "",
         "| 방식 | 정답 포함률 | 재현율 | MRR | 질문 임베딩 p95 | 메모리(GiB, 모델 파일 별도) | 기준 통과 |", "|---|---|---|---|---|---|---|"]
    for name, label in (("like", "현재 운영 검색(단어 모두 포함)"), ("trgm", "pg_trgm 유사도 순")):
        s = k[name]
        o.append(f"| {label} | {pct(s['hit'])} | {pct(s['recall'])} | {s['mrr']:.2f} | - | - | 비교 기준 |")
    for r in embeds:
        s = r["score"]
        ok = s["hit"] >= HIT_PASS and s["hit"] > base
        o.append(f"| {r['model']} | {pct(s['hit'])} | {pct(s['recall'])} | {s['mrr']:.2f} | {r['p95'] * 1000:.0f}ms | "
                 f"{gb(r['memory_peak'])} | {'통과' if ok else '미달'} |")
    o += ["", "## 유사도 하한", "", "| 모델 | 하한 | 정한 질문에서 | 하나씩 빼고 |", "|---|---|---|---|"]
    o += [f"| {r['model']} | {r['cutoff']['threshold']:.3f} | {pct(r['cutoff']['fitted'])} | {pct(r['cutoff']['held_out'])} |" for r in embeds]
    o += ["", "수치는 find 통과율과 none 거절율의 평균이다. 판단에는 오른쪽 값을 쓴다."]
    if answers:
        o += ["", "## 답변", "", "| 모델 | p50 | p95 | 토큰/초 | 메모리(GiB, 모델 파일 별도) | 실패 | 잘림 | 자동 의심 | 지어냄(사람) | 도움됨(사람) | 기준 통과 |",
              "|---|---|---|---|---|---|---|---|---|---|---|"]
        for r in answers:
            n, rev = len(r["rows"]), read_review(r["model"], len(r["rows"]))
            fast = r["p95"] <= P95_PASS and not r["errors"] and not r["thinking"]
            verdict = "미달" if not fast or (rev and rev[0]) else "통과" if rev else "사람 판정 전"
            o.append(f"| {r['model']} | {r['p50']:.1f}초 | {r['p95']:.1f}초 | {r['tokens_per_second'] or 0:.1f} | {gb(r['memory_peak'])} | "
                     f"{r['errors']} | {r['truncated']} | {r['flagged']} | {f'{rev[0]}/{n}' if rev else '-'} | {f'{rev[1]}/{n}' if rev else '-'} | {verdict} |")
        o += ["", "답변은 유사도 하한과 상관없이 40건 모두에 상위 5건을 주고 받았다. 운영에서는 하한 미달 질문에 모델을 부르지 않는다."]
    return "\n".join(o) + "\n"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd", required=True)
    models = json.loads((HERE / "models.json").read_text())
    sub.add_parser("check", help="질문 파일 검사")
    sub.add_parser("keyword", help="키워드 검색 기준 측정(모델 없음)")
    sub.add_parser("report", help="results/REPORT.md 생성")
    f = sub.add_parser("fetch", help="모델 내려받기")
    f.add_argument("model", choices=[*models["embed"], *models["chat"], "all"], help="all 은 서버 이미지까지 받는다")
    e = sub.add_parser("embed", help="임베딩 모델 측정")
    e.add_argument("model", choices=models["embed"])
    a = sub.add_parser("answer", help="답변 모델 측정")
    a.add_argument("model", choices=models["chat"])
    a.add_argument("--retrieval", required=True, choices=models["embed"], help="상위 5건을 가져올 임베딩 결과")
    for p, cpus, mem in ((e, 1, "2g"), (a, 4, "6g")):
        p.add_argument("--cpus", type=int, default=cpus)
        p.add_argument("--memory", default=mem)
        p.add_argument("--max-minutes", type=float, default=40)
        p.add_argument("--max-load", type=float, default=3.0)
        p.add_argument("--port", type=int, default=18080)
    for p in (f, e, a):
        p.add_argument("--confirm", action="store_true", help="내려받기·측정을 실제로 한다")
    args = ap.parse_args(argv)

    if args.cmd == "fetch":
        specs = {**models["embed"], **models["chat"]}
        chosen = list(specs.values()) if args.model == "all" else [specs[args.model]]
        print(f"{len(chosen)}개, 합계 {sum(s['bytes'] for s in chosen) / 1e9:.2f}GB → {models_dir()}")
        if not args.confirm:
            raise EvalError("받으려면 --confirm 을 붙인다")
        for s in chosen:
            fetch(s)
        if args.model == "all" and subprocess.run(["podman", "pull", models["server_image"]]).returncode:
            raise EvalError("서버 이미지를 받지 못했다")
        return
    if args.cmd == "report":
        (HERE / "results" / "REPORT.md").write_text(render_report(), encoding="utf-8")
        print("저장: results/REPORT.md")
        return

    catalog, questions = load_catalog(), load_questions()
    bad = question_problems(questions, catalog)
    if bad:
        raise EvalError("질문 파일을 고쳐야 한다:\n- " + "\n- ".join(bad))
    if args.cmd == "check":
        print(f"질문 {len(questions)}개, 상품 {len(catalog)}개: 이상 없음")
        return
    commit, started = frozen_inputs(), time.monotonic()
    if args.cmd == "keyword":
        ranked = run_keyword(catalog, questions)
        save("keyword-baseline", {"score": {k: score(questions, v) for k, v in ranked.items()}, "ranked": ranked,
                                  **meta(commit, started)})
        return

    if not args.confirm:
        raise EvalError("이 서버의 CPU 를 쓰는 측정이다. 사용자 확인을 받은 뒤 --confirm 을 붙인다")
    left = TOTAL_MINUTES - used_minutes()
    if left <= 0:
        raise EvalError(f"측정 총 상한 {TOTAL_MINUTES}분을 다 썼다")
    guard_load(args.max_load)
    kind = "embed" if args.cmd == "embed" else "chat"
    spec = models[kind][args.model]
    path = models_dir() / spec["file"]
    if not path.exists() or sha256_file(path) != spec["sha256"]:
        raise EvalError(f"모델 파일이 없거나 해시가 다르다. 먼저 fetch {args.model}")
    if kind == "chat":
        retrieval = next((r for r in load_results("embed") if r["model"] == args.retrieval), None)
        if not retrieval or retrieval["input_sha256"] != input_hash():
            raise EvalError(f"같은 입력으로 잰 embed {args.retrieval} 결과가 먼저 있어야 한다")
        if (HERE / "results" / f"review-{args.model}.tsv").exists():
            raise EvalError(f"review-{args.model}.tsv 가 이미 있다. 옮긴 뒤 다시 측정한다")
    deadline = started + min(args.max_minutes, left) * 60
    with Server(models["server_image"], spec, kind, args.cpus, args.memory, args.port) as s:
        if kind == "embed":
            result = evaluate_embed(s.base, spec, catalog, questions, deadline)
        else:
            result = evaluate_answer(s.base, catalog, questions, retrieval, deadline)
            result["retrieval"] = args.retrieval
        result.update(model=args.model, memory_peak=s.memory_peak(), load_seconds=round(s.load_seconds, 1), cpus=args.cpus,
                      model_sha256=spec["sha256"], server_image=models["server_image"])
    save(f"{args.cmd}-{args.model}", {**result, **meta(commit, started)})
    if kind == "chat":
        write_review(args.model, result, catalog)


if __name__ == "__main__":
    try:
        main()
    except EvalError as err:
        sys.exit(f"중단: {err}")
