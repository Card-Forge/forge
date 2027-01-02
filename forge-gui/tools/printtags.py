#!/usr/bin/env python3
"""Rewrites res/blockdata/printtags.txt, which tags editions and prints, from Scryfall's bulk card data.

Each tag in RULES gets a [Tag] section. A line holds an edition code alone when every print of the
edition has the tag, or the code followed by the collector numbers of the tagged prints.

Usage: python printtags.py [--bulk default-cards.jsonl.gz]
Without --bulk the current Default Cards file is downloaded from Scryfall.
"""
import argparse
import gzip
import json
import os
import re
import shutil
import sys
import tempfile
import urllib.request

TOOLS_DIR = os.path.dirname(os.path.abspath(__file__))
RES_DIR = os.path.join(TOOLS_DIR, "..", "res")
EDITIONS_DIR = os.path.join(RES_DIR, "editions")
TAGS_FILE = os.path.join(RES_DIR, "blockdata", "printtags.txt")
TAG_GROUPS_FILE = os.path.join(RES_DIR, "blockdata", "printtag_groups.txt")
USER_AGENT = "Forge-printtags/1.0"


def is_funny(card):
    """Un-cards and playtest cards. The Commander check keeps legal cards out, such as an acorn Counterspell or the
    eternal-legal Attractions and sticker sheets."""
    marked = (card.get("set_type") == "funny" or card.get("border_color") == "silver"
              or card.get("security_stamp") == "acorn" or "playtest" in card.get("promo_types", []))
    return marked and card.get("legalities", {}).get("commander") == "not_legal"


# To add a tag, add its name and a test on a Scryfall card object, such as
#     "Playtest": lambda card: "playtest" in card.get("promo_types", []),
# Forge then offers it in the Excluded Sets settings, named by an lblTag<Name> key in en-US.properties.
# Sets not yet released can be tagged by hand with Tags=<Name> in their edition file.
RULES = {
    "UniversesBeyond": lambda card: bool({"universesbeyond", "godzillaseries"} & set(card.get("promo_types", []))),
    "Digital": lambda card: card.get("digital", False),
    "Funny": is_funny,
    # Default Cards holds a print in another language only when it was not printed in English
    "NonEnglish": lambda card: card.get("lang", "en") != "en",
    # Future Sight's future-shifted frame, which the mobile card art crop reads
    "FutureShifted": lambda card: card.get("frame") == "future",
    "Acorn": lambda card: card.get("security_stamp") == "acorn",
    "Playtest": lambda card: "playtest" in card.get("promo_types", []),
    "FullArt": lambda card: card.get("full_art", False),
    "Showcase": lambda card: "showcase" in card.get("frame_effects", []),
    "ExtendedArt": lambda card: "extendedart" in card.get("frame_effects", []),
    "RetroFrame": lambda card: card.get("frame") in ["1993", "1997"],
    "Promo": lambda card: card.get("promo", False),
    "Boosterfun": lambda card: "boosterfun" in card.get("promo_types", []),
    "Textless": lambda card: card.get("textless", False),
}

# Tags Scryfall cannot give, taken from a section of the edition files
SECTION_RULES = {
    "Rebalanced": "rebalanced",  # Scryfall no longer lists Alchemy rebalances
}

# Tags Scryfall cannot give and no edition section holds, kept here by hand: the numbers each edition lists
MANUAL_RULES = {
    "ClassicCrop": {"AFR": "350..358"},  # the showcase full art lands, cropped as in the classic module
}

GROUPS = {
    "Category": ["UniversesBeyond", "Digital", "Funny", "NonEnglish", "Rebalanced"],
    "Frame": ["RetroFrame", "FutureShifted"],
    "Printing": ["FullArt", "ExtendedArt",  "Textless", "Showcase", "Promo", "Boosterfun", "Acorn", "Playtest"],
    "BorderColor": lambda tag_name: tag_name.startswith("BorderColor:"),
    "Watermark": lambda tag_name: tag_name.startswith("Watermark:"),
    "Other": ["ClassicCrop"]
}

