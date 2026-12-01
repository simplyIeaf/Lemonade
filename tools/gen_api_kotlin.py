import json
import sys

DUMP = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/api-dump.json"
OUT = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/java/com/leaf/lemonade/model"
LIMIT = 12000


def chunks(items, sep):
    out, cur, size = [], [], 0
    for it in items:
        if size + len(it) + 1 > LIMIT and cur:
            out.append(sep.join(cur))
            cur, size = [], 0
        cur.append(it)
        size += len(it) + 1
    if cur:
        out.append(sep.join(cur))
    return out


def literal(s):
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n") + '"'


def listing(name, parts):
    body = ",\n".join("        " + literal(p) for p in parts)
    return "    private val %s = listOf(\n%s\n    )\n" % (name, body)


with open(DUMP, encoding="utf-8") as f:
    dump = json.load(f)

classes = dump["Classes"]
parents = []
services = []
not_creatable = []
for c in classes:
    name = c["Name"]
    sup = c.get("Superclass") or ""
    if sup:
        parents.append("%s:%s" % (name, sup))
    tags = c.get("Tags") or []
    if "Service" in tags:
        services.append(name)
    if "NotCreatable" in tags:
        not_creatable.append(name)

hier = "package com.leaf.lemonade.model\n\nobject ClassHierarchy {\n"
hier += listing("parentData", chunks(parents, ","))
hier += listing("serviceData", chunks(services, ","))
hier += listing("notCreatableData", chunks(not_creatable, ","))
hier += """
    val parents: Map<String, String> = HashMap<String, String>().apply {
        for (chunk in parentData) for (e in chunk.split(',')) {
            if (e.isEmpty()) continue
            val i = e.indexOf(':')
            put(e.substring(0, i), e.substring(i + 1))
        }
    }

    val services: Set<String> = HashSet<String>().apply {
        for (chunk in serviceData) for (e in chunk.split(',')) if (e.isNotEmpty()) add(e)
    }

    val notCreatable: Set<String> = HashSet<String>().apply {
        for (chunk in notCreatableData) for (e in chunk.split(',')) if (e.isNotEmpty()) add(e)
    }
}
"""

enum_lines = []
for e in dump.get("Enums", []):
    items = ",".join("%s=%d" % (i["Name"], i["Value"]) for i in e["Items"])
    enum_lines.append("%s:%s" % (e["Name"], items))

enums = "package com.leaf.lemonade.model\n\nobject EnumDump {\n"
enums += listing("data", chunks(enum_lines, "\n"))
enums += """
    val enums: Map<String, LinkedHashMap<String, Int>> = LinkedHashMap<String, LinkedHashMap<String, Int>>().apply {
        for (chunk in data) for (line in chunk.split('\\n')) {
            if (line.isEmpty()) continue
            val i = line.indexOf(':')
            val items = LinkedHashMap<String, Int>()
            for (e in line.substring(i + 1).split(',')) {
                if (e.isEmpty()) continue
                val j = e.lastIndexOf('=')
                items[e.substring(0, j)] = e.substring(j + 1).toInt()
            }
            put(line.substring(0, i), items)
        }
    }
}
"""

with open(OUT + "/ClassHierarchy.kt", "w", encoding="utf-8", newline="\n") as f:
    f.write(hier)
with open(OUT + "/EnumDump.kt", "w", encoding="utf-8", newline="\n") as f:
    f.write(enums)
