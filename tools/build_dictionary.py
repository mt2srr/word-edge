"""Convert ECDICT's UTF-8 CSV to the offline dictionary bundled with the app."""

import argparse
import csv
import re
import sqlite3
import unicodedata
from pathlib import Path


CHARACTERS = str.maketrans({"’": "'", "‐": "-", "‑": "-", "–": "-"})
WORD = re.compile(r"[^\W\d_]+(?:[ '\-][^\W\d_]+)*\Z")


def key(text):
    word = " ".join(unicodedata.normalize("NFKC", text).translate(CHARACTERS).lower().split())
    if len(word) > 80 or not WORD.fullmatch(word):
        return ""
    if any(letter.isalpha() and "LATIN" not in unicodedata.name(letter, "") for letter in word):
        return ""
    return word


def clean(text):
    return text.replace(r"\n", "\n").strip()


def convert(source, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_suffix(".db.new")
    temporary.unlink(missing_ok=True)
    connection = sqlite3.connect(temporary)
    try:
        with connection, source.open(encoding="utf-8-sig", newline="") as file:
            connection.executescript("""
                CREATE TABLE words (
                    key TEXT PRIMARY KEY,
                    word TEXT NOT NULL,
                    phonetic TEXT NOT NULL,
                    translation TEXT NOT NULL,
                    definition TEXT NOT NULL
                ) WITHOUT ROWID;
                CREATE TABLE aliases (
                    key TEXT PRIMARY KEY,
                    base TEXT NOT NULL
                ) WITHOUT ROWID;
            """)
            for row in csv.DictReader(file):
                word = row["word"].strip()
                word_key = key(word)
                if not word_key:
                    continue
                translation = clean(row["translation"])
                definition = clean(row["definition"])
                if not translation and not definition:
                    continue

                forms = dict(item.split(":", 1) for item in row["exchange"].split("/") if ":" in item)
                lemma = key(forms.get("0", ""))
                connection.execute(
                    "INSERT OR IGNORE INTO words VALUES (?, ?, ?, ?, ?)",
                    (word_key, word, row["phonetic"].strip(), translation, definition),
                )
                if not lemma or lemma == word_key:
                    for tag in ("p", "d", "i", "3", "r", "t", "s"):
                        for form in forms.get(tag, "").split(","):
                            variant = key(form)
                            if variant and variant != word_key:
                                connection.execute(
                                    "INSERT OR IGNORE INTO aliases VALUES (?, ?)",
                                    (variant, word_key),
                                )
            connection.execute("DELETE FROM aliases WHERE key IN (SELECT key FROM words)")
        connection.execute("VACUUM")
        print(f"{connection.execute('SELECT count(*) FROM words').fetchone()[0]:,} entries")
    finally:
        connection.close()
    temporary.replace(destination)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    parser.add_argument(
        "--output",
        type=Path,
        default=Path(__file__).resolve().parents[1] / "app/src/main/assets/words-v1.db",
    )
    args = parser.parse_args()
    convert(args.csv, args.output)
