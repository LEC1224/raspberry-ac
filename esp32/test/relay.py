"""Exercise a freshly deployed relay *before* installing its credentials on hardware."""
import argparse
import concurrent.futures
import json
from pathlib import Path
import ssl
import time
from urllib import request, error
from websockets.sync.client import connect


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("settings", type=Path)
    opt = parser.parse_args()
    settings = json.loads(opt.settings.read_text())
    host = settings["host"]
    headers = {"CF-Access-Client-Id": settings["CLIENT"], "CF-Access-Client-Secret": settings["SECRET"]}

    def get(path, auth=True):
        try:
            with request.urlopen(request.Request("https://" + host + path,
                                 headers=dict(headers if auth else {}, **{"User-Agent":"RaspberryAC-relay-test/1"})), timeout=10) as response:
                return response.status, json.load(response)
        except error.HTTPError as ex:
            return ex.code, {}

    assert get("/v1/info", False)[0] == 403
    assert get("/v1/remote")[0] == 404
    assert get("/v1/state")[0] == 401
    assert get("/v1/info")[0] == 503, "Not offline. Never replace a live board connection."
    print("Denied anonymous, unsupported, unpaired and offline requests")
    with connect("wss://"+host+"/device",additional_headers={"Authorization":"Bearer "+settings["BOARD"]},
                 ssl=ssl.create_default_context(),proxy=None, user_agent_header="RaspberryAC-relay-test/1") as ws, concurrent.futures.ThreadPoolExecutor(1) as pool:
        future = pool.submit(get,"/v1/info")
        msg=json.loads(ws.recv(timeout=6))
        assert msg["route"]=="/v1/info" and not msg["post"] and int(time.time())<=msg["expires"]
        assert get("/v1/info")[0]==503
        ws.send(msg["id"]+'200{"test":')
        ws.send(msg["id"]+'200true}')
        ws.send(msg["id"]+"000")
        assert future.result()==(200,{"test":True})
        future = pool.submit(get,"/v1/info")
        ws.recv(timeout=6)
        ws.close()
        assert future.result()[0]==503
    print("Passed live forwarding, busy rejection, chunked reply and in-flight disconnect")


if __name__=="__main__":
    main()
