#!/usr/bin/env python3
"""Writes OUT/java/compat.txt from the sources that were compiled: which of Android's changes in behaviour an app gets.
Lines of "id target": the lowest target SDK that has the change, 0 for every app, or - for no app unless someone turns it on.

    compat.py OUT       after art/corelib.py and framework.py"""
import re, sys
from pathlib import Path

JAVA = Path(sys.argv[1]).resolve() / "java"
SDK = {"BASE": 1, "BASE_1_1": 2, "CUPCAKE": 3, "DONUT": 4, "ECLAIR": 5, "FROYO": 8, "GINGERBREAD": 9, "HONEYCOMB": 11, "ICE_CREAM_SANDWICH": 14, "JELLY_BEAN": 16, "JELLY_BEAN_MR1": 17,
       "JELLY_BEAN_MR2": 18, "KITKAT": 19, "KITKAT_WATCH": 20, "LOLLIPOP": 21, "L": 21, "LOLLIPOP_MR1": 22, "M": 23, "N": 24, "N_MR1": 25, "O": 26, "O_MR1": 27, "P": 28,
       "Q": 29, "R": 30, "S": 31, "S_V2": 32, "TIRAMISU": 33, "UPSIDE_DOWN_CAKE": 34, "VANILLA_ICE_CREAM": 35, "BAKLAVA": 36, "CINNAMON_BUN": 37, "CUR_DEVELOPMENT": 10000}
ANNOTATED = re.compile(r"@ChangeId\b(.{0,1500}?)=\s*(\d+)L?\s*;", re.S)


def target(text, plus):
    word = re.search(r"targetSdkVersion\s*=\s*([\w.]+)", text)[1].rpartition(".")[2]
    return (int(word) if word.isdigit() else SDK[word]) + plus


def main():
    files = dict.fromkeys(line.strip('"') for listing in (JAVA / "sources.txt", JAVA / "framework/sources.txt") for line in listing.read_text().splitlines())
    changes = {}
    for file in files:
        text = Path(file).read_text(errors="replace")
        for notes, number in ANNOTATED.findall(text) if "@ChangeId" in text else ():
            if "@Disabled" in notes:
                changes[int(number)] = "-"
            elif "@EnabledSince" in notes:
                changes[int(number)] = target(notes, 0)
            elif "@EnabledAfter" in notes:
                changes[int(number)] = target(notes, 1)
            else:
                changes[int(number)] = 0
    (JAVA / "compat.txt").write_text("".join(f"{number} {to}\n" for number, to in sorted(changes.items())))
    print(len(changes), "changes,", sum(to == "-" for to in changes.values()), "off")


main()
