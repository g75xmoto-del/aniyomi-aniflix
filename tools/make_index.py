#!/usr/bin/env python3
"""Generate the Aniyomi extension repo index for the Aniflix extension.

Usage: make_index.py <version_code> <apk_filename> <repo_raw_base_url>
Prints index.min.json to stdout.
"""
import hashlib
import json
import sys


def source_id(name: str, lang: str, version_id: int = 1) -> int:
    """Mirror extensions-lib generateId: first 16 hex chars of the MD5, sign bit cleared."""
    digest = hashlib.md5(f"{name.lower()}/{lang}/{version_id}".encode()).hexdigest()
    return int(digest[:16], 16) & 0x7FFFFFFFFFFFFFFF


def main() -> None:
    code = int(sys.argv[1])
    apk = sys.argv[2]
    base = sys.argv[3].rstrip("/")

    entry = {
        "name": "Aniflix",
        "pkg": "eu.kanade.tachiyomi.animeextension.en.aniflix",
        "apk": apk,
        "lang": "en",
        "code": code,
        "version": f"14.{code}",
        "nsfw": 0,
        "icon": f"{base}/icon.png",
        "sources": [
            {
                "name": "Aniflix",
                "lang": "en",
                "id": str(source_id("Aniflix", "en")),
                "baseUrl": "https://aniflix.uno",
            }
        ],
    }
    print(json.dumps([entry], indent=2))


if __name__ == "__main__":
    main()
