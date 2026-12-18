#!/usr/bin/env python3
"""Confirm container/network isolation and dedicated database identity before traffic switches."""
import http.cookiejar
import ipaddress
import json
from pathlib import Path
import subprocess
import time
import urllib.parse
import urllib.request

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise RuntimeError("unexpected rehearsal API redirect")

def inspect(kind, names):
    return json.loads(subprocess.check_output(
        ["docker", kind, "inspect", *names], stderr=subprocess.DEVNULL))

def verify():
    api, database = inspect("container", ["activity-race-demo-api-1", "activity-race-demo-db-1"])
    expected = {"activity_race-control", "activity_race-data"}
    for network in inspect("network", sorted(expected)):
        if not network["Internal"]:
            raise RuntimeError("rehearsal network is not internal")
    if set(api["NetworkSettings"]["Networks"]) != expected:
        raise RuntimeError("unexpected rehearsal API networks")
    if set(database["NetworkSettings"]["Networks"]) != {"activity_race-data"}:
        raise RuntimeError("unexpected rehearsal DB networks")
    if any(item["HostConfig"]["PortBindings"] for item in (api, database)):
        raise RuntimeError("rehearsal service has a published port")
    race_volume = next(m for m in database["Mounts"] if m["Destination"] == "/var/lib/mysql")
    if race_volume.get("Name") != "activity_race-demo-data":
        raise RuntimeError("unexpected rehearsal data volume")
    if database["State"]["Health"]["Status"] != "healthy":
        raise RuntimeError("dedicated database not healthy")
    addr = ipaddress.IPv4Address(api["NetworkSettings"]["Networks"]["activity_race-control"]["IPAddress"])
    if not addr.is_private:
        raise RuntimeError("rehearsal address not private")
    opener = urllib.request.build_opener(
        urllib.request.ProxyHandler({}), NoRedirect(),
        urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    base = f"http://{addr}:8085"
    credential = Path("race-runtime/secrets/app.initial-password").read_text(encoding="ascii").strip()
    def request(path, data=None, headers=None):
        return opener.open(urllib.request.Request(base + path, data=data, headers=headers or {}), timeout=3)
    for attempt in range(12):
        with request("/api/auth/csrf") as response:
            token = json.load(response)["token"]
        try:
            with request("/api/auth/login", urllib.parse.urlencode(
                    {"username": "admin", "password": credential}).encode(), {"X-CSRF-TOKEN": token}) as response:
                if response.status != 204:
                    raise RuntimeError("dedicated sign-in did not return 204")
            break
        except urllib.error.HTTPError as error:
            if error.code != 401 or attempt == 11:
                raise
            time.sleep(1)
    with request("/api/concurrency-demo/isolated-check") as response:
        if response.status != 200 or json.load(response) != {"isolated": True}:
            raise RuntimeError("dedicated database identity not confirmed")
    with request("/api/auth/csrf") as response:
        token = json.load(response)["token"]
    with request("/api/auth/logout", b"", {"X-CSRF-TOKEN": token}) as response:
        if response.status != 204:
            raise RuntimeError("dedicated test sign-out did not return 204")
    print("Rehearsal API, dedicated database identity and network isolation verified.")

if __name__ == "__main__":
    try:
        verify()
    except Exception as error:
        # Do not log HTTP bodies, headers, URLs, credentials, or private IP addresses.
        raise SystemExit("Rehearsal verification failed: " + type(error).__name__) from None
