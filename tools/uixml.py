#!/usr/bin/env python3
"""Print a compact, readable tree from a UI Automator XML dump.

Usage: uixml.py <file.xml> [--clickable] [--all]
Default shows nodes that carry a label (text or content-desc).
"""
import re
import sys
import xml.etree.ElementTree as ET


def label(node):
    return node.get("text") or node.get("content-desc") or ""


def short_id(node):
    rid = node.get("resource-id") or ""
    return rid.rsplit("/", 1)[-1] if rid else ""


def main() -> None:
    path = sys.argv[1]
    show_clickable = "--clickable" in sys.argv
    root = ET.parse(path).getroot()

    def walk(node, depth):
        for child in node:
            try:
                text = label(child)
                clickable = child.get("clickable") == "true"
                cls = (child.get("class") or "").rsplit(".", 1)[-1]
                interesting = bool(text) or (show_clickable and clickable)
                if interesting:
                    pad = "  " * depth
                    flags = "".join(
                        [
                            " [click]" if clickable else "",
                            f" ({cls})" if cls not in ("TextView",) else "",
                        ]
                    )
                    sid = short_id(child)
                    print(f"{pad}{text[:70]!r} {sid[:40]}{flags} @{child.get('bounds')}")
                walk(child, depth + 1 if interesting else depth)
            except Exception as exc:  # a malformed node must not abort the whole dump
                print(f"  !! {exc}")

    walk(root, 0)


if __name__ == "__main__":
    main()