GROUPING = {
    "BorderColor": lambda card: card.get("border_color") if card.get("border_color") != "black" else None,
    "Watermark": lambda card: card.get("watermark", None)
}

# Sections holding card entries, as in CardEdition.EditionSectionWithCollectorNumbers
CARD_SECTIONS = {"cards", "special slot", "precon product", "borderless", "etched", "showcase", "full art",
                 "extended art", "alternate art", "retro frame", "buy a box", "promo", "prerelease promo",
                 "bundle", "box topper", "jumpstart", "rebalanced", "eternal", "conjured", "scheme", "printsheets"}
# CardEdition.Reader.CARD_PATTERN
CARD_PATTERN = re.compile(r"(^(.?[0-9A-Z-]+\S*[A-Z]*)\s)?(([SCURML])\s)?([^@$]+)( @([^$]*))?( \$\{(.+)\})?$")
# Below this share of entries found on Scryfall the download is assumed broken and nothing is written
MIN_MATCHED = 0.95


def read_editions():
    editions = []
    for file_name in sorted(os.listdir(EDITIONS_DIR)):
        if not file_name.endswith(".txt"):
            continue
        metadata, numbers, section_numbers, section = {}, [], {}, None
        with open(os.path.join(EDITIONS_DIR, file_name), encoding="utf-8") as f:
            for raw in f:
                line = raw.strip()
                if not line or line.startswith("#"):
                    continue
                header = re.match(r"^\[(.+)\]$", line)
                if header:
                    section = header.group(1).lower()
                elif section == "metadata":
                    key, _, value = line.partition("=")
                    metadata[key.strip()] = value.strip()
                elif section in CARD_SECTIONS:
                    entry = CARD_PATTERN.match(line)
                    if entry and entry.group(2):
                        if entry.group(2) not in numbers:
                            numbers.append(entry.group(2))
                        section_numbers.setdefault(section, []).append(entry.group(2))
        if "Code" in metadata:
            editions.append((metadata, numbers, section_numbers))
    return sorted(editions, key=lambda edition: edition[0]["Code"].lower())


def scryfall_key(metadata, number):
    """The set and number Forge asks Scryfall for, as in ImageUtil.getScryfallDownloadUrl."""
    code = metadata.get("ScryfallCode", metadata["Code"]).lower()
    for prefix in ("OHOP", "OPCA", "OPC2"):
        if number.startswith(prefix):
            code, number = prefix.lower(), number[len(prefix):]
    if re.match(r"^F\d+[a-z]?$", number):
        number = number[1:]
    return code, number.rstrip("☇")


def with_ranges(numbers):
    """Writes runs of consecutive plain numbers as first..last. Hyphens already appear in numbers such as 2025-1."""

    def plain(n):
        return n.isdigit() and str(int(n)) == n

    out, i = [], 0
    while i < len(numbers):
        j = i
        while plain(numbers[i]) and j + 1 < len(numbers) and plain(numbers[j + 1]) \
                and int(numbers[j + 1]) == int(numbers[j]) + 1:
            j += 1
        if j - i >= 2:
            out.append(f"{numbers[i]}..{numbers[j]}")
        else:
            out.extend(numbers[i:j + 1])
        i = j + 1
    return out


def download_bulk():
    request = urllib.request.Request("https://api.scryfall.com/bulk-data",
                                     headers={"User-Agent": USER_AGENT, "Accept": "application/json"})
    with urllib.request.urlopen(request) as response:
        index = json.load(response)
    url = next(d["jsonl_download_uri"] for d in index["data"] if d["type"] == "default_cards")
    path = os.path.join(tempfile.gettempdir(), "scryfall-default-cards.jsonl.gz")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request) as response, open(path, "wb") as out:
        shutil.copyfileobj(response, out)
    return path


