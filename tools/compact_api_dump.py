import json
import sys

SRC = sys.argv[1]
DST = sys.argv[2]
DROP = {"Capabilities", "Security", "DocumentationLink", "Description", "Documentation", "Summary"}


def clean(node):
    if isinstance(node, dict):
        return {k: clean(v) for k, v in node.items() if k not in DROP}
    if isinstance(node, list):
        return [clean(v) for v in node]
    return node


with open(SRC, encoding="utf-8") as f:
    dump = json.load(f)

with open(DST, "w", encoding="utf-8", newline="\n") as f:
    json.dump(clean(dump), f, separators=(",", ":"), ensure_ascii=False)
