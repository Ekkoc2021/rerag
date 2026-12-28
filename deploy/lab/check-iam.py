"""Exercise live isolated IAM, including a replica and the TLS gateway. No credentials on stdout."""

import json
import secrets
import ssl
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener

PRIVATE = Path("/etc/rerag/demo")
MAIN = "http://127.0.0.1:18080/api/v1"
REPLICA = "http://127.0.0.1:18082/api/v1"
BLUE = "https://127.0.0.1:18443/blue/api/v1"
CLIENT = build_opener(
    ProxyHandler({}),
    HTTPSHandler(context=ssl.create_default_context(cafile=str(PRIVATE / "edge.crt"))),
)
CHECKS = []


def credentials(file, actor):
    users = dict(
        line.split("=", 1)
        for line in (PRIVATE / file).read_text().splitlines()
        if "=" in line
    )
    return actor, users[actor]


ADMIN = credentials("lab.users", "curator")
BLUE_ADMIN = credentials("blue.users", "curator")
READER = credentials("lab.users", "learner")
AUDITOR = credentials("lab.users", "auditor")


def check(label, passed):
    if not passed:
        raise AssertionError(label)
    CHECKS.append(label)


def call(path, auth=ADMIN, *, base=MAIN, method="GET", body=None, expect=200):
    request = Request(
        base + path,
        method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={
            "X-User-Id": auth[0],
            "Authorization": "Bearer " + auth[1],
            "Content-Type": "application/json",
        },
    )
    try:
        with CLIENT.open(request, timeout=150) as response:
            code = response.status
            data = json.load(response)
            if path.startswith("/iam/") and "no-store" not in response.headers.get(
                "Cache-Control", ""
            ):
                raise AssertionError("private response must not be cached")
    except HTTPError as error:
        code, data = error.code, None
        error.close()
    if code != expect:
        raise AssertionError(
            f"{method} {path.split('?')[0]} expected {expect}, received {code}"
        )
    return data


class Directory:
    def __init__(self):
        self.refresh()

    def refresh(self):
        self.data = call("/iam/directory")
        self.revision = self.data["revision"]

    def change(self, resource, body=None, *, method="PUT", expect=200, base=MAIN):
        path = "/iam/" + resource
        if body is None:
            path += "?revision=" + str(self.revision)
        else:
            body = dict(body, revision=self.revision)
        result = call(path, method=method, body=body, expect=expect, base=base)
        if expect == 200:
            if result["revision"] != self.revision + 1:
                raise AssertionError("non-monotonic revision")
            self.revision += 1
        return result


