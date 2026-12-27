"""모델 없이 도는 테스트. 실행: python3 -m unittest -v (이 디렉터리에서). Postgres 테스트는 이미지가 있을 때만 돈다."""
import contextlib
import io
import json
import shutil
import subprocess
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import qa_eval as qe

CATALOG = [
    {"id": 1, "name": "가나 면 셔츠", "brand": "가나", "category": "상의", "description": "면 100% 셔츠입니다.", "price": 10000},
    {"id": 2, "name": "다라 원목 식탁", "brand": "다라", "category": "가구", "description": "4인용 식탁입니다.", "price": 200000},
    {"id": 3, "name": "마바 무선 청소기", "brand": "마바", "category": "가전", "description": "무선 청소기입니다.", "price": 50000},
]
QUESTIONS = [
    {"id": "q1", "type": "find", "question": "셔츠", "answers": [1]},
    {"id": "q2", "type": "find", "question": "식탁", "answers": [2]},
    {"id": "q3", "type": "none", "question": "자동차", "answers": []},
    {"id": "q4", "type": "none", "question": "비행기", "answers": []},
]
WORDS = ["셔츠", "식탁", "청소기"]


class FakeModel(BaseHTTPRequestHandler):
    seen, reply, status = [], "가나 면 셔츠를 권합니다.", 200

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        FakeModel.seen.append((self.path, body))
        if self.path == "/v1/embeddings":
            v = [1.0 if w in body["input"] else 0.0 for w in WORDS] + [0.3]
            out = {"data": [{"embedding": v}]}
        else:
            out = {"choices": [{"message": {"content": self.reply}, "finish_reason": "stop"}], "usage": {"completion_tokens": 9}}
        data = json.dumps(out).encode()
        self.send_response(self.status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *_):
        pass


