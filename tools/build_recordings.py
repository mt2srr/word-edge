"""Build the pronunciation catalog and offline packs from Wiktionary and Commons."""
import argparse
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
import csv
from datetime import datetime, timezone
import gzip
from hashlib import sha1, sha256
import html
import json
from pathlib import Path
import re
import shutil
import subprocess
from threading import Lock
import time
import unicodedata
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit, urlunsplit
from urllib.request import Request, urlopen
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED


ROOT = Path(__file__).resolve().parents[1]
BOOKS = ROOT / "app/src/main/assets/exam-books"
AGENT = "WordEdgeRecordingIndexer/0.7 (pronunciation resources for the WordEdge Android project)"
MEDIA_HOST = "upload.wikimedia.org"
EXTENSIONS = {"ogg", "oga", "opus", "wav", "mp3", "flac"}
MAX_CLIP = 5 * 1024 * 1024
SAMPLES = ("hello", "retain", "resilient", "sustain", "light", "record", "read", "lead", "action")
BUNDLED = {"hello", "retain", "resilient", "sustain"}
PARTS = r"noun|verb|adjective|adverb|past|present"
HEADING = re.compile(r"^(={2,6})[ \t]*(.*?)[ \t]*\1[ \t]*$", re.M)
AUDIO = re.compile(
    r"\{\{\s*audio(?:-IPA)?\s*\|\s*en\s*\|\s*([^|{}]+?\.(?:ogg|oga|opus|wav|mp3|flac))"
    r"\s*(?:\|([^{}]*))?\}\}", re.I,
)
AMBIGUOUS = set("read record lead wind live close tear bow bass row wound dove minute use abuse excuse object project produce conduct present content refuse address increase decrease permit desert console contest compact compound attribute advocate affect effect alternate associate separate deliberate elaborate graduate estimate moderate appropriate intimate invalid resume sow does entrance contract extract import export digest suspect subject rebel protest convert insult progress transport transfer conflict convict survey reject insert refund recall default".split())
RATE_LOCK = Lock()
NEXT_REQUEST = 0.0
BLOCKED_UNTIL = {}


def normalize(value):
    value = unicodedata.normalize("NFKC", value)
    value = value.translate(str.maketrans({"’": "'", "‐": "-", "‑": "-", "–": "-"}))
    return " ".join(value.strip().split()).lower()


def plain(value):
    return " ".join(html.unescape(re.sub(r"<[^>]*>", "", str(value))).split())


def batches(items, width=50):
    return [items[offset:offset + width] for offset in range(0, len(items), width)]


def open_url(url, limit, attempts=3):
    global NEXT_REQUEST
    host = urlsplit(url).hostname
    for attempt in range(attempts):
        with RATE_LOCK:
            if BLOCKED_UNTIL.get(host, 0) > time.monotonic():
                raise URLError("provider requested backoff")
            delay = max(0, NEXT_REQUEST - time.monotonic())
            NEXT_REQUEST = time.monotonic() + delay + 0.31
        if delay:
            time.sleep(delay)
        try:
            request = Request(url, headers={"User-Agent": AGENT, "Accept-Encoding": "gzip"})
            with urlopen(request, timeout=22) as response:
                encoding = response.headers.get("Content-Encoding")
                stream = gzip.GzipFile(fileobj=response) if encoding == "gzip" else response
                content = stream.read(limit + 1)
                if len(content) > limit:
                    raise ValueError("response exceeds expected size")
                return content
        except HTTPError as error:
            if error.code not in (429, 500, 502, 503, 504):
                raise
            retry = error.headers.get("Retry-After", "")
            seconds = max(2 ** attempt, int(retry) if retry.isdigit() else 0)
            if error.code == 429 and host == MEDIA_HOST:
                with RATE_LOCK:
                    BLOCKED_UNTIL[host] = time.monotonic() + max(60, seconds)
            if attempt + 1 == attempts:
                raise
            time.sleep(seconds)
        except (URLError, TimeoutError):
            if attempt + 1 == attempts:
                raise
            time.sleep(2 ** attempt)


