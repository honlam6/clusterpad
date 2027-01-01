#!/usr/bin/env python3
"""Create (or reuse) a Gitee release and upload APK + SHA256SUMS.txt attachments.

Env:
  GITEE_TOKEN   Gitee personal access token (required)
  GITEE_REPO    owner/repo (default honlam6/clusterpad)
  TAG           release tag (e.g. v6.7)
  NOTES_FILE    path to release notes markdown
  APK_FILE      path to APK file to upload
  SUMS_FILE     path to SHA256SUMS.txt
  EXTRA_FILES   optional whitespace-separated extra attachments (e.g. firmware packages)
"""
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


def api_request(url, data=None, headers=None, method=None, retries=3, timeout=300):
    last_err = None
    for attempt in range(1, retries + 1):
        req = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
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


def list_attachments(api, token, release_id):
    """Return {name: size} of existing release attachments, or None if API unsupported."""
    q = urllib.parse.urlencode({"access_token": token})
    url = f"{api}/releases/{release_id}/attach_files?{q}"
    status, resp = api_request(url, method="GET", retries=2, timeout=120)
    if status != 200:
        return None
    try:
        data = json.loads(resp)
        if isinstance(data, list):
            out = {}
            for item in data:
                if isinstance(item, dict) and item.get("name"):
                    out[str(item["name"])] = item.get("size")
            return out
    except Exception:
        pass
    return None


def upload_file(api, token, release_id, path, field_name="file", timeout=900, retries=4):
    filename = os.path.basename(path)
    with open(path, "rb") as f:
        content = f.read()
    size = len(content)
    url = f"{api}/releases/{release_id}/attach_files"
    last_status = 0
    last_resp = ""
    for attempt in range(1, retries + 1):
        # If a previous attempt actually succeeded server-side before the socket timed out,
        # avoid creating a duplicate attachment.
        existing = list_attachments(api, token, release_id)
        if existing is not None and filename in existing:
            print(f"upload {filename}: already attached ({existing.get(filename)} B), skip")
            return True
        boundary = "----cp" + uuid.uuid4().hex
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
        t0 = time.time()
        status, resp = api_request(
            url,
            data=body,
            headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
            method="POST",
            retries=1,
            timeout=timeout,
        )
        dt = time.time() - t0
        last_status, last_resp = status, resp
        print(f"upload {filename} ({size} B) attempt {attempt}/{retries}: HTTP {status} in {dt:.1f}s {resp[:200]}")
        if 200 <= status < 300:
            return True
        if attempt < retries:
            time.sleep(attempt * 5)
    print(f"upload {filename} failed after {retries} attempts: HTTP {last_status} {last_resp[:300]}", file=sys.stderr)
    return False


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
        retries=3,
        timeout=600,
    )
    release_id = ""
    try:
        release_id = str(json.loads(resp).get("id", ""))
    except Exception:
        release_id = ""
    if not release_id:
        q = urllib.parse.urlencode({"access_token": token})
        status, resp = api_request(f"{api}/releases/tags/{urllib.parse.quote(tag)}?{q}", retries=3, timeout=300)
        try:
            release_id = str(json.loads(resp).get("id", ""))
        except Exception:
            release_id = ""
    if not release_id:
        print(f"failed to create/find Gitee release {tag}: HTTP {status} {resp[:300]}", file=sys.stderr)
        return 1
    print(f"Gitee release {tag} id={release_id}")
    ok = True
    files = []
    if apk_file and os.path.isfile(apk_file):
        files.append(apk_file)
    else:
        print(f"APK file missing: {apk_file}", file=sys.stderr)
        ok = False
    if sums_file and os.path.isfile(sums_file):
        files.append(sums_file)
    else:
        print(f"SHA256SUMS file missing: {sums_file}", file=sys.stderr)
        ok = False
    for path in os.environ.get("EXTRA_FILES", "").split():
        if os.path.isfile(path):
            files.append(path)
        else:
            print(f"extra attachment missing: {path}", file=sys.stderr)
            ok = False
    # Upload large firmware packages first; small files last.
    files.sort(key=lambda p: os.path.getsize(p), reverse=True)
    for path in files:
        ok = upload_file(api, token, release_id, path) and ok
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