class WithFakeModel(unittest.TestCase):
    def setUp(self):
        FakeModel.seen, FakeModel.reply, FakeModel.status = [], "가나 면 셔츠를 권합니다.", 200
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), FakeModel)
        threading.Thread(target=self.srv.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
        self.addCleanup(self.srv.server_close)
        self.addCleanup(self.srv.shutdown)
        self.base = f"http://127.0.0.1:{self.srv.server_port}"

    def run_embed(self):
        return qe.evaluate_embed(self.base, {"query_prefix": "Query:"}, CATALOG, QUESTIONS)

    def test_embed(self):
        r = self.run_embed()
        self.assertEqual(r["score"], {"hit": 1.0, "recall": 1.0, "mrr": 1.0})
        self.assertEqual(r["ranked"]["q2"][0], 2)
        sent = [b["input"] for _, b in FakeModel.seen]
        self.assertIn("Query:셔츠", sent)
        self.assertIn("가나 면 셔츠\n상의\n면 100% 셔츠입니다.", sent)  # 상품에는 접두어가 없다

    def test_answer(self):
        with contextlib.redirect_stdout(io.StringIO()):
            r = qe.evaluate_answer(self.base, CATALOG, QUESTIONS, self.run_embed())
        self.assertEqual((len(r["rows"]), r["errors"], r["flagged"]), (4, 0, 0))
        body = FakeModel.seen[-1][1]
        self.assertFalse(body["chat_template_kwargs"]["enable_thinking"])
        self.assertIn("200,000원", body["messages"][1]["content"])

    def test_answer_server_error_is_counted(self):
        ret = self.run_embed()
        with mock.patch.object(qe, "chat", side_effect=[{}] + [OSError("끊김")] * 4), contextlib.redirect_stdout(io.StringIO()):
            r = qe.evaluate_answer(self.base, CATALOG, QUESTIONS, ret)
        self.assertEqual(r["errors"], 4)

    def test_deadline(self):
        with self.assertRaisesRegex(qe.EvalError, "시간 상한"):
            qe.evaluate_embed(self.base, {"query_prefix": ""}, CATALOG, QUESTIONS, deadline=0)


class Calculations(unittest.TestCase):
    def test_percentile(self):
        self.assertEqual(qe.percentile(range(1, 41), 95), 38)
        self.assertEqual(qe.percentile(range(1, 41), 50), 20)

    def test_score_ignores_none_and_limits_to_five(self):
        q = [{"id": "a", "type": "find", "answers": [9]}, {"id": "b", "type": "find", "answers": [1, 2]},
             {"id": "c", "type": "none", "answers": []}]
        s = qe.score(q, {"a": [1, 2, 3, 4, 5, 9], "b": [7, 2], "c": [1]})
        self.assertEqual(s, {"hit": 0.5, "recall": 0.25, "mrr": 0.25})

    def test_threshold(self):
        r = qe.threshold_report([(True, .9), (True, .8), (True, .7), (False, .3), (False, .2)])
        self.assertTrue(.3 < r["threshold"] <= .7)
        self.assertEqual((r["fitted"], r["held_out"]), (1.0, 1.0))

    def test_suspicious(self):
        f = lambda a: qe.suspicious(a, "만원 셔츠", CATALOG[:1], CATALOG)
        self.assertEqual(f("가나 면 셔츠는 10,000원이고 면 100%입니다."), [])
        self.assertEqual(f("가나 면 셔츠는 10000원입니다."), [])
        self.assertTrue(any("상품" in x for x in f("다라 원목 식탁도 있습니다.")))
        self.assertTrue(any("브랜드" in x for x in f("마바 제품을 권합니다.")))
        self.assertEqual(f("무게는 350g입니다."), ["근거에 없는 숫자: 350"])


class Inputs(unittest.TestCase):
    def test_problems(self):
        self.assertEqual(qe.question_problems(QUESTIONS, CATALOG, {"find": 2, "none": 2}), [])
        bad = [dict(QUESTIONS[0], answers=[99]), dict(QUESTIONS[0], answers=[]), dict(QUESTIONS[2], answers=[1])]
        text = "\n".join(qe.question_problems(bad, CATALOG))
        for part in ("없는 상품 번호", "정답이 없다", "정답을 적지 않는다", "겹친다", "필요 30개", "필요 10개"):
            self.assertIn(part, text)

    def test_repo_catalog(self):
        c = qe.load_catalog()
        self.assertEqual((len(c), len({p["id"] for p in c})), (128, 128))
        self.assertTrue(all(p["name"].startswith(p["brand"]) and p["price"] > 0 and "시드" not in p["description"] for p in c))


class Workflow(unittest.TestCase):
    """임시 저장소에서 질문 확정 → 결과 → 보고서 순서를 확인한다."""

    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)
        for p in (mock.patch.object(qe, "HERE", self.dir), mock.patch.object(qe, "load_catalog", lambda: CATALOG),
                  mock.patch.object(qe, "load_questions", lambda: QUESTIONS),
                  mock.patch.object(qe, "EXPECTED", {"find": 2, "none": 2})):
            p.start()
            self.addCleanup(p.stop)
        shutil.copy(Path(__file__).with_name("models.json"), self.dir)
        (self.dir / "questions.tsv").write_text("v1")
        (self.dir / "catalog.jsonl").write_text("c")
        self.git("init", "-q")

    def git(self, *a):
        subprocess.run(["git", "-C", self.dir, "-c", "user.name=t", "-c", "user.email=t@example.com",
                        "-c", "core.hooksPath=/dev/null", *a], check=True, capture_output=True)

    def commit(self):
        self.git("add", "questions.tsv", "catalog.jsonl")
        self.git("commit", "-qm", "질문 확정")

    def test_requires_committed_questions(self):
        with self.assertRaisesRegex(qe.EvalError, "먼저 커밋"):
            qe.frozen_inputs()
        self.commit()
        self.assertEqual(len(qe.frozen_inputs()), 40)
        (self.dir / "questions.tsv").write_text("v2")
        with self.assertRaisesRegex(qe.EvalError, "커밋하지 않은"):
            qe.frozen_inputs()

    def test_measurement_needs_confirm(self):
        self.commit()
        with mock.patch.object(qe, "Server") as server, self.assertRaisesRegex(qe.EvalError, "--confirm"):
            qe.main(["embed", "bge-m3"])
        server.assert_not_called()

    def test_download_needs_confirm(self):
        with mock.patch.object(qe, "fetch") as fetch, contextlib.redirect_stdout(io.StringIO()), \
                self.assertRaisesRegex(qe.EvalError, "--confirm"):
            qe.main(["fetch", "all"])
        fetch.assert_not_called()

    def results(self, hit=0.9, p95=10.0):
        h = {"input_sha256": qe.input_hash(), "questions_commit": "a" * 40, "cpu": "t", "minutes": 1}
        s = lambda x: {"hit": x, "recall": x, "mrr": x}
        row = {"id": "q1", "question": "셔츠", "shown": [1], "answer": "답", "flags": []}
        ans = {**h, "model": "m", "p50": 5.0, "p95": p95, "tokens_per_second": 9.0, "errors": 0, "truncated": 0,
               "thinking": 0, "flagged": 0, "memory_peak": 2**31, "rows": [row]}
        with contextlib.redirect_stdout(io.StringIO()):
            qe.save("keyword-baseline", {**h, "score": {"like": s(0.1), "trgm": s(0.85)}})
            qe.save("embed-e", {**h, "model": "e", "score": s(hit), "p95": .1, "memory_peak": None,
                                "cutoff": {"threshold": .5, "fitted": 1.0, "held_out": .9}})
            qe.save("answer-m", ans)
        return ans

    def test_report(self):
        ans = self.results()
        self.assertIn("사람 판정 전", qe.render_report())
        qe.write_review("m", ans, CATALOG)
        with self.assertRaisesRegex(qe.EvalError, "이미 있다"):
            qe.write_review("m", ans, CATALOG)
        path = self.dir / "results" / "review-m.tsv"
        head, line = path.read_text().splitlines()
        for verdict, expected in (("n", "통과 |"), ("y", "미달 |")):
            cells = line.split("\t")
            cells[5], cells[6] = verdict, "y"
            path.write_text(head + "\n" + "\t".join(cells) + "\n")
            self.assertTrue(next(l for l in qe.render_report().splitlines() if l.startswith("| m ")).endswith(expected))

    def test_report_fails_model_that_loses_to_keyword(self):
        self.results(hit=0.82)  # 0.80 은 넘지만 키워드 0.85 보다 낮다
        self.assertRegex(qe.render_report(), r"\| e \|.*미달")

    def test_report_rejects_mixed_inputs(self):
        self.results()
        (self.dir / "questions.tsv").write_text("v2")
        with self.assertRaisesRegex(qe.EvalError, "다르다"):
            qe.render_report()


class Keyword(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not shutil.which("podman") or subprocess.run(["podman", "image", "exists", qe.PG_IMAGE]).returncode:
            raise unittest.SkipTest("Postgres 이미지 없음")

    def test_real_postgres(self):
        qs = [{"id": "a", "question": "가나 셔츠"}, {"id": "b", "question": "무선 청소기 추천해 주세요"},
              {"id": "c", "question": "100%_'; drop table p;--"}]
        r = qe.run_keyword(CATALOG, qs)
        self.assertEqual(r["like"], {"a": [1], "b": [], "c": []})  # 문장형 질문은 운영 검색에서 0건이 된다
        self.assertEqual(r["trgm"]["b"][0], 3)
        self.assertEqual(len(r["trgm"]["c"]), 3)


if __name__ == "__main__":
    unittest.main()