def api(cache, host, **params):
    query = urlencode(dict(action="query", format="json", formatversion=2, maxlag=5, **params))
    url = f"https://{host}/w/api.php?{query}"
    key = sha256(url.encode()).hexdigest()
    path = cache / f"{key}.json"
    if path.is_file():
        return json.loads(path.read_bytes())
    for attempt in range(3):
        data = open_url(url, 24 * 1024 * 1024)
        result = json.loads(data)
        error = result.get("error")
        if not error:
            path.write_bytes(data)
            return result
        if error.get("code") not in ("maxlag", "ratelimited") or attempt == 2:
            raise ValueError(error.get("code", "MediaWiki API error"))
        time.sleep(5 * (attempt + 1))


def pronunciation_blocks(text):
    headings = list(HEADING.finditer(text))
    english = False
    etymology = ""
    for index, match in enumerate(headings):
        level, heading = len(match[1]), match[2].strip()
        if level == 2:
            english = heading == "English"
            etymology = ""
        if not english:
            continue
        if heading.startswith("Etymology "):
            etymology = heading.removeprefix("Etymology ")
        if heading != "Pronunciation":
            continue
        end = next((other.start() for other in headings[index + 1:] if len(other[1]) <= level), len(text))
        yield etymology, text[match.end():end]


def accent_for(title, arguments):
    label = re.search(r"(?:^|\|)\s*a\s*=\s*([^|]+)", arguments or "", re.I)
    explicit = (label[1] if label else arguments or "").lower()
    code = ""
    if re.search(r"\b(?:us|usa|ga|genam|american|california|new jersey)\b", explicit):
        code = "US"
    elif re.search(r"\b(?:uk|gb|rp|british|england|london|ssbe)\b", explicit):
        code = "GB"
    prefix = re.match(r"en[-_ ](us|usa|uk|gb)[-_ ]", title, re.I)
    by_name = "" if not prefix else "US" if prefix[1].lower() in ("us", "usa") else "GB"
    return "EN" if code and by_name and code != by_name else code or by_name or "EN"


def exact_form(title, key, arguments):
    stem = title.rsplit(".", 1)[0].replace("_", " ").strip()
    if stem.startswith("LL-Q1860 (eng)-"):
        form = stem.removeprefix("LL-Q1860 (eng)-").lower()
        return form.endswith("-" + key) or form.endswith("-" + key.replace(" ", "-"))
    stem = re.sub(r"^en(?:[- ](?:us|usa|uk|gb|au|ca|nz|ie|in|sc|rp))?[- ]+", "", stem, flags=re.I)
    if normalize(stem) != key:
        stem = re.sub(r"\s*[- ]\s*(?:" + PARTS + r"|\d+)(?:\s*[- ]\s*\d+)?$", "", stem, flags=re.I)
        stem = re.sub(r"\s*\((?:" + PARTS + r"|\d+)\)$", "", stem, flags=re.I)
    text = re.search(r"(?:^|\|)\s*text\s*=\s*([^|]+)", arguments or "", re.I)
    return (not text or normalize(text[1]) == key) and (
        normalize(stem) == key or normalize(stem.replace("-", " ")) == key
    )


def references(key, text):
    blocks = list(pronunciation_blocks(text))
    results = []
    all_audio = False
    for etymology, body in blocks:
        for match in AUDIO.finditer(body):
            all_audio = True
            title = match[1].replace("_", " ").strip()
            arguments = match[2] or ""
            if not exact_form(title, key, arguments):
                continue
            start = body.rfind("\n", 0, match.start()) + 1
            end = body.find("\n", match.end())
            context = body[start:len(body) if end < 0 else end]
            pos = re.search(r"\b(" + PARTS + r")\b",
                            context.replace(match[0], "") + " " + arguments, re.I)
            if pos is None:
                pos = re.search(r"[- (](" + PARTS + r")\)?(?:[- ]\d+)?$",
                                title.rsplit(".", 1)[0], re.I)
                if pos and key == pos[1].lower():
                    pos = None
            variant = pos[1].lower() if pos else "etymology " + etymology if etymology and len(blocks) > 1 else ""
            results.append((title, accent_for(title, arguments), variant))
    return list(dict.fromkeys(results)), all_audio, key in AMBIGUOUS or len(blocks) > 1 or any(row[2] for row in results)


def query_words(cache, words):
    try:
        data = api(cache, "en.wiktionary.org", prop="revisions", rvprop="content", rvslots="main",
                   titles="|".join(words))
        pages = {normalize(page["title"]): page for page in data.get("query", {}).get("pages", ())}
        result = {}
        for word in words:
            page = pages.get(word)
            if page is None:
                result[word] = None
            else:
                revision = (page.get("revisions") or [{}])[0]
                text = revision.get("slots", {}).get("main", {}).get("content", "")
                result[word] = references(word, text)
        return result
    except (OSError, ValueError) as error:
        print(f"Wiktionary batch {words[0]}: {error}", flush=True)
        return dict.fromkeys(words)


