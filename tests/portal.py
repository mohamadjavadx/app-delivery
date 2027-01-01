"""Black-box smoke test through the TLS proxy. Only run on disposable CI data."""
import base64
import hashlib
import hmac
import http.client
import json
import os
import pathlib
import ssl
import struct
import subprocess
import sys
import time
import urllib.parse

prefix = sys.argv[1]
site = "https://localhost" + prefix
origin = "https://localhost"
listing = "/builds"
ctx = ssl.create_default_context(cafile=os.environ["CURL_CA_BUNDLE"])
cookie = ""
password = "sample-test-password-only"


def request(method, route, payload=None, expected=200, offset=None, anonymous=False, raw=False):
    global cookie
    conn = http.client.HTTPSConnection("localhost",context=ctx,timeout=30)
    headers = {"X-Delivery":"1", "Origin":origin}
    if cookie and not anonymous:
        headers["Cookie"] = cookie
    if offset is not None:
        headers["Upload-Offset"] = str(offset)
        headers["Content-Type"] = "application/octet-stream"
    elif payload is not None:
        payload = json.dumps(payload)
        headers["Content-Type"] = "application/json"
    conn.request(method,route if raw else prefix+route,payload,headers)
    response = conn.getresponse()
    data = response.read()
    conn.close()
    assert response.status == expected, (route, response.status, expected)
    value = response.getheader("Set-Cookie")
    if value:
        assert ("__Secure-delivery-" if prefix else "__Host-delivery=") in value
        assert "secure" in value.lower() and "httponly" in value.lower()
        assert "path="+(prefix or "/") in value.lower()
        cookie = value.split(";")[0]
    if response.getheader("Location"):
        return response.getheader("Location")
    return json.loads(data) if "application/json" in response.getheader("Content-Type","") else data


def code(seed):
    step = int(time.time())//30
    mac = hmac.digest(base64.b32decode(seed),struct.pack(">Q",step),"sha1")
    number = struct.unpack_from(">I",mac,mac[-1]&15)[0]&0x7fffffff
    return f"{number%1000000:06d}"


for url in ["/health","/health/live","/health/ready"]:
    assert request("GET",url)==b"OK"
assert (prefix+"/app.css").encode() in request("GET","/")
for name in ["app.css","app.js","transfer.js","manage.js"]:
    assert request("GET","/"+name)
if prefix:
    request("GET","/api/session",expected=404,raw=True)

sample = b"sample-data"*100000
request("GET","/api/builds",expected=401)
if sys.argv[2] == "verify":
    assert request("GET","/api/session")["state"]=="login"
    request("POST","/api/login",dict(username="tester",password=password))
    request("POST","/api/verify",dict(code=code(pathlib.Path("seed").read_text())))
    assert request("GET",listing+"/1/download",raw=True)==sample
    sys.exit(0)

request("POST","/api/login",dict(username="tester",password=password,confirm=password,setup=True))
secret = request("GET","/api/session")["secret"]
pathlib.Path("seed").write_text(secret)
assert b"<svg" in request("GET","/api/enrollment.svg")
request("POST","/api/verify",dict(code=code(secret)))
app = request("POST","/api/apps",dict(name="Sample"))["id"]
token = request("POST","/api/token",dict(action="rotate"))["token"]
assert request("GET","/api/admin")["ceiling"]==470
request("POST","/api/settings",dict(apk=471,zip=450),expected=400)
request("POST","/api/settings",dict(chunk=1))
pathlib.Path("sample.apk").write_bytes(sample)
env = dict(os.environ,DISTRIBUTION_TOKEN=token,APPLICATION_ID=str(app),DISTRIBUTION_URL=site,
           BRANCH="fix/sample",VERSION_CODE="")
proc = subprocess.run(["bash",pathlib.Path(__file__).resolve().parents[1]/"examples/upload.sh","stage","sample.apk"],env=env,capture_output=True)
assert proc.returncode==0,proc.returncode
assert json.loads(proc.stdout)["url"]==origin+listing+"?build=1"
assert b"<svg" in request("GET","/api/builds/1/qr")
request("GET",listing+"/1/download",expected=401,raw=True,anonymous=True)
assert request("GET",listing+"/1/download",raw=True)==sample
latest = request("GET",f"/apps/{app}/latest?branch=fix%2Fsample&type=stage",expected=302)
assert urllib.parse.urlsplit(latest).path==listing
data = dict(application=app,branch="fix/sample",buildType="stage",filename="sample.apk",
            fileSize=len(sample),fingerprint=hashlib.sha256(sample).hexdigest())
upload = "/api/uploads/"+request("POST","/api/uploads",data,201)["id"]
request("PATCH",upload,sample[:1048576],offset=0)
request("POST","/api/settings",dict(chunk=2))
assert request("GET",upload)["offset"]==1048576
done = request("PATCH",upload,sample[1048576:],offset=1048576)
assert done["buildId"]==2
assert request("GET",listing+"/2/download",raw=True)==sample
assert request("DELETE", "/api/builds/2")["ok"]
print("PASS TLS, origin, TOTP, links, CI, resumable upload and download")
