"""Check pinned UI inputs without running any downloaded code."""
from pathlib import Path
import json, hashlib, urllib.request, concurrent.futures, time

base = Path(__file__).resolve().parents[1]
info = json.loads((base/'integration/upstream.json').read_text(encoding='utf8'))
def check(item):
    path = item["path"]
    url = f"https://raw.githubusercontent.com/{info['name']}/{info['commit']}/{path}"
    for i in range(3):
        try:
            with urllib.request.urlopen(url, timeout=20) as resp:
                data = resp.read()
            assert hashlib.sha1(b"blob %d\0" % len(data)+data).hexdigest()==item['blob']
            if path.endswith('.xml'):
                assert (base/'android/minglu-ui/src/main/res/drawable'/Path(path).name).read_bytes()==data
            if path.endswith('ChatApp.kt'):
                local = next((base/'android/minglu-ui/src').rglob('MingluChat.kt')).read_text(encoding='utf8')
                for name in 'ChatTopBar HistoryDrawer DrawerSearch ConversationRow ChatTimeline EmptyConversation MessageRow ChatComposer'.split():
                    assert 'fun '+name+'(' in data.decode() and 'fun '+name+'(' in local
            return 'OK '+path
        except Exception as e:
            if i==2: return 'FAIL '+path+' '+type(e).__name__
            time.sleep(1)
if __name__=='__main__':
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        results=list(pool.map(check,info['files']))
    print(*results,sep="\n")
    raise SystemExit(any(x.startswith("FAIL") for x in results))

