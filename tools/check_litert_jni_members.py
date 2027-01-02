#!/usr/bin/env python3
"""Fails when R8 removed a LiteRT member that only native code calls.

liblitert (libLiteRt.so) creates Java objects through JNI, for example
TensorBufferRequirements(int[], int, int[]). Kotlin code never calls that constructor, so R8 removes it unless a
keep rule covers it, and the app then aborts with NoSuchMethodError from native code (issues #113 to #115).
The R8 mapping lists every class and member that survived, so the check reads mapping.txt.
"""
import re
import sys

REQUIRED = {
    "com.google.ai.edge.litert.TensorBufferRequirements": ["<init>(int[],int,int[])"],
}


def main(path: str) -> int:
    block = None
    found = {cls: set() for cls in REQUIRED}
    class_kept = {cls: None for cls in REQUIRED}
    with open(path, encoding="utf-8", errors="replace") as fh:
        for line in fh:
            if line.startswith("#"):
                continue
            if not line.startswith(" "):
                m = re.match(r"^(\S+) -> (\S+):", line)
                block = m.group(1) if m and m.group(1) in REQUIRED else None
                if block:
                    class_kept[block] = m.group(2)
                continue
            if block is None:
                continue
            sig = line.strip()
            for member in REQUIRED[block]:
                if member in sig.replace(" ", "") and sig.endswith("-> <init>"):
                    found[block].add(member)
    failed = False
    for cls, members in REQUIRED.items():
        if class_kept[cls] is None:
            print(f"MISSING class {cls} (removed or not in the mapping)")
            failed = True
            continue
        if class_kept[cls] != cls:
            print(f"RENAMED class {cls} -> {class_kept[cls]}; native code looks it up by its original name")
            failed = True
        for member in members:
            if member not in found[cls]:
                print(f"MISSING {cls}.{member}: removed or renamed by R8")
                failed = True
            else:
                print(f"ok {cls}.{member}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