def title_key(title):
    title = title.removeprefix("File:").replace("_", " ").strip()
    return title[:1].upper() + title[1:]


def commons_metadata(page):
    rows = page.get("imageinfo", [])
    if not rows or page.get("imagerepository") != "local":
        return None
    info = rows[0]
    metadata = info.get("extmetadata", {})

    def value(name):
        return plain(metadata.get(name, {}).get("value", ""))

    title = page["title"].removeprefix("File:")
    url, source = urlsplit(info.get("url", "")), urlsplit(info.get("descriptionurl", ""))
    license_name = value("LicenseShortName")
    license_url = value("LicenseUrl")
    author = value("Artist")
    length = info.get("size", 0)
    duration = info.get("duration", 0)
    digest = info.get("sha1", "")
    mime = info.get("mime", "")
    if not (url.scheme == "https" and url.hostname == MEDIA_HOST
            and source.scheme == "https" and source.hostname == "commons.wikimedia.org"
            and re.fullmatch(r"[a-f0-9]{40}", digest)
            and re.fullmatch(r"(?:audio/[-+.a-z0-9]+|application/ogg)", mime)
            and title.rsplit(".", 1)[-1].lower() in EXTENSIONS
            and 0 < length <= MAX_CLIP and 0.15 <= duration <= 8
            and 0 < len(author) <= 500 and len(license_name) <= 60
            and not value("Restrictions") and info.get("timestamp")):
        return None
    if license_name.lower() == "public domain":
        license_url = "https://creativecommons.org/publicdomain/mark/1.0/"
    elif not (re.match(r"^(?:CC BY(?:-SA)? |CC0 )", license_name)
              and urlsplit(license_url).hostname == "creativecommons.org"):
        return None
    if license_url.startswith("http://"):
        license_url = "https://" + license_url[7:]
    return {
        "id": digest, "title": title, "url": urlunsplit((url.scheme, url.netloc, url.path, "", "")),
        "page": urlunsplit((source.scheme, source.netloc, source.path, "", "")),
        "author": author, "license": license_name, "licenseUrl": license_url,
        "bytes": length, "mime": mime, "duration": round(duration, 3), "version": info["timestamp"],
    }


def query_files(cache, titles):
    try:
        data = api(cache, "commons.wikimedia.org", prop="imageinfo",
                   iiprop="url|size|sha1|mime|timestamp|extmetadata",
                   iiextmetadatafilter="Artist|LicenseShortName|LicenseUrl|Restrictions",
                   redirects=1, titles="|".join("File:" + title for title in titles))
        query = data.get("query", {})
        aliases = {title_key(row["from"]): title_key(row["to"])
                   for row in query.get("normalized", []) + query.get("redirects", [])}
        pages = {title_key(page["title"]): commons_metadata(page) for page in query.get("pages", ())}
        return {title: pages.get(aliases.get(title_key(title), title_key(title))) for title in titles}
    except (OSError, ValueError) as error:
        print(f"Commons batch {titles[0]}: {error}", flush=True)
        return dict.fromkeys(titles)


def media_path(cache, row):
    return cache / "media" / (row["id"] + "." + row["title"].rsplit(".", 1)[1].lower())


def checked_media(cache, row, ffmpeg):
    file = media_path(cache, row)
    if file.is_file():
        if file.stat().st_size == row["bytes"] and sha1(file.read_bytes()).hexdigest() == row["id"]:
            return True
    try:
        data = open_url(row["url"], row["bytes"], attempts=1)
        if len(data) != row["bytes"] or sha1(data).hexdigest() != row["id"]:
            return False
        temporary = file.with_suffix(file.suffix + ".part")
        temporary.write_bytes(data)
        check = subprocess.run([ffmpeg, "-v", "error", "-xerror", "-nostdin", "-i", str(temporary),
                                "-map", "0:a:0", "-f", "null", "-"],
                               capture_output=True, timeout=12)
        if check.returncode == 0:
            temporary.replace(file)
            return True
        temporary.unlink(missing_ok=True)
    except (OSError, ValueError, subprocess.SubprocessError):
        pass
    return False


