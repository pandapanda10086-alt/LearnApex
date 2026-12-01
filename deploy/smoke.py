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

    def check(session, path, expected, method="GET", data=None, csrf=True):
        cookie, user = session
        headers = {"Cookie": cookie, "Content-Type": "application/json"}
        if csrf:
            headers["X-CSRF-Token"] = user["csrfToken"]
        body = None if data is None else json.dumps(data).encode()
        req = Request(BASE + "/api/v1" + path, body, headers, method=method)
        try:
            with urlopen(req, timeout=5) as response:
                status = response.status
                result = response.read()
        except HTTPError as error:
            status = error.code
            result = b''
        assert status == expected, (path, status, expected)
        return json.loads(result) if result else None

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
