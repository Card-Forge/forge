#!/usr/bin/env python3
"""Pass 1: scrape raw EDHREC commander/card data into a TSV."""

from __future__ import annotations

import argparse
import csv
import json
import re
import random
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


BASE_URL = "https://edhrec.com"
LAST_REQUEST_AT = 0.0
SCRIPT_DIR = Path(__file__).resolve().parent
RETRY_STATUS_CODES = {429, 500, 502, 503, 504}
TSV_FIELDS = (
    "commander_rank",
    "commander",
    "commander_slug",
    "commander_decks",
    "card",
    "section",
    "included_decks",
    "eligible_decks",
    "inclusion_percent",
    "synergy_percent",
)


@dataclass(frozen=True)
class Commander:
    rank: int
    name: str
    slug: str
    decks: int | None = None


@dataclass(frozen=True)
class RawCardData:
    commander_rank: int
    commander: str
    commander_slug: str
    commander_decks: int | None
    card: str
    section: str | None
    included_decks: int
    eligible_decks: int | None
    inclusion: float | None
    synergy: int | None


def wait_for_rate_limit(min_interval: float, jitter: float) -> None:
    global LAST_REQUEST_AT
    elapsed = time.monotonic() - LAST_REQUEST_AT
    target = min_interval + random.uniform(0, jitter)
    if elapsed < target:
        time.sleep(target - elapsed)


def fetch(url: str, cache_path: Path, refresh: bool, timeout: int, min_interval: float, jitter: float, retries: int) -> str:
    global LAST_REQUEST_AT
    if cache_path.exists() and not refresh:
        return cache_path.read_text(encoding="utf-8")

    cache_path.parent.mkdir(parents=True, exist_ok=True)
    request = Request(
        url,
        headers={
            "User-Agent": "CommanderData/0.1 (+local Forge deckgen data build)",
            "Accept": "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
        },
    )
    for attempt in range(retries + 1):
        wait_for_rate_limit(min_interval, jitter)
        try:
            with urlopen(request, timeout=timeout) as response:
                LAST_REQUEST_AT = time.monotonic()
                body = response.read().decode(response.headers.get_content_charset() or "utf-8", errors="replace")
            return body
        except HTTPError as exc:
            LAST_REQUEST_AT = time.monotonic()
            retry_after = exc.headers.get("Retry-After")
            if exc.code in RETRY_STATUS_CODES and attempt < retries:
                sleep_for = parse_retry_after(retry_after) or min(120.0, min_interval * (2 ** (attempt + 1)))
                print(f"warning: {exc.code} for {url}; sleeping {sleep_for:.1f}s before retry", file=sys.stderr)
                time.sleep(sleep_for)
                continue
            raise
        except (URLError, TimeoutError):
            LAST_REQUEST_AT = time.monotonic()
            if attempt < retries:
                sleep_for = min(120.0, min_interval * (2 ** (attempt + 1)))
                print(f"warning: network error for {url}; sleeping {sleep_for:.1f}s before retry", file=sys.stderr)
                time.sleep(sleep_for)
                continue
            raise
    raise RuntimeError(f"unreachable fetch retry state for {url}")


def parse_retry_after(value: str | None) -> float | None:
    if not value:
        return None
    try:
        return max(0.0, float(value))
    except ValueError:
        return None


def extract_gallery(page: str) -> dict:
    # Next.js can split the page data across several JSON-encoded script chunks.
    decoder = json.JSONDecoder()
    chunks = []
    for match in re.finditer(r"self\.__next_f\.push\(\[1,\s*", page):
        chunk, _ = decoder.raw_decode(page, match.end())
        if not isinstance(chunk, str):
            raise ValueError("invalid EDHREC page data")
        chunks.append(chunk)
    data = "".join(chunks)
    match = re.search(r'"gallery"\s*:\s*(?=\{)', data)
    if not match:
        raise ValueError("missing EDHREC gallery data")
    gallery, _ = decoder.raw_decode(data, match.end())
    if not isinstance(gallery.get("recs"), list) or not all(isinstance(card, dict) for card in gallery["recs"]):
        raise ValueError("invalid EDHREC recommendations")
    return gallery