def read_books():
    return {book: list(dict.fromkeys(normalize(word) for word in (BOOKS / (book + ".txt"))
                                   .read_text(encoding="utf-8").splitlines() if word.strip()))
            for book in ("cet4", "cet6", "kaoyan")}


def selected_for_pack(records, members, accent):
    return sorted({row["id"] for row in records if row["word"] in members
                   and (row["accent"] in ("US", "GB") if accent == "BOTH" else row["accent"] == accent)})


def write_pack(output, catalog, books, cache, book, accent):
    ids = selected_for_pack(catalog["recordings"], set(books[book]), accent)
    metadata = {row["id"]: row for row in catalog["recordings"]}
    if not ids:
        raise ValueError("The catalog has no recordings for that book and accent")
    manifest = {"format": 1, "catalog": catalog["version"], "book": book, "accent": accent, "ids": ids}
    with ZipFile(output, "w", compression=ZIP_DEFLATED) as archive:
        archive.writestr("manifest.json", json.dumps(manifest, separators=(",", ":")))
        source = ["词条\t口音\t作者\t许可\t许可链接\t文件来源\t版本\tSHA-1"]
        used = set(ids)
        for row in catalog["recordings"]:
            if row["id"] in used:
                source.append("\t".join(str(row[key]) for key in
                    ("word", "accent", "author", "license", "licenseUrl", "page", "version", "id")))
        archive.writestr("sources.tsv", "\n".join(source) + "\n")
        for digest in ids:
            archive.write(media_path(cache, metadata[digest]), f"audio/{digest}", compress_type=ZIP_STORED)


def collect(args, books):
    words = sorted(set().union(*map(set, books.values())))
    selected = list(dict.fromkeys(SAMPLES + tuple(words)))
    if args.samples:
        selected = list(SAMPLES)
    args.cache.mkdir(parents=True, exist_ok=True)
    (args.cache / "media").mkdir(exist_ok=True)
    refs = {}
    files = {}
    with ThreadPoolExecutor(max_workers=3) as pool:
        for index, rows in enumerate(pool.map(lambda batch: query_words(args.cache, batch), batches(selected)), 1):
            refs.update(rows)
            if index % 10 == 0 or len(refs) == len(selected):
                print(f"Wiktionary checked {len(refs)}/{len(selected)} terms", flush=True)
        titles = sorted({title for match in refs.values() if match for title, _, _ in match[0]})
        for index, rows in enumerate(pool.map(lambda batch: query_files(args.cache, batch), batches(titles)), 1):
            files.update(rows)
            if index % 10 == 0 or len(files) == len(titles):
                print(f"Commons checked {len(files)}/{len(titles)} references", flush=True)

    candidates = {}
    ambiguous = set()
    for word, ref in refs.items():
        if ref is None:
            continue
        references_found, _, multi = ref
        if multi:
            ambiguous.add(word)
        for title, accent, variant in references_found:
            row = files.get(title)
            if row is not None:
                match = dict(row, word=word, accent=accent, variant=variant)
                candidates.setdefault((word, accent, variant), []).append(match)

    def checked(group):
        # Choose a complete short clip first and try the next candidate on any failure.
        options = sorted(group, key=lambda row: (row["title"].lower() != "en-us-hello.ogg",
                         row["title"].startswith("LL-"),
                         abs(row["duration"] - 0.85), row["title"]))
        verify = args.decode_all or args.samples or options[0]["word"] in BUNDLED
        for row in options[:3] if verify else ():
            if checked_media(args.cache, row, args.ffmpeg):
                return row
        return None if args.samples or args.decode_all else options[0]

    records = []
    with ThreadPoolExecutor(max_workers=3) as pool:
        for index, row in enumerate(pool.map(checked, candidates.values()), 1):
            if row is not None:
                records.append(row)
            if index % 100 == 0 or index == len(candidates):
                print(f"Indexed {index}/{len(candidates)} candidate groups, kept {len(records)}", flush=True)
    records.sort(key=lambda row: (row["word"], row["accent"], row["variant"], row["id"]))
    return words, refs, records, ambiguous