def run():
    directory = Directory()
    blue = call("/iam/directory", BLUE_ADMIN, base=BLUE)
    check(
        "independent tenant directories",
        directory.data["tenant"] == "primary" and blue["tenant"] == "blue",
    )
    call("/iam/directory", READER, expect=403)
    call("/iam/directory", ADMIN, base=BLUE, expect=401)
    call("/iam/directory", BLUE_ADMIN, base=MAIN, expect=401)
    check("reader denied and file identities tenant-bound", True)
    call("/iam/events", AUDITOR)
    call("/iam/directory", AUDITOR, expect=403)
    check("audit separated from administration", True)
    call("/platform/jobs")
    check("publisher scoped job list", True)
    actor = "iam-check"
    prefix = "probe-" + secrets.token_hex(5)
    user_path = "users/" + actor
    role_path = "roles/" + prefix
    dept_path = "departments/" + prefix
    token_path = user_path + "/token"
    retired = {
        "name": "IAM acceptance probe",
        "department": "root",
        "roles": [],
        "spaces": [],
        "enabled": False,
    }
    existing = directory.data["policy"]["users"].get(actor)
    if existing and (
        existing["bootstrap"] or any(existing[k] != v for k, v in retired.items())
    ):
        raise RuntimeError(
            "Test identity is occupied. Never overwrite an unrelated account."
        )
    role = {"name": "Training", "permissions": ["READ"], "spaces": ["course"]}
    dept = {"name": "East", "parent": "root", "roles": [prefix], "enabled": True}
    user = dict(retired, enabled=True, department=prefix, spaces=["sandbox"])
    directory.change("users/curator", retired, expect=403)
    directory.change("roles/reader", role, expect=403)
    directory.change(role_path, dict(role, spaces=["foreign"]), expect=400)
    directory.change("users/learner/token", method="POST", expect=403)
    check("protected administrator, built-ins, credentials and space boundary", True)
    role_created = department_created = activated = False
    try:
        directory.change(role_path, role)
        role_created = True
        revision = directory.revision

        def concurrent_put(base):
            try:
                call(
                    "/iam/" + dept_path,
                    base=base,
                    method="PUT",
                    body=dict(dept, revision=revision),
                )
                return 200
            except AssertionError as error:
                if "received 409" in str(error):
                    return 409
                raise

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(concurrent_put, (MAIN, REPLICA)))
        directory.refresh()
        department_created = prefix in directory.data["policy"]["departments"]
        check(
            "concurrent writes serialize",
            sorted(results) == [200, 409] and directory.revision == revision + 1,
        )
        directory.change(dept_path, dict(dept, parent=prefix), expect=400)
        directory.change(role_path, method="DELETE", expect=409)
        check("cycle and referenced deletion rejected", True)
        directory.change(user_path, user)
        activated = True
        issued = directory.change(token_path, method="POST")
        login = (actor, issued["token"])
        session = call("/iam/me", login, base=REPLICA)
        check(
            "immediate inherited grants on replica",
            set(session["access"]["spaces"]) == {"course", "sandbox"},
        )
        call("/iam/me", login, base=BLUE, expect=401)
        call("/iam/directory", login, expect=403)
        call("/platform/jobs", login, expect=403)
        call("/knowledge-bases/staff/documents", login, expect=403)
        call("/knowledge-bases/course/documents", login)
        check(
            "temporary identity contained",
            prefix
            not in call("/iam/directory", BLUE_ADMIN, base=BLUE)["policy"]["roles"],
        )
        fresh = directory.change(token_path, method="POST", base=REPLICA)
        call("/iam/me", login, expect=401)
        login = (actor, fresh["token"])
        check("rotation invalidates the old token", True)
        call(
            "/knowledge-bases/course/documents",
            login,
            method="POST",
            body={},
            expect=403,
        )
        directory.change(user_path, dict(user, roles=["author", "reviewer"]))
        probe = {
            "documentId": "sandbox-" + prefix,
            "version": 1,
            "knowledgeSpace": "sandbox",
            "filename": "probe.md",
            "content": "IAM acceptance probe",
        }
        submission = call("/lab/submissions", login, method="POST", body=probe)
        path = "/lab/submissions/" + submission["id"]
        try:
            call(path + "/approve", login, base=REPLICA, method="POST", expect=409)
        finally:
            call(path + "/reject", credentials("lab.users", "approver"), method="POST")
        directory.change(user_path, user)
        check("dynamic submitter cannot self-approve even with review permission", True)
        limited = dict(role, permissions=["READ", "PUBLISH"], spaces=["sandbox"])
        directory.change(role_path, limited)
        directory.change(user_path, dict(user, spaces=["course"]))
        call("/knowledge-bases/course/documents", login)
        call(
            "/knowledge-bases/course/documents",
            login,
            method="POST",
            body=probe,
            expect=403,
        )
        call(
            "/platform/jobs",
            login,
            method="POST",
            body=dict(probe, knowledgeSpace="course"),
            expect=403,
        )
        check("direct and queued publication stay within publishing role scope", True)
        directory.change(user_path, user)
        directory.change(role_path, role)
        created = call("/conversations", login, method="POST", body={}, expect=201)
        conversation = created["conversationId"]
        message_path = "/conversations/" + conversation + "/messages"
        request = {
            "question": "按基础篇，HyDE 用什么内容做向量检索？",
            "conversationId": conversation,
            "requestId": prefix,
        }
        answer = call("/answers", login, method="POST", body=request)
        trace_path = "/traces/" + answer["traceId"]
        call(trace_path, login, base=REPLICA)
        messages = call(message_path, login, base=REPLICA)
        check(
            "real conversation and trace visible before revocation",
            len(messages["messages"]) >= 2,
        )
        directory.change(role_path, dict(role, spaces=[]), base=REPLICA)
        call("/knowledge-bases/course/documents", login, expect=403)
        call("/knowledge-bases/sandbox/documents", login)
        call(message_path, login, expect=404)
        call(trace_path, login, expect=404)
        call("/answers", login, method="POST", body=request, expect=404)
        call(
            "/lab/feedback",
            login,
            method="POST",
            expect=404,
            body={"traceId": answer["traceId"], "positive": True, "note": ""},
        )
        check("scope removal blocks old messages, replay, trace and feedback", True)
        directory.change(role_path, role)
        call(message_path, login, expect=404)
        check("restoring rights does not reopen history", True)
        directory.change(dept_path, dict(dept, enabled=False))
        call("/iam/me", login, base=REPLICA, expect=401)
        directory.change(dept_path, dept)
        call("/iam/me", login, expect=401)
        check("department disable kills tokens permanently", True)
        final = directory.change(token_path, method="POST")
        directory.change(token_path, method="DELETE")
        call("/iam/me", (actor, final["token"]), expect=401)
        events = call("/iam/events", AUDITOR)
        check(
            "revocation recorded without secrets",
            events[0]["operation"] == "REVOKE_TOKEN"
            and final["token"] not in json.dumps([events, call("/iam/directory")]),
        )
    finally:
        directory.refresh()
        if activated:
            directory.change(user_path, retired)
        if department_created:
            directory.change(dept_path, method="DELETE")
        if role_created:
            directory.change(role_path, method="DELETE")
    check(
        "probe retired and references removed",
        not call("/iam/directory")["policy"]["users"][actor]["enabled"],
    )
    print(
        json.dumps(
            {"checks": CHECKS, "passed": len(CHECKS), "revision": directory.revision}
        )
    )


if __name__ == "__main__":
    run()
