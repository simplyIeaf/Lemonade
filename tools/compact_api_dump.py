import json
import sys

SRC = sys.argv[1]
DST = sys.argv[2]
DROP = {"Capabilities", "Security", "DocumentationLink", "Description", "Documentation", "Summary"}


BLOCKED = {"RobloxSecurity", "NotAccessibleSecurity"}


def reachable(m):
    if "NotScriptable" in [t for t in (m.get("Tags") or []) if isinstance(t, str)]:
        return False
    sec = m.get("Security")
    if isinstance(sec, dict):
        return sec.get("Read") not in BLOCKED
    if isinstance(sec, str):
        return sec not in BLOCKED
    return True


def clean(node):
    if isinstance(node, dict):
        return {k: clean(v) for k, v in node.items() if k not in DROP}
    if isinstance(node, list):
        return [clean(v) for v in node]
    return node


with open(SRC, encoding="utf-8") as f:
    dump = json.load(f)

for cls in dump.get("Classes", []):
    cls["Members"] = [m for m in cls.get("Members", []) if reachable(m)]

with open(DST, "w", encoding="utf-8", newline="\n") as f:
    json.dump(clean(dump), f, separators=(",", ":"), ensure_ascii=False)
