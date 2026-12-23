import json, uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from urllib.error import HTTPError
from urllib.request import Request, urlopen

API = "http://localhost:18080/api/v1"

def post(path, body={}, **headers):
    headers["Content-Type"] = "application/json"
    data = json.dumps(body).encode()
    try:
        return json.load(urlopen(Request(API + path, data, headers)))
    except HTTPError as refused:
        return json.load(refused)

# An event of your own with 1 seat, and 40 people who want it
arena = {"seats": 1, "holdTtlSeconds": 60}
event = post("/arena/events", arena)["id"]
people = [post("/sessions")["token"] for _ in range(40)]

def grab(token):
    key = {"Idempotency-Key": str(uuid.uuid4())}
    return post(f"/events/{event}/holds", {"seats": [1]},
                Authorization=f"Bearer {token}", **key)

with ThreadPoolExecutor(40) as crowd:
    answers = list(crowd.map(grab, people))
print(Counter(a.get("code", "GOT IT") for a in answers))
