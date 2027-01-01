#!/usr/bin/env python3
"""Create (or reuse) a Gitee release and upload APK + SHA256SUMS.txt attachments.

Env:
  GITEE_TOKEN   Gitee personal access token (required)
  GITEE_REPO    owner/repo (default honlam6/clusterpad)
  TAG           release tag (e.g. v6.1)
  NOTES_FILE    path to release notes markdown
  APK_FILE      path to APK file to upload
  SUMS_FILE     path to SHA256SUMS.txt
  EXTRA_FILES   optional whitespace-separated extra attachments (e.g. firmware packages)
"""
import json
import os
import sys
import time
import urllib.parse
import urllib.request
import uuid


def api_request(url, data=None, headers=None, method=None, retries=3):
    last_err = None
    for attempt in range(1, retries + 1):
        req = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
        try:
            with urllib.request.urlopen(req, timeout=180) as resp:
                body = resp.read().decode("utf-8", errors="replace")
                return resp.status, body
        except urllib.error.HTTPError as e:
            body = e.read().decode("utf-8", errors="replace")
            if e.code >= 500 and attempt < retries:
                print(f"HTTP {e.code} on attempt {attempt}/{retries}, retrying...", file=sys.stderr)
                time.sleep(attempt * 3)
                continue
            return e.code, body
        except Exception as e:
            last_err = e
            if attempt < retries:
                print(f"Network error on attempt {attempt}/{retries}: {e}, retrying...", file=sys.stderr)
                time.sleep(attempt * 3)
                continue
    return 0, str(last_err)


def upload_file(api, token, release_id, path, field_name="file"):
    boundary = "----cp" + uuid.uuid4().hex
    filename = os.path.basename(path)
    with open(path, "rb") as f:
        content = f.read()
    parts = []
    for name, value in (("access_token", token),):
        parts.append(
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"{name}\"\r\n\r\n{value}\r\n".encode()
        )
    parts.append(
        (
            f"--{boundary}\r\n"
            f"Content-Disposition: form-data; name=\"{field_name}\"; filename=\"{filename}\"\r\n"
            f"Content-Type: application/octet-stream\r\n\r\n"
        ).encode()
        + content
        + b"\r\n"
    )
    parts.append(f"--{boundary}--\r\n".encode())
    body = b"".join(parts)
    url = f"{api}/releases/{release_id}/attach_files"
    status, resp = api_request(
        url,
        data=body,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    print(f"upload {filename}: HTTP {status} {resp[:200]}")
    return 200 <= status < 300


def main():
    token = os.environ.get("GITEE_TOKEN", "").strip()
    if not token:
        print("GITEE_TOKEN not configured — skip Gitee release")
        return 0
    repo = os.environ.get("GITEE_REPO", "honlam6/clusterpad")
    tag = os.environ.get("TAG", "").strip()
    notes_file = os.environ.get("NOTES_FILE", "release_notes.md")
    apk_file = os.environ.get("APK_FILE", "")
    sums_file = os.environ.get("SUMS_FILE", "")
    if not tag:
        print("TAG is empty", file=sys.stderr)
        return 2
    body = open(notes_file, encoding="utf-8").read() if os.path.isfile(notes_file) else ""
    api = f"https://gitee.com/api/v5/repos/{repo}"
    payload = json.dumps({
        "access_token": token,
        "tag_name": tag,
        "name": f"ClusterPad {tag}",
        "body": body,
        "prerelease": False,
        "target_commitish": "main",
    }, ensure_ascii=False).encode("utf-8")
    status, resp = api_request(
        f"{api}/releases",
        data=payload,
        headers={"Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    release_id = ""
    try:
        release_id = str(json.loads(resp).get("id", ""))
    except Exception:
        release_id = ""
    if not release_id:
        q = urllib.parse.urlencode({"access_token": token})
        status, resp = api_request(f"{api}/releases/tags/{urllib.parse.quote(tag)}?{q}")
        try:
            release_id = str(json.loads(resp).get("id", ""))
        except Exception:
            release_id = ""
    if not release_id:
        print(f"failed to create/find Gitee release {tag}: HTTP {status} {resp[:300]}", file=sys.stderr)
        return 1
    print(f"Gitee release {tag} id={release_id}")
    ok = True
    if apk_file and os.path.isfile(apk_file):
        ok = upload_file(api, token, release_id, apk_file) and ok
    else:
        print(f"APK file missing: {apk_file}", file=sys.stderr)
        ok = False
    if sums_file and os.path.isfile(sums_file):
        ok = upload_file(api, token, release_id, sums_file) and ok
    else:
        print(f"SHA256SUMS file missing: {sums_file}", file=sys.stderr)
        ok = False
    extra = os.environ.get("EXTRA_FILES", "").split()
    for path in extra:
        if os.path.isfile(path):
            ok = upload_file(api, token, release_id, path) and ok
        else:
            print(f"extra attachment missing: {path}", file=sys.stderr)
            ok = False
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
