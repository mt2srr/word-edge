"""Build offline exam word lists from ECDICT's exam tags and corpus ranks."""

import argparse
import csv
import sys
from pathlib import Path

from build_dictionary import key


BOOK_TAGS = {"cet4": "cet4", "cet6": "cet6", "kaoyan": "ky"}


def corpus_rank(value):
    rank = int(value or "0")
    return rank if rank > 0 else sys.maxsize


def convert(source, destination):
    books = {book: {} for book in BOOK_TAGS}
    with source.open(encoding="utf-8-sig", newline="") as file:
        for row in csv.DictReader(file):
            tags = set(row["tag"].split())
            matches = [book for book, tag in BOOK_TAGS.items() if tag in tags]
            if not matches:
                continue
            word = key(row["word"])
            if not word or not (row["translation"].strip() or row["definition"].strip()):
                continue
            rank = (corpus_rank(row["frq"]), corpus_rank(row["bnc"]), word)
            for book in matches:
                entries = books[book]
                entries[word] = min(entries.get(word, rank), rank)

    if any(not words for words in books.values()):
        raise ValueError("The ECDICT CSV must contain all three exam tags.")
    destination.mkdir(parents=True, exist_ok=True)
    for book, words in books.items():
        ordered = sorted(words, key=words.__getitem__)
        (destination / f"{book}.txt").write_text(
            "\n".join(ordered) + "\n", encoding="utf-8", newline="\n"
        )
        print(f"{book}: {len(words):,}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    parser.add_argument(
        "--output",
        type=Path,
        default=Path(__file__).resolve().parents[1] / "app/src/main/assets/exam-books",
    )
    args = parser.parse_args()
    convert(args.csv, args.output)