def write_catalog(args, books, words, refs, records, ambiguous):
    args.assets.mkdir(parents=True, exist_ok=True)
    version_input = json.dumps([books, records, sorted(ambiguous)], ensure_ascii=False, separators=(",", ":"))
    version = sha256(version_input.encode()).hexdigest()[:16]
    catalog = {"format": 1, "version": version, "ambiguous": sorted(ambiguous), "recordings": records}
    (args.assets / "catalog.json").write_text(
        json.dumps(catalog, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
    bundled = args.assets / "bundled"
    bundled.mkdir(exist_ok=True)
    for row in records:
        if row["word"] in BUNDLED and media_path(args.cache, row).is_file():
            shutil.copyfile(media_path(args.cache, row), bundled / row["id"])
    if args.report is None:
        return
    args.report.mkdir(parents=True, exist_ok=True)
    by_word = defaultdict(list)
    for row in records:
        by_word[row["word"]].append(row)
    statuses = {word: "matched" if by_word[word] else "pending"
                if refs.get(word) is None or refs[word][1] else "missing" for word in words}
    reports = {}
    manifests = {}
    for book, words_for_book in [*books.items(), ("union", words)]:
        member_set = set(words_for_book)
        rows = [row for row in records if row["word"] in member_set]
        unique = {row["id"]: row["bytes"] for row in rows}
        reports[book] = {
            "total": len(member_set),
            "matched": sum(statuses[word] == "matched" for word in member_set),
            "us": len({row["word"] for row in rows if row["accent"] == "US"}),
            "gb": len({row["word"] for row in rows if row["accent"] == "GB"}),
            "en": len({row["word"] for row in rows if row["accent"] == "EN"}),
            "missing": sum(statuses[word] == "missing" for word in member_set),
            "pending": sum(statuses[word] == "pending" for word in member_set),
            "uniqueFiles": len(unique), "bytes": sum(unique.values()),
            "decodedFiles": len({row["id"] for row in rows if media_path(args.cache, row).is_file()}),
        }
        if book in books:
            manifests[book] = {accent: selected_for_pack(records, member_set, accent)
                               for accent in ("US", "GB", "BOTH")}
    checked_at = datetime.now(timezone.utc).isoformat(timespec="seconds")
    (args.report / "coverage.json").write_text(json.dumps(
        {"catalog": version, "checkedAt": checked_at, "books": reports}, indent=2) + "\n", encoding="utf-8")
    (args.report / "book-manifests.json").write_text(json.dumps(
        {"catalog": version, "bookRevision": (BOOKS / "SOURCE.txt").read_text(encoding="utf-8")
         .split("Source CSV revision: ", 1)[1].splitlines()[0], "books": manifests},
        separators=(",", ":")) + "\n", encoding="utf-8")
    with (args.report / "coverage.tsv").open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file, delimiter="\t", lineterminator="\n")
        writer.writerow(("word", "status", "books", "accents", "resource_ids"))
        for word in words:
            writer.writerow((word, statuses[word], ",".join(book for book in books if word in books[book]),
                             ",".join(sorted({row["accent"] for row in by_word[word]})),
                             ",".join(sorted({row["id"] for row in by_word[word]}))))
    print(json.dumps(reports, ensure_ascii=False), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--assets", type=Path, default=ROOT / "app/src/main/assets/recordings")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--samples", action="store_true")
    parser.add_argument("--decode-all", action="store_true")
    parser.add_argument("--pack", nargs=3, metavar=("BOOK", "ACCENT", "ZIP"))
    args = parser.parse_args()
    books = read_books()
    if args.pack:
        book, accent, filename = args.pack
        if book not in books or accent not in ("US", "GB", "BOTH"):
            parser.error("--pack takes cet4/cet6/kaoyan and US/GB/BOTH")
        catalog = json.loads((args.assets / "catalog.json").read_text(encoding="utf-8"))
        args.cache.mkdir(parents=True, exist_ok=True)
        (args.cache / "media").mkdir(exist_ok=True)
        ids = set(selected_for_pack(catalog["recordings"], set(books[book]), accent))
        for row in catalog["recordings"]:
            if row["id"] in ids and not checked_media(args.cache, row, args.ffmpeg):
                raise SystemExit(f"Recording could not be verified: {row['title']}. Cached files can be reused on retry.")
        write_pack(Path(filename), catalog, books, args.cache, book, accent)
    else:
        if shutil.which(args.ffmpeg) is None:
            parser.error("FFmpeg executable is required to decode candidate recordings")
        write_catalog(args, books, *collect(args, books))


if __name__ == "__main__":
    main()