def read_scryfall(path, wanted):
    """Maps each wanted (set, number) found on Scryfall to the tags RULES give its card, and lists the basic lands."""
    tags, basics, group = {}, set(), set()
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            card = json.loads(line)
            key = (card["set"], card["collector_number"])
            if key in wanted:
                tags[key] = {tag for tag, rule in RULES.items() if rule(card)}
                if "Basic Land" in card.get("type_line", ""):
                    basics.add(key)
                for attribute, rule in GROUPING.items():
                    result = rule(card)
                    if result:
                        result = attribute + ":" + result.capitalize()
                        tags[key].add(result)
                        group.add(result)
    return tags, basics, group


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--bulk", help="a Scryfall Default Cards .jsonl.gz file to use instead of downloading one")
    args = parser.parse_args()
    editions = read_editions()
    wanted = {scryfall_key(metadata, number) for metadata, numbers, _ in editions for number in numbers}
    card_tags, basics, category = read_scryfall(args.bulk or download_bulk(), wanted)

    lines = {tag: [] for tag in [*RULES, *SECTION_RULES, *MANUAL_RULES, *category]}
    tag_total = {tag: 0 for tag in [*RULES, *SECTION_RULES, *MANUAL_RULES, *category]}
    total = found = 0
    unmatched = []
    for metadata, numbers, section_numbers in editions:
        code = metadata["Code"]
        prints = {}
        for number in numbers:
            key = scryfall_key(metadata, number)
            if key in card_tags:
                prints[number] = card_tags[key]
        for number in numbers:
            # Scryfall no longer lists Alchemy rebalances, which share their original's tags
            if number not in prints and number.startswith("A-") and number[2:] in prints:
                prints[number] = prints[number[2:]]
        total += len(numbers)
        found += len(prints)
        unmatched += [f"{code} {n}" for n in numbers if n not in prints]
        basic_numbers = {n for n in prints if scryfall_key(metadata, n) in basics}
        for tag in [*RULES, *category]:
            tagged = [n for n in numbers if n in prints and tag in prints[n]]
            # untagged basic lands, such as an Un-set's legal basics, still let the set be tagged as a whole
            whole = all(tag in tags or (n in basic_numbers and tag in GROUPS["Category"]) for n, tags in prints.items())
            if tagged:
                tag_total[tag] += len(tagged)
                lines[tag].append(code if whole else code + " " + " ".join(with_ranges(tagged)))
        for tag, section in SECTION_RULES.items():
            if section in section_numbers:
                lines[tag].append(code + " " + " ".join(with_ranges(section_numbers[section])))

    for tag, tagged in MANUAL_RULES.items():
        lines[tag] = [f"{code} {numbers}" for code, numbers in tagged.items()]

    print(f"{found} of {total} edition entries found on Scryfall")
    for tag, tag_lines in tag_total.items():
        print(f"{tag}: {tag_lines} cards found")
    if total == 0 or found / total < MIN_MATCHED:
        sys.exit("Too few entries found, leaving the tag file unchanged")
    with open(TAGS_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write(
            "# Generated by forge-gui/tools/printtags.py from Scryfall and the edition files. Do not edit by hand.\n")
        for tag, tag_lines in lines.items():
            f.write(f"[{tag}]\n" + "".join(line + "\n" for line in tag_lines))
            print(f"{tag}: {len(tag_lines)} editions")
    with open(TAG_GROUPS_FILE, "w", encoding="utf-8", newline="\n") as f:
        f.write(
            "# Generated by forge-gui/tools/printtags.py from Scryfall and the edition files. Do not edit by hand.\n")
        for group, grouping in GROUPS.items():
            if callable(grouping):
                categories = [c for c in category if grouping(c)]
            else:
                categories = grouping
            f.write(f"[{group}]\n" + "".join(tag + "\n" for tag in categories))
    print(f"Not found on Scryfall ({len(unmatched)}): " + ", ".join(unmatched))


if __name__ == "__main__":
    main()
