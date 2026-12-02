import json
import os
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

BASE = os.environ.get("SMOKE_BASE_URL", "http://127.0.0.1:5173")
PASSWORD = os.environ.get("DEMO_PASSWORD", "")


def request(path, data=None):
    body = None if data is None else json.dumps(data).encode()
    req = Request(BASE + path, body, {"Content-Type": "application/json"})
    try:
        with urlopen(req, timeout=5) as response:
            return response.status, response.read()
    except HTTPError as error:
        return error.code, error.read()


def main():
    if not PASSWORD:
        raise SystemExit("Set DEMO_PASSWORD to the value used by Compose")
    deadline = time.monotonic() + 180
    while True:
        try:
            status, body = request("/api/v1/status")
            if status == 200 and json.loads(body) == {"backend": "UP", "algorithm": "UP"}:
                break
        except (URLError, TimeoutError):
            pass
        if time.monotonic() >= deadline:
            raise SystemExit("Vue proxy → Spring Boot → Python did not reach ready state")
        time.sleep(3)

    if request("/")[0] != 200:
        raise SystemExit("Vue entry page is unavailable")
    def login(role, password=PASSWORD, expected=200):
        req = Request(BASE + "/api/v1/auth/login", json.dumps({
            "username": f"demo_{role}", "password": password
        }).encode(), {"Content-Type": "application/json"})
        try:
            with urlopen(req, timeout=5) as response:
                assert response.status == expected
                return response.headers["Set-Cookie"].split(";")[0], json.load(response)
        except HTTPError as error:
            assert error.code == expected, (role, error.code, expected)

    def check(session, path, expected, method="GET", data=None, csrf=True, raw=False, csv=False):
        cookie, user = session
        headers = {"Cookie": cookie, "Content-Type": "application/json"}
        if csrf:
            headers["X-CSRF-Token"] = user["csrfToken"]
        body = None if data is None else json.dumps(data).encode()
        if csv:
            headers["Content-Type"] = "text/csv"
            body = data.encode()
        req = Request(BASE + "/api/v1" + path, body, headers, method=method)
        try:
            with urlopen(req, timeout=5) as response:
                status = response.status
                result = response.read()
        except HTTPError as error:
            status = error.code
            result = b''
        assert status == expected, (path, status, expected)
        return result if raw else json.loads(result) if result else None

    student = login("student")
    teacher = login("teacher")
    admin = login("admin")
    assert [user["role"] for _, user in (student, teacher, admin)] == ["STUDENT", "TEACHER", "ADMIN"]
    check(student, "/courses/1001", 200)
    check(student, "/courses/1002", 404)
    check(teacher, "/courses/1001", 200)
    check(teacher, "/courses/1002", 404)
    check(admin, "/courses/1002", 200)
    from pathlib import Path
    import sys
    sample = json.loads((Path(__file__).resolve().parents[1] / "algorithm/fixtures/teacher-review.json")
                        .read_text(encoding="utf-8"))
    bank = "/courses/" + sample["courseId"] + "/bank"
    if "--prepare-bank" not in sys.argv:
        check(student, bank, 403)
        check(teacher, bank + "/reviewers", 403, "PUT", {"username": "demo_reviewer"})
        check(admin, bank + "/reviewers", 204, "PUT", {"username": "demo_reviewer"})
        check(login("reviewer"), "/courses/1002/bank", 404)

    existing = check(teacher, bank, 200)
    points = {point["code"]: point["id"] for point in existing["points"]}
    for point in sample["points"]:
        if point["code"] not in points:
            points[point["code"]] = check(teacher, bank + "/points", 200, "POST", point)["id"]
    pending = []
    for question in sample["questions"]:
        if any(version["stem"] == question["stem"] for version in existing["versions"]):
            continue
        payload = {**question, "combinations": [[points[code] for code in group]
                                                for group in question["combinations"]]}
        version = check(teacher, bank + "/questions", 201, "POST", payload)
        path = bank + "/versions/" + version["id"]
        check(teacher, path + "/submit", 204, "POST")
        pending.append((path, version, payload))
    if "--prepare-bank" in sys.argv:
        print(f"Submitted {len(pending)} questions for manual teacher review")
        return

    reviewer = login("reviewer")
    path, version, payload = pending[0]
    check(teacher, path + "/review", 403, "POST", {"approved": True, "note": "Self review forbidden"})
    check(teacher, path + "/publish", 409, "POST")
    check(reviewer, path + "/review", 204, "POST", {"approved": True, "note": "Automated test"})
    check(teacher, path + "/publish", 204, "POST")
    check(teacher, bank + "/questions", 422, "POST", {**payload, "combinations": [[]]})
    check(teacher, bank + "/questions", 422, "POST", {**payload, "combinations": [["99999999"]]})
    check(teacher, bank + "/questions", 422, "POST", {**payload, "answer": [99]})
    check(teacher, bank + "/questions", 422, "POST", {**payload, "difficulty": 6})
    next_version = check(teacher, bank + "/questions/" + version["questionId"] + "/versions", 201,
                         "POST", {**payload, "stem": "Improved question"})
    next_path = bank + "/versions/" + next_version["id"]
    check(teacher, next_path + "/submit", 204, "POST")
    check(reviewer, next_path + "/review", 204, "POST", {"approved": False, "note": "Clarify stem"})
    check(teacher, next_path + "/publish", 409, "POST")
    versions = check(teacher, bank, 200)["versions"]
    assert any(item["id"] == version["id"] and item["active"] for item in versions)
    assert any(item["id"] == next_version["id"] and item["state"] == "REJECTED" for item in versions)
    print("Question types, knowledge tags, versioning and review passed")


    for size, status in ((0, 422), (1, 200), (100, 200), (101, 422)):
        page = check(student, f"/courses?size={size}", status)
        if status == 200:
            assert len(page) <= size
    assert check(student, "/courses?q=missing_course_w10", 200) == []
    title = "W03 course demonstration"
    draft = check(teacher, "/courses", 201, "POST", {"title": title, "description": "Intro"})
    path = "/courses/" + draft["id"]
    check(student, path, 404)
    check(student, path, 403, "PUT", {"title": title, "description": "Denied"})
    check(teacher, "/courses/1002/archive", 404, "POST")
    check(teacher, path + "/publish", 422, "POST")
    check(teacher, path, 204, "PUT", {"title": title, "description": "Updated"})
    lesson = check(teacher, path + "/lessons", 201, "POST", {"title": "Lesson", "description": "Draft"})
    lesson_path = path + "/lessons/" + lesson["id"]
    check(teacher, lesson_path, 204, "PUT", {"title": "Lesson", "description": "Lesson body"})
    resource = check(teacher, lesson_path + "/resources", 201, "POST",
                     {"title": "Reference", "url": "https://example.org/reading"})
    resource_path = lesson_path + "/resources/" + resource["id"]
    check(teacher, resource_path, 204, "PUT", {"title": "Reading", "url": "https://example.org/updated"})
    check(teacher, lesson_path + "/publish", 204, "POST")
    check(teacher, path + "/publish", 204, "POST")
    pdf = b"%PDF-1.4\n% LearnApex upload fixture\n%%EOF\n"
    boundary = "learnapex-smoke-boundary"
    multipart = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\nLecture PDF\r\n"
                 f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"lesson.pdf\"\r\n"
                 "Content-Type: application/pdf\r\n\r\n").encode() + pdf + f"\r\n--{boundary}--\r\n".encode()
    cookie, actor = teacher
    request_file = Request(BASE + "/api/v1" + lesson_path + "/files", multipart, {
        "Content-Type": "multipart/form-data; boundary=" + boundary,
        "Cookie": cookie, "X-CSRF-Token": actor["csrfToken"],
    })
    with urlopen(request_file, timeout=5) as response:
        assert response.status == 201
        file_id = json.load(response)["id"]
    file_path = "/resources/" + file_id + "/file"
    check(student, file_path, 404, raw=True)
    upload_path = lesson_path + "/resources/" + file_id
    check(teacher, upload_path + "/publish", 204, "POST")
    assert check(student, file_path, 200, raw=True) == pdf
    check(teacher, upload_path + "/archive", 204, "POST")
    check(student, file_path, 404, raw=True)
    assert [course["id"] for course in check(student, "/courses?q=W03", 200)] == [draft["id"]]
    assert check(student, path, 200)["lessons"][0]["resources"] == []
    check(teacher, resource_path + "/publish", 204, "POST")
    assert check(student, path, 200)["lessons"][0]["resources"][0]["title"] == "Reading"

    saved = {"eventId": "w03-progress-1", "lessonId": lesson["id"], "progress": 65}
    assert check(student, "/learning/events", 200, "POST", saved)["progress"] == 65
    assert check(student, "/learning/events", 200, "POST", saved)["progress"] == 65
    check(student, "/learning/events", 409, "POST", {**saved, "progress": 99})
    assert check(student, "/learning/events", 200, "POST",
                 {**saved, "eventId": "w03-progress-2", "progress": 12})["progress"] == 65
    check(student, "/learning/events", 422, "POST", {**saved, "progress": 101})
    restored = check(login("student"), path, 200)
    assert restored["resumeLessonId"] == lesson["id"] and restored["lessons"][0]["progress"] == 65

    check(teacher, resource_path + "/archive", 204, "POST")
    assert check(student, path, 200)["lessons"][0]["resources"] == []
    check(teacher, lesson_path + "/archive", 204, "POST")
    assert check(student, path, 200)["resumeLessonId"] is None
    check(student, "/learning/events", 404, "POST", {**saved, "eventId": "w03-after-archive"})
    check(teacher, path + "/archive", 204, "POST")
    assert check(student, "/courses?q=W03", 200) == []
    check(student, path, 404)
    assert check(teacher, path, 200)["state"] == "ARCHIVED"
    check(teacher, path + "/publish", 409, "POST")
    print("Course lifecycle, resource visibility and learning progress passed")


    cohort = check(admin, "/courses/1001/classes", 200, "POST", {"name": "W14 fixture", "teacher": "demo_teacher"})
    cohort_path = "/classes/" + cohort["id"]
    check(admin, cohort_path + "/students", 204, "PUT", {"username": "demo_student"})
    initial = check(teacher, cohort_path + "/analytics", 200)
    assert initial["students"][0]["alerts"] == ["RECENTLY_INACTIVE", "INSUFFICIENT_EVIDENCE"]
    check(reviewer, cohort_path + "/analytics", 404)
    plan_base = "/courses/1001/assessments"
    for path, _, _ in pending[1:]:
        check(reviewer, path + "/review", 204, "POST", {"approved": True, "note": "Automated test"})
        check(teacher, path + "/publish", 204, "POST")
    assert check(teacher, "/courses/1001/analytics", 200)["empty"]
    check(teacher, "/courses/1002/analytics", 404)
    recommended = check(student, "/recommendations", 200)["courses"]
    assert recommended
    exposure = "/recommendations/exposures/" + recommended[0]["exposureId"]
    check(student, exposure, 204, "PUT", {"action": "SHOWN"})
    check(student, exposure, 204, "PUT", {"action": "CLICKED"})
    check(student, exposure, 204, "PUT", {"action": "CLICKED"})
    check(teacher, exposure, 403, "PUT", {"action": "CLICKED"})
    failed = check(teacher, plan_base, 200, "POST", {"title": "Too many", "depth": 10, "durationSeconds": 60})
    assert failed["state"] == "FAILED"
    check(teacher, plan_base + "/" + failed["id"] + "/publish", 409, "POST")
    ready = check(teacher, plan_base, 200, "POST", {"title": "Adaptive demo", "depth": 3, "durationSeconds": 60})
    assert ready["state"] == "READY", ready
    check(student, "/assessments/" + ready["id"] + "/attempts", 404, "POST")
    check(teacher, plan_base + "/" + ready["id"] + "/publish", 204, "POST")
    if os.environ.get("SMOKE_EXTENDED") == "1":
        deadline_plan = check(teacher, plan_base, 200, "POST", {"title": "Timeout", "depth": 1, "durationSeconds": 60})
        check(teacher, plan_base + "/" + deadline_plan["id"] + "/publish", 204, "POST")
        deadline_path = "/assessments/" + deadline_plan["id"]
        check(student, deadline_path + "/attempts", 200, "POST")
        deadline = time.monotonic() + 61
    ap = "/assessments/" + ready["id"]
    current = check(student, ap + "/attempts", 200, "POST")
    assert check(student, ap + "/attempt", 200) == current
    assert "answer" not in current["question"]

    first = current["question"]["id"]
    published = next(item for item in check(teacher, bank, 200)["versions"] if item["id"] == first)
    original = next(question for question in sample["questions"] if question["stem"] == published["stem"])
    newer = check(teacher, bank + "/questions/" + published["question_id"] + "/versions", 201, "POST",
                  {**original, "stem": "New live version",
                   "combinations": [[points[code] for code in group] for group in original["combinations"]]})
    new_path = bank + "/versions/" + newer["id"]
    check(teacher, new_path + "/submit", 204, "POST")
    check(reviewer, new_path + "/review", 204, "POST", {"approved": True, "note": "Automated test"})
    check(teacher, new_path + "/publish", 204, "POST")
    assert check(student, ap + "/attempt", 200)["question"]["id"] == first

    from concurrent.futures import ThreadPoolExecutor
    answer = {"eventId": "assessment-first", "versionId": first, "selection": published["answer"]}
    with ThreadPoolExecutor(2) as executor:
        results = list(executor.map(lambda _: check(student, ap + "/answers", 200, "POST", answer), range(2)))
    assert results[0] == results[1] and results[0]["step"] == 2
    different = [index for index in range(len(current["question"]["options"])) if [index] != answer["selection"]][0]
    check(student, ap + "/answers", 409, "POST", {**answer, "selection": [different]})
    current = results[0]
    competing = {"eventId": "assessment-second", "versionId": current["question"]["id"], "selection": [0]}
    def race(index):
        cookie, user = student
        body = json.dumps({**competing, "eventId": competing["eventId"] + str(index)}).encode()
        req = Request(BASE + "/api/v1" + ap + "/answers", body, {
            "Content-Type": "application/json", "Cookie": cookie, "X-CSRF-Token": user["csrfToken"],
        })
        try:
            with urlopen(req, timeout=5) as response:
                return response.status, json.load(response)
        except HTTPError as error:
            return error.code, None
    with ThreadPoolExecutor(2) as executor:
        competing_results = list(executor.map(race, range(2)))
    assert sorted(status for status, _ in competing_results) == [200, 409]
    current = next(result for status, result in competing_results if status == 200)
    assert current["step"] == 3
    while current["state"] == "OPEN":
        frozen = next(item for item in check(teacher, bank, 200)["versions"] if item["id"] == current["question"]["id"])
        wrong = next(i for i in range(len(current["question"]["options"])) if [i] != frozen["answer"])
        current = check(student, ap + "/answers", 200, "POST", {
            "eventId": "assessment-" + str(current["step"]), "versionId": current["question"]["id"], "selection": [wrong],
        })
    assert current["state"] == "COMPLETED" and any(point["evidence"] == "OBSERVED" for point in current["report"])
    assert check(teacher, "/courses/1001/analytics", 200)["completed"] == 1
    mastery = check(student, "/courses/1001/mastery", 200)
    assert any(point["evidence"] for point in mastery["points"])
    assert all(row["model_version"] == "bkt-1" for row in mastery["history"])
    cards = check(student, "/review/due", 200)
    if not cards:
        raise AssertionError("Expected a wrong assessment answer in the fixture")
    card = cards[0]
    exercise = check(student, "/review/cards/" + card["versionId"] + "/start", 200, "POST")
    assert "answer" not in exercise
    review_path = "/review/attempts/" + exercise["attemptId"] + "/answer"
    review = check(student, review_path, 200, "POST", {"selection": [0]})
    assert review["dueAt"] and check(student, review_path, 200, "POST", {"selection": [0]}) == review
    check(student, review_path, 409, "POST", {"selection": [1]})
    check(student, "/review/cards/" + card["versionId"] + "/start", 409, "POST")
    history = check(student, "/courses/1001/mastery", 200)["history"]
    keys = [(row["point_id"], row["event_key"]) for row in history]
    assert len(keys) == len(set(keys)) and any(event == "review:" + exercise["attemptId"] for _, event in keys)
    fixed = check(teacher, plan_base, 200, "POST", {"title": "Fixed comparison", "depth": 2,
                                                   "durationSeconds": 60, "mode": "FIXED"})
    assert fixed["state"] == "READY", fixed
    check(teacher, plan_base + "/" + fixed["id"] + "/publish", 204, "POST")
    assert any(plan["id"] == fixed["id"] and plan["mode"] == "FIXED" for plan in check(student, plan_base, 200))
    inbox = check(student, "/notifications", 200)
    assert len(inbox) >= 2 and inbox == check(student, "/notifications", 200)
    check(student, "/notifications/" + inbox[0]["id"] + "/read", 204, "PUT")
    assert check(student, "/notifications", 200)[0]["read_at"] is not None
    check(teacher, "/notifications/" + inbox[0]["id"] + "/read", 404, "PUT")
    assert check(teacher, "/notifications", 200)
    assert check(teacher, cohort_path + "/analytics", 200)["students"][0]["recentAnswers"] > 0
    print("BKT history, SM-2 replay and fixed plan passed")

    print("Assessment artifact, frozen versions, concurrent answer replay and teacher analytics passed")

    published_lesson = check(teacher, "/courses/1001", 200)["lessons"][0]["id"]
    check(student, "/chat/sessions", 404, "POST",
          {"courseId": "1001", "lessonId": "99999999", "title": "Wrong chapter"})
    chat = check(student, "/chat/sessions", 200, "POST", {"courseId": "1001", "title": "Smoke"})
    chat_path = "/chat/sessions/" + chat["id"]
    assert check(student, chat_path, 200) == []
    check(teacher, chat_path, 403)
    check(student, chat_path, 204, "DELETE")
    check(student, chat_path, 404)

    if os.environ.get("SMOKE_EXTENDED") == "1":
        assert "实测次数".encode() in check(teacher, "/courses/1001/analytics?csv=true", 200, raw=True)
        check(student, "/courses/1001/analytics?csv=true", 403, raw=True)
        revision = check(teacher, plan_base, 200, "POST", {"title": "Remediation", "depth": len(sample["questions"]), "durationSeconds": 60})
        assert revision["state"] == "READY", revision
        check(teacher, plan_base + "/" + revision["id"] + "/publish", 204, "POST")
        retry = "/assessments/" + revision["id"]
        attempt = check(student, retry + "/attempts", 200, "POST")
        answers = {item["id"]: item["answer"] for item in check(teacher, bank, 200)["versions"]}
        while attempt["state"] == "OPEN":
            question = attempt["question"]
            wrong = next(index for index in range(len(question["options"])) if [index] != answers[question["id"]])
            attempt = check(student, retry + "/answers", 200, "POST",
                            {"eventId": "wrong-" + str(attempt["step"]), "versionId": question["id"], "selection": [wrong]})
        assert check(student, "/recommendations", 200)["weakPoints"]
        a = check(admin, "/admin/recommendations/train", 200, "POST")
        b = check(admin, "/admin/recommendations/train", 200, "POST")
        assert a == b and a["state"] == "READY"
        chat = check(student, "/chat/sessions", 200, "POST", {"courseId": "1001", "lessonId": published_lesson, "title": "Provider smoke"})
        chat_path = "/chat/sessions/" + chat["id"]
        stream = check(student, chat_path + "/messages", 200, "POST", {"text": "Explain sets"}, raw=True)
        assert b"event: delta" in stream and b"event: done" in stream
        assert check(student, chat_path, 200)[0]["status"] == "COMPLETE"
        for length in (0, 2001):
            check(student, chat_path + "/messages", 422, "POST", {"text": "x" * length}, raw=True)
        for length in (1, 2000):
            boundary = check(student, chat_path + "/messages", 200, "POST", {"text": "x" * length}, raw=True)
            assert b"event: done" in boundary
        stopped = check(student, chat_path + "/messages", 200, "POST", {"text": "fixture-timeout"}, raw=True)
        assert b"event: error" in stopped and b"event: done" not in stopped
        assert check(student, chat_path, 200)[-1]["status"] == "FAILED"
        for _ in range(6):
            check(student, chat_path + "/messages", 200, "POST", {"text": "Explain again"}, raw=True)
        check(student, chat_path + "/messages", 429, "POST", {"text": "Too many"}, raw=True)
        real_lesson = check(teacher, "/courses/1001", 200)["lessons"][0]["id"]
        header = "courseId,lessonId,title,url,source,license\n"
        invalid = check(admin, "/admin/imports/preview", 200, "POST",
                        header + f"1001,{real_lesson},Ref,https://invalid.example/read,Demo,CC BY\n", csv=True)
        assert invalid["errors"][0]["line"] == 2
        check(admin, "/admin/imports/" + invalid["id"] + "/commit", 409, "POST")
        preview = check(admin, "/admin/imports/preview", 200, "POST",
                        header + f"1001,{real_lesson},Ref,https://example.org/read,Demo,CC BY\n", csv=True)
        cp = "/admin/imports/" + preview["id"] + "/commit"
        committed = check(admin, cp, 200, "POST")
        assert committed["imported"] == 1 and check(admin, cp, 200, "POST") == committed
        assert any(row["id"] == preview["id"] and row["state"] == "COMMITTED"
                   for row in check(admin, "/admin/imports", 200))
        original_lesson = "/courses/1001/lessons/" + real_lesson
        check(teacher, original_lesson + "/knowledge", 204, "PUT", {"points": [points["INTER"]]})
        imported = next(resource for lesson in check(teacher, "/courses/1001", 200)["lessons"]
                        for resource in lesson["resources"] if resource["url"] == "https://example.org/read")
        check(teacher, original_lesson + "/resources/" + imported["id"] + "/publish", 204, "POST")
        assert any(resource["id"] == imported["id"] and resource["matches"] > 0
                   for resource in check(student, "/recommendations", 200)["resources"])
        evidence_course = check(teacher, "/courses", 201, "POST", {"title": "Evidence fixture", "description": ""})["id"]
        evidence_base = "/courses/" + evidence_course
        lesson_id = check(teacher, evidence_base + "/lessons", 201, "POST", {"title": "Evidence", "description": ""})["id"]
        check(teacher, evidence_base + "/lessons/" + lesson_id + "/publish", 204, "POST")
        check(teacher, evidence_base + "/publish", 204, "POST")
        evidence_bank = evidence_base + "/bank"
        check(admin, evidence_bank + "/reviewers", 204, "PUT", {"username": "demo_reviewer"})
        ids = [check(teacher, evidence_bank + "/points", 200, "POST", {
            "code": code, "name": code, "description": "",
        })["id"] for code in ("shared", "alternative1", "alternative2", "untested")]
        for index, groups in enumerate(([[ids[0], ids[1]], [ids[0], ids[2]]], [[ids[1]], [ids[2]]], [[ids[3]]])):
            fixture = {**payload, "stem": "Evidence " + str(index), "combinations": groups}
            entry = check(teacher, evidence_bank + "/questions", 201, "POST", fixture)
            path = evidence_bank + "/versions/" + entry["id"]
            check(teacher, path + "/submit", 204, "POST")
            check(reviewer, path + "/review", 204, "POST", {"approved": True, "note": "Evidence test"})
            check(teacher, path + "/publish", 204, "POST")
        evidence_plans = evidence_base + "/assessments"
        plan = check(teacher, evidence_plans, 200, "POST", {"title": "Evidence", "depth": 1, "durationSeconds": 60})
        assert plan["state"] == "READY", plan
        check(teacher, evidence_plans + "/" + plan["id"] + "/publish", 204, "POST")
        evidence_path = "/assessments/" + plan["id"]
        active = check(student, evidence_path + "/attempts", 200, "POST")
        assert active["question"]["stem"] == "Evidence 0"
        report = check(student, evidence_path + "/answers", 200, "POST", {
            "eventId": "evidence", "versionId": active["question"]["id"], "selection": payload["answer"],
        })["report"]
        assert {item["evidence"] for item in report} == {"OBSERVED", "INFERRED", "UNKNOWN"}

        time.sleep(max(0, deadline - time.monotonic()))
        expired = check(student, deadline_path + "/attempt", 200)
        assert expired["state"] == "EXPIRED" and all(point["evidence"] == "UNKNOWN" for point in expired["report"])
        print("Recommendation batch, SSE, rate limit, CSV line validation and import replay passed")


    disable_path = "/admin/users/" + student[1]["id"] + "/disable"
    check(teacher, disable_path, 403, "PUT")
    check(admin, disable_path, 403, "PUT", csrf=False)
    check(admin, disable_path, 204, "PUT")
    check(student, "/auth/me", 401)
    login("student", expected=401)

    check(teacher, "/auth/logout", 403, "POST", csrf=False)
    check(teacher, "/auth/logout", 204, "POST")
    check(teacher, "/auth/me", 401)
    teacher = login("teacher")
    other_session = login("teacher")
    changed = "integration-check-password-2026"
    check(teacher, "/auth/password", 204, "PUT", {
        "currentPassword": PASSWORD, "newPassword": changed
    })
    check(teacher, "/auth/me", 401)
    check(other_session, "/auth/me", 401)
    login("teacher", expected=401)
    check(login("teacher", changed), "/auth/me", 200)
    print("Authentication, role scope and session revocation passed")


if __name__ == "__main__":
    main()