def scrape_commanders(args: argparse.Namespace) -> list[Commander]:
    by_slug: dict[str, Commander] = {}
    for page_number in range(1, args.max_commander_pages + 1):
        url = f"{BASE_URL}/commanders"
        cache_name = "commanders.html"
        if page_number > 1:
            url += f"?page={page_number}"
            cache_name = f"commanders_{page_number}.html"
        cache_path = args.cache_dir / "commanders" / cache_name
        page = fetch(url, cache_path, args.refresh, args.timeout, args.min_interval, args.jitter, args.retries)
        try:
            gallery = extract_gallery(page)
        except ValueError as exc:
            raise SystemExit(f"Cannot parse {url}: {exc}. Raw TSV left unchanged.") from exc
        previous_count = len(by_slug)
        for card in gallery["recs"]:
            name = card.get("name")
            slug = card.get("slugOverride") or card.get("cardId")
            if not name or not slug or card.get("rank") is None:
                continue
            partner = card.get("partnerRef")
            if isinstance(partner, dict) and partner.get("name"):
                name = f"{name} // {partner['name']}"
            rank = int(card["rank"])
            by_slug.setdefault(slug, Commander(rank, name, slug, card.get("numDecks")))

        page_added = len(by_slug) - previous_count
        if page_added and (args.refresh or not cache_path.exists()):
            cache_path.write_text(page, encoding="utf-8")
        if args.verbose:
            print(f"commander page {page_number}: +{page_added}, total {len(by_slug)}", file=sys.stderr)
        if not page_added or len(by_slug) >= args.limit_commanders or page_number >= gallery.get("paginationTotal", 1):
            break

    return sorted(by_slug.values(), key=lambda commander: commander.rank)[: args.limit_commanders]


