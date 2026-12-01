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
        except HTTPError as error:
            status = error.code
        assert status == expected, (path, status, expected)

    student = login("student")
    teacher = login("teacher")
    admin = login("admin")
    assert [user["role"] for _, user in (student, teacher, admin)] == ["STUDENT", "TEACHER", "ADMIN"]
    check(student, "/courses/1001", 200)
    check(student, "/courses/1002", 404)
    check(teacher, "/courses/1001", 200)
    check(teacher, "/courses/1002", 404)
    check(admin, "/courses/1002", 200)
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
