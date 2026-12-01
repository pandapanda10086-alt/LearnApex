"""Load the two bundled courses through the normal LearnApex demo APIs."""
import argparse
import getpass
import http.cookiejar
import json
import os
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPCookieProcessor, Request, build_opener


class Client:
    def __init__(self, base, role, password):
        self.base = base.rstrip("/") + "/api/v1"
        self.opener = build_opener(HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.csrf = ""
        self.csrf = self.call("/auth/login", "POST", {
            "username": "demo_" + role, "password": password,
        })["csrfToken"]

    def call(self, path, method="GET", data=None):
        body = None if data is None else json.dumps(data, ensure_ascii=False).encode()
        req = Request(self.base + path, body, {
            "Content-Type": "application/json", "X-CSRF-Token": self.csrf,
        }, method=method)
        try:
            with self.opener.open(req, timeout=45) as response:
                content = response.read()
                return json.loads(content) if content else None
        except HTTPError as error:
            raise RuntimeError(f"{method} {path} returned HTTP {error.code}") from None


def one(rows, key, value):
    matches = [row for row in rows if row[key] == value]
    if len(matches) > 1:
        raise RuntimeError(f"More than one existing record matches {value!r}")
    return matches[0] if matches else None


def load_course(data, teacher, reviewer, admin, student):
    title = data["title"]
    results = teacher.call("/courses?" + urlencode({"q": title, "size": 100}))
    existing = one(results, "title", title)
    if existing and existing["state"] == "ARCHIVED":
        raise RuntimeError(f"{title} is archived")
    course = existing or teacher.call("/courses", "POST", {
        "title": title, "description": data["description"],
    })
    path = "/courses/" + course["id"]
    bank = path + "/bank"
    admin.call(bank + "/reviewers", "PUT", {"username": "demo_reviewer"})
    view = teacher.call(bank)
    points = {item["code"]: item["id"] for item in view["points"]}
    for code, name in data["points"]:
        if code not in points:
            points[code] = teacher.call(bank + "/points", "POST", {
                "code": code, "name": name, "description": name + "在本课程示例中的应用。",
            })["id"]

    detail = teacher.call(path)
    for content in data["lessons"]:
        lesson = one(detail["lessons"], "title", content["title"])
        if lesson and lesson["state"] == "ARCHIVED":
            raise RuntimeError("Seed lesson was archived: " + content["title"])
        lesson = lesson or teacher.call(path + "/lessons", "POST", {
            "title": content["title"], "description": content["description"],
        })
        lesson_path = path + "/lessons/" + lesson["id"]
        desired_ids = {points[code] for code in content["points"]}
        if set(lesson.get("knowledgeIds", [])) != desired_ids:
            teacher.call(lesson_path + "/knowledge", "PUT", {"points": sorted(desired_ids)})
        resource = one(lesson.get("resources", []), "url", content["url"])
        if resource and resource["state"] == "ARCHIVED":
            raise RuntimeError("Seed resource was archived: " + content["url"])
        resource = resource or teacher.call(lesson_path + "/resources", "POST", {
            "title": content["title"] + " · 官方手册", "url": content["url"],
        })
        if resource.get("state") != "PUBLISHED":
            teacher.call(lesson_path + "/resources/" + resource["id"] + "/publish", "POST")
        if lesson.get("state") != "PUBLISHED":
            teacher.call(lesson_path + "/publish", "POST")

    for question in data["questions"]:
        version = one(view["versions"], "stem", question["stem"])
        if version is None:
            payload = {**question, "combinations": [
                [points[code] for code in group] for group in question["combinations"]
            ]}
            version = teacher.call(bank + "/questions", "POST", payload)
        version_path = bank + "/versions/" + version["id"]
        state = version.get("state", "DRAFT")
        if state == "DRAFT":
            teacher.call(version_path + "/submit", "POST")
            state = "PENDING"
        if state == "PENDING":
            reviewer.call(version_path + "/review", "POST", {
                "approved": True, "note": "预置演示题已按课件、答案和解析校对。此记录用于演示系统审核流程。",
            })
            state = "APPROVED"
        if state == "APPROVED":
            teacher.call(version_path + "/publish", "POST")
        elif state != "PUBLISHED":
            raise RuntimeError("Seed question needs manual review: " + question["stem"])

    plans_path = path + "/assessments"
    plan_title = title + " · 诊断测评"
    plans = [row for row in teacher.call(plans_path)
             if row["title"] == plan_title and row["state"] in {"READY", "PUBLISHED"}]
    plan = one(plans, "title", plan_title)
    if plan is None:
        plan = teacher.call(plans_path, "POST", {"title": plan_title, "depth": 6, "durationSeconds": 600})
    if plan["state"] == "READY":
        teacher.call(plans_path + "/" + plan["id"] + "/publish", "POST")
    elif plan["state"] != "PUBLISHED":
        raise RuntimeError("Build failed: " + str(plan.get("failure", plan["state"])))
    if detail["state"] != "PUBLISHED":
        teacher.call(path + "/publish", "POST")

    public = student.call(path)
    visible_plans = student.call(plans_path)
    question_bank = teacher.call(bank)
    expected_stems = {question["stem"] for question in data["questions"]}
    live_versions = [row for row in question_bank["versions"]
                     if row["stem"] in expected_stems and row["state"] == "PUBLISHED" and row["active"]]
    assert len(public["lessons"]) == len(data["lessons"])
    assert all(item["resources"] for item in public["lessons"])
    assert len(live_versions) == len(expected_stems)
    assert any(item["id"] == plan["id"] for item in visible_plans)
    print(json.dumps({
        "title": title, "courseId": course["id"], "lessons": len(public["lessons"]),
        "resources": sum(len(lesson["resources"]) for lesson in public["lessons"]),
        "points": len(points), "publishedQuestions": len(live_versions), "assessmentId": plan["id"],
    }, ensure_ascii=False))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="http://127.0.0.1:5173")
    args = parser.parse_args()
    if urlsplit(args.base).hostname not in {"127.0.0.1", "localhost", "::1"}:
        parser.error("This fixture is only for a local demo stack")
    password = os.environ.get("DEMO_PASSWORD") or getpass.getpass("Demo password: ")
    clients = [Client(args.base, role, password) for role in ("teacher", "reviewer", "admin", "student")]
    data = json.loads(Path(__file__).with_name("demo-courses.json").read_text(encoding="utf-8"))
    for course in data:
        load_course(course, *clients)


if __name__ == "__main__":
    main()