def read_existing_rows(path: Path) -> list[RawCardData]:
    if not path.exists():
        return []

    rows: list[RawCardData] = []
    with path.open("r", encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            if not row:
                continue
            rows.append(
                RawCardData(
                    commander_rank=int(row["commander_rank"]),
                    commander=row["commander"],
                    commander_slug=row["commander_slug"],
                    commander_decks=parse_optional_int(row.get("commander_decks")),
                    card=row["card"],
                    section=row.get("section") or None,
                    included_decks=int(row["included_decks"]),
                    eligible_decks=parse_optional_int(row.get("eligible_decks")),
                    inclusion=parse_optional_float(row.get("inclusion_percent")),
                    synergy=parse_optional_int(row.get("synergy_percent")),
                )
            )
    return rows


def parse_optional_int(value: str | None) -> int | None:
    if value is None or value == "":
        return None
    return int(float(value))


def parse_optional_float(value: str | None) -> float | None:
    if value is None or value == "":
        return None
    return float(value)


def parse_card_data(commander: Commander, page: str, per_commander_limit: int) -> list[RawCardData]:
    if per_commander_limit <= 0:
        return []

    gallery = extract_gallery(page)
    sections = {category["slug"]: category["label"] for category in gallery.get("categories", [])}
    rows: list[RawCardData] = []
    seen_cards: set[str] = set()
    for card in gallery["recs"]:
        name = card.get("name")
        if not name or name == commander.name or name in seen_cards:
            continue

        included = card.get("numDecks")
        eligible = card.get("potentialDecks")
        if included is None:
            continue

        included_decks = int(included)
        eligible_decks = int(eligible) if eligible is not None else None
        inclusion_percent = None
        if eligible_decks:
            inclusion_percent = round((included_decks / eligible_decks) * 100.0, 4)

        synergy = card.get("synergy")
        synergy_percent = round(float(synergy) * 100) if synergy is not None else None

        rows.append(
            RawCardData(
                commander_rank=commander.rank,
                commander=commander.name,
                commander_slug=commander.slug,
                commander_decks=commander.decks,
                card=name,
                section=sections.get(card.get("category")),
                included_decks=included_decks,
                eligible_decks=eligible_decks,
                inclusion=inclusion_percent,
                synergy=synergy_percent,
            )
        )
        seen_cards.add(name)
        if len(rows) >= per_commander_limit:
            return rows

    return rows


def scrape_card_data(
    args: argparse.Namespace,
    commanders: list[Commander],
    existing_rows: list[RawCardData] | None = None,
) -> list[RawCardData]:
    all_rows: list[RawCardData] = list(existing_rows or [])
    seen_pairs = {(row.commander_slug, row.card) for row in all_rows}
    existing_counts: dict[str, int] = {}
    for row in all_rows:
        existing_counts[row.commander_slug] = existing_counts.get(row.commander_slug, 0) + 1

    to_scrape_slugs = {
        commander.slug
        for commander in commanders
        if (
            existing_counts.get(commander.slug, 0) < args.cards_per_commander
            if args.fill_incomplete
            else existing_counts.get(commander.slug, 0) == 0
        )
    }
    if args.verbose and existing_rows:
        skipped = len(commanders) - len(to_scrape_slugs)
        print(f"resume: loaded {len(existing_rows)} existing rows; skipping {skipped} existing commanders", file=sys.stderr)

    for index, commander in enumerate(commanders, start=1):
        if commander.slug not in to_scrape_slugs:
            if args.verbose:
                print(f"{index}/{len(commanders)} {commander.name}: already have {existing_counts.get(commander.slug, 0)} cards", file=sys.stderr)
            continue
        url = f"{BASE_URL}/commanders/{commander.slug}"
        cache_path = args.cache_dir / "cards" / f"{commander.slug}.html"
        try:
            page = fetch(url, cache_path, args.refresh, args.timeout, args.min_interval, args.jitter, args.retries)
        except (HTTPError, URLError, TimeoutError) as exc:
            print(f"warning: cannot fetch {commander.name} at {url}: {exc}", file=sys.stderr)
            continue
        try:
            rows = parse_card_data(commander, page, args.cards_per_commander)
        except (ValueError, KeyError, TypeError) as exc:
            print(f"warning: cannot parse {commander.name} at {url}: {exc}", file=sys.stderr)
            continue
        if not rows:
            print(f"warning: no cards for {commander.name} at {url}", file=sys.stderr)
            continue
        if args.refresh or not cache_path.exists():
            cache_path.write_text(page, encoding="utf-8")
        added = 0
        for row in rows:
            key = (row.commander_slug, row.card)
            if key in seen_pairs:
                continue
            all_rows.append(row)
            seen_pairs.add(key)
            added += 1
        if args.verbose or index % 25 == 0:
            print(f"{index}/{len(commanders)} {commander.name}: {len(rows)} cards, +{added} new", file=sys.stderr)
    return all_rows


def write_tsv(path: Path, rows: list[RawCardData]) -> None:
    if path.parent:
        path.parent.mkdir(parents=True, exist_ok=True)
    rows = sorted(rows, key=lambda row: (row.commander_rank, row.commander, row.card))
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=TSV_FIELDS, delimiter="\t", lineterminator="\n")
        writer.writeheader()
        for row in rows:
            writer.writerow(
                {
                    "commander_rank": row.commander_rank,
                    "commander": row.commander,
                    "commander_slug": row.commander_slug,
                    "commander_decks": "" if row.commander_decks is None else row.commander_decks,
                    "card": row.card,
                    "section": "" if row.section is None else row.section,
                    "included_decks": row.included_decks,
                    "eligible_decks": "" if row.eligible_decks is None else row.eligible_decks,
                    "inclusion_percent": "" if row.inclusion is None else row.inclusion,
                    "synergy_percent": "" if row.synergy is None else row.synergy,
                }
            )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=SCRIPT_DIR / "build" / "edhrec_raw.tsv")
    parser.add_argument("--cache-dir", type=Path, default=SCRIPT_DIR / "build" / "cache")
    parser.add_argument("--limit-commanders", type=int, default=1000)
    parser.add_argument("--cards-per-commander", type=int, default=500)
    parser.add_argument("--max-commander-pages", type=int, default=20)
    parser.add_argument(
        "--min-interval",
        type=float,
        default=2.0,
        help="Minimum seconds between live EDHREC requests. Cached pages do not wait.",
    )
    parser.add_argument("--jitter", type=float, default=0.75, help="Random extra seconds added to live request spacing.")
    parser.add_argument("--retries", type=int, default=3)
    parser.add_argument("--timeout", type=int, default=30)
    parser.add_argument("--refresh", action="store_true")
    parser.add_argument("--no-resume", action="store_true", help="Ignore an existing output TSV and rebuild it from scratch.")
    parser.add_argument(
        "--fill-incomplete",
        action="store_true",
        help="When resuming, re-scrape commanders that have fewer than --cards-per-commander rows. By default any existing commander is skipped.",
    )
    parser.add_argument("--verbose", action="store_true")
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    commanders = scrape_commanders(args)
    if not commanders:
        raise SystemExit("Found no EDHREC commanders. Raw TSV left unchanged.")
    if len(commanders) < args.limit_commanders:
        print(f"warning: found {len(commanders)} of {args.limit_commanders} requested commanders", file=sys.stderr)
    existing_rows = [] if args.no_resume or args.refresh else read_existing_rows(args.output)
    rows = scrape_card_data(args, commanders, existing_rows)
    if not rows:
        raise SystemExit("Found no EDHREC card data. Raw TSV left unchanged.")
    write_tsv(args.output, rows)
    print(f"Wrote raw TSV: {args.output} ({len(rows)} rows)", file=sys.stderr)


if __name__ == "__main__":
    main()
