#!/usr/bin/env python3
"""PiMaps: translation check for the PiMaps strings (android/app/src/main/res/values*/strings_pimaps.xml).

For every language file it reports, as errors:
- strings or plurals missing, or extra (not in values/ or marked translatable="false" there);
- placeholders (%1$s, %2$d, %d...) different from English;
- a different number of \\n line breaks, or real line breaks inside a string (Android turns them into spaces);
- protected names (PiMaps, TomTom, Google, OpenStreetMap, CoMaps, Android Auto) present in English but missing;
- plurals without the quantities that language needs (CLDR categories used by Android);
- apostrophes or double quotes that Android would read as unescaped.
Exit code 1 when anything is wrong. Run: python3 tools/pimaps/check_translations.py
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

RES = os.path.join(os.path.dirname(__file__), "..", "..", "android", "app", "src", "main", "res")
BASE = os.path.join(RES, "values", "strings_pimaps.xml")
LANGS = ["it", "de", "fr", "es", "pt-rBR", "nl", "pl", "ru", "uk", "tr", "ar", "zh", "ja"]
PLURALS = {
    "ru": {"one", "few", "many", "other"},
    "uk": {"one", "few", "many", "other"},
    "pl": {"one", "few", "many", "other"},
    "ar": {"zero", "one", "two", "few", "many", "other"},
    "ja": {"other"},
    "zh": {"other"},
}
NAMES = ["PiMaps", "TomTom", "Google", "OpenStreetMap", "CoMaps", "Android Auto"]
PH = re.compile(r"%(?:\d+\$)?[sdf]")


def raw_text(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def load(path):
    text = raw_text(path)
    root = ET.fromstring(text)
    strings, plurals, untranslatable = {}, {}, set()
    for el in root:
        name = el.get("name")
        if el.get("translatable") == "false":
            untranslatable.add(name)
            continue
        if el.tag == "string":
            strings[name] = "".join(el.itertext())
        elif el.tag == "plurals":
            plurals[name] = {i.get("quantity"): "".join(i.itertext()) for i in el}
    raw = {m.group(1): m.group(2) for m in re.finditer(r'<string name="([^"]+)"[^>]*>(.*?)</string>', text, re.S)}
    return strings, plurals, untranslatable, raw


def unescaped(value):
    """Apostrophes or double quotes without a backslash (outside CDATA)."""
    if value.startswith("<![CDATA["):
        value = value[9:-3]
    return re.search(r"(?<!\\)['\"]", value) is not None


def main():
    base_s, base_p, untranslatable, _ = load(BASE)
    errors = []
    for lang in LANGS:
        path = os.path.join(RES, "values-" + lang, "strings_pimaps.xml")
        if not os.path.exists(path):
            errors.append(f"{lang}: file missing")
            continue
        s, p, _, raw = load(path)
        for k in base_s:
            if k not in s:
                errors.append(f"{lang}: missing string {k}")
        for k in base_p:
            if k not in p:
                errors.append(f"{lang}: missing plurals {k}")
        for k in list(s) + list(p):
            if k in untranslatable:
                errors.append(f"{lang}: {k} is translatable=\"false\" in values/, remove it")
            elif k not in base_s and k not in base_p:
                errors.append(f"{lang}: extra {k}")
        for k, en in base_s.items():
            if k not in s:
                continue
            tr = s[k]
            if sorted(PH.findall(en)) != sorted(PH.findall(tr)):
                errors.append(f"{lang}: {k} placeholders {PH.findall(tr)} != {PH.findall(en)}")
            if en.count("\\n") != tr.count("\\n"):
                errors.append(f"{lang}: {k} has {tr.count(chr(92) + 'n')} \\n, English {en.count(chr(92) + 'n')}")
            if "\n" in tr:
                errors.append(f"{lang}: {k} contains a real line break")
            for n in NAMES:
                if n in en and n not in tr:
                    errors.append(f"{lang}: {k} lost the name {n}")
            if k in raw and unescaped(raw[k]):
                errors.append(f"{lang}: {k} has an unescaped ' or \"")
            if len(tr) > max(40, int(len(en) * 1.8)):
                errors.append(f"{lang}: {k} is much longer than English ({len(tr)} vs {len(en)})")
        need = PLURALS.get(lang, {"one", "other"})
        for k, items in p.items():
            if k not in base_p:
                continue
            missing = need - set(items)
            if missing:
                errors.append(f"{lang}: plurals {k} lacks {sorted(missing)}")
            en_ph = PH.findall(base_p[k]["other"])
            for q, v in items.items():
                if sorted(PH.findall(v)) != sorted(en_ph):
                    errors.append(f"{lang}: plurals {k}/{q} placeholders {PH.findall(v)} != {en_ph}")
        print(f"{lang}: {len(s)} strings, {len(p)} plurals")
    for e in errors:
        print("ERROR " + e)
    print(f"{len(errors)} problems")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
