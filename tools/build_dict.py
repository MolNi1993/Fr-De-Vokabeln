#!/usr/bin/env python3
"""Baut das eingebettete Woerterbuch dict.db fuer die App (Franzoesisch -> Deutsch).

Quellen (alle frei lizenziert):
  - Wiktionary (deutsche Ausgabe, via kaikki.org/wiktextract), CC BY-SA
      * franzoesische Eintraege mit deutschen Bedeutungen/Uebersetzungen
      * deutsche Eintraege mit franzoesischen Uebersetzungen (umgekehrt)
      * deutsche Wortformen -> Wortliste fuer die Tippfehler-Erkennung
  - Wiktionary (franzoesische Ausgabe, via kaikki.org), CC BY-SA: Traductions -> Allemand
  - FreeDict fra-deu / deu-fra (TEI), GPL/CC BY-SA
  - OpenThesaurus (deutsche Synonyme), LGPL

Aufruf: build_dict.py <datenordner> <ausgabe.db>
"""
import gzip
import os
import re
import sqlite3
import sys
import unicodedata
from collections import defaultdict

import orjson
from lxml import etree

DATA, OUT = sys.argv[1], sys.argv[2]

# ---------------------------------------------------------------- Normalisierung
# MUSS identisch zu core/Norm.kt sein.
ARTICLES = {"der", "die", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "eines"}
PLACEHOLDERS = {"etw", "etwas", "jmd", "jmdn", "jmdm", "jmds", "jds", "jdn", "jdm", "jd", "jemand",
                "jemanden", "jemandem", "jemandes", "adj", "adjektiv"}
PUNCT_RE = re.compile(r"[.,;:!?\"„“”«»‚‘’'`´()\[\]{}<>/\\…+*=_|–—·•]")
HYPHEN_IN_WORD = re.compile(r"(?<=\w)-(?=\w)")


def fold_token(t):
    t = t.lower().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
    t = unicodedata.normalize("NFD", t)
    t = "".join(c for c in t if unicodedata.category(c) != "Mn")
    return "".join(c for c in t if ("a" <= c <= "z") or ("0" <= c <= "9"))


def de_tokens(s):
    s = HYPHEN_IN_WORD.sub("", s)
    s = PUNCT_RE.sub(" ", s).replace("-", " ")
    out = []
    for raw in s.split():
        f = fold_token(raw)
        if f:
            out.append(f)
    return out


def syn_key(s):
    toks = [t for t in de_tokens(s) if t not in ARTICLES and t not in PLACEHOLDERS and t != "sich"]
    return " ".join(toks)


APOS = str.maketrans({"’": "'", "‘": "'", "`": "'", "´": "'", "ʼ": "'"})


def fr_key(s):
    s = s.translate(APOS).lower()
    s = re.sub(r"\s+", " ", s).strip()
    s = s.strip(" .,;:!?\"«»")
    return s


def fr_fold(s):
    s = unicodedata.normalize("NFD", fr_key(s))
    return "".join(c for c in s if unicodedata.category(c) != "Mn")


LABEL_RE = re.compile(r"\([^)]*\)|\[[^\]]*\]|\{[^}]*\}")


def clean_de(s):
    s = LABEL_RE.sub(" ", s)
    s = s.replace("…", " ").replace("...", " ")
    s = re.sub(r"\s+", " ", s).strip(" ,;:.!?-–—'\"")
    if not s or len(s) > 70:
        return None
    if len(s.split()) > 7:
        return None
    if any(ch.isdigit() for ch in s) and len(s) < 3:
        return None
    return s


def split_gloss(g):
    """Bedeutungsangabe 'einzäunen, umzäunen; abschließen' -> kurze Einzelausdruecke."""
    parts = re.split(r"[;,]", LABEL_RE.sub(" ", g))
    res = []
    for p in parts:
        p = p.strip()
        if p and len(p.split()) <= 4:
            c = clean_de(p)
            if c:
                res.append(c)
    return res


GENDER = {"masculine": "m", "feminine": "f", "neuter": "n"}

# ---------------------------------------------------------------- Sammeln
pairs = defaultdict(lambda: defaultdict(lambda: [0.0, "", ""]))  # fr -> de -> [score, gender, sense]
fr_forms = {}  # Wortform -> Lemma
de_words = set()
de_gender = {}


def add(fr, de, w, gender="", sense=""):
    if not fr or not de:
        return
    k = fr_key(fr)
    if not k or len(k) > 80:
        return
    c = clean_de(de)
    if not c:
        return
    e = pairs[k][c]
    e[0] += w
    if gender and not e[1]:
        e[1] = gender
    if sense and not e[2]:
        e[2] = sense[:120]


def gender_of(tags):
    for t in tags or []:
        if t in GENDER:
            return GENDER[t]
    return ""


def add_de_word(w):
    for t in de_tokens(w):
        if len(t) >= 2:
            de_words.add(t)


SKIP_POS_WORDLIST = {"name", "character", "symbol", "abbrev", "phrase", "proverb"}

print("de-extract ...", flush=True)
n = 0
with gzip.open(os.path.join(DATA, "de-extract.jsonl.gz"), "rb") as f:
    for line in f:
        n += 1
        if n % 200000 == 0:
            print("  ", n, flush=True)
        d = orjson.loads(line)
        lc = d.get("lang_code")
        word = d.get("word") or ""
        if lc == "fr":
            got = False
            for t in d.get("translations", []):
                if t.get("lang_code") == "de" and t.get("word"):
                    add(word, t["word"], 3.0, gender_of(t.get("tags")), t.get("sense", ""))
                    got = True
            if not got:
                for s in d.get("senses", []):
                    for g in s.get("glosses", []):
                        for p in split_gloss(g):
                            add(word, p, 1.5, "", g)
            for s in d.get("senses", []):
                for fo in s.get("form_of", []) or []:
                    if fo.get("word"):
                        fr_forms.setdefault(fr_key(word), fr_key(fo["word"]))
        elif lc == "de":
            pos = d.get("pos", "")
            g = gender_of(d.get("tags"))
            if pos not in SKIP_POS_WORDLIST:
                add_de_word(word)
                for fo in d.get("forms", []) or []:
                    form = fo.get("form")
                    if form and len(form) < 40:
                        add_de_word(form)
            if g and word not in de_gender:
                de_gender[word] = g
            for t in d.get("translations", []):
                if t.get("lang_code") == "fr" and t.get("word"):
                    add(t["word"], word, 1.0, g, t.get("sense", ""))
print("  de lines", n, "pairs", len(pairs), "de words", len(de_words), flush=True)

print("fr-extract ...", flush=True)
n = 0
with gzip.open(os.path.join(DATA, "fr-extract.jsonl.gz"), "rb") as f:
    for line in f:
        n += 1
        if n % 500000 == 0:
            print("  ", n, flush=True)
        has_de = b'"lang_code": "de"' in line
        has_form = b'"form_of"' in line
        if not has_de and not has_form:
            continue
        d = orjson.loads(line)
        if d.get("lang_code") != "fr":
            continue
        word = d.get("word") or ""
        for t in d.get("translations", []):
            if t.get("lang_code") == "de" and t.get("word"):
                add(word, t["word"], 3.0, gender_of(t.get("tags")), t.get("sense", ""))
        for s in d.get("senses", []):
            for fo in s.get("form_of", []) or []:
                if fo.get("word"):
                    fr_forms.setdefault(fr_key(word), fr_key(fo["word"]))
print("  fr lines", n, "pairs", len(pairs), flush=True)

print("FreeDict ...", flush=True)
TEI = "{http://www.tei-c.org/ns/1.0}"


def tei_entries(path):
    for _, el in etree.iterparse(path, tag=TEI + "entry"):
        orths = [o.text for o in el.iter(TEI + "orth") if o.text]
        quotes = []
        for cit in el.iter(TEI + "cit"):
            if cit.get("type") == "trans":
                quotes += [q.text for q in cit.iter(TEI + "quote") if q.text]
        gen = ""
        for gg in el.iter(TEI + "gen"):
            gen = {"masc": "m", "fem": "f", "neut": "n"}.get((gg.text or "").strip(), "")
            break
        yield orths, quotes, gen
        el.clear()


for orths, quotes, gen in tei_entries(os.path.join(DATA, "fd/fra-deu/fra-deu.tei")):
    for o in orths:
        for q in quotes:
            add(o, q, 2.0)
for orths, quotes, gen in tei_entries(os.path.join(DATA, "fd/deu-fra/deu-fra.tei")):
    for o in orths:
        add_de_word(o)
        for q in quotes:
            add(q, o, 0.8, gen)
print("  pairs", len(pairs), flush=True)

# Genus fuer deutsche Nomen nachtragen
for fr, m in pairs.items():
    for de, e in m.items():
        if not e[1] and de in de_gender:
            e[1] = de_gender[de]

print("OpenThesaurus ...", flush=True)
synsets = []
with open(os.path.join(DATA, "ot/openthesaurus.txt"), encoding="utf-8") as f:
    for line in f:
        if line.startswith("#"):
            continue
        terms = set()
        for t in line.strip().split(";"):
            k = syn_key(t)
            if k and len(k) >= 3 and len(k.split()) <= 5:
                terms.add(k)
        for t in line.strip().split(";"):
            add_de_word(LABEL_RE.sub(" ", t))
        if len(terms) >= 2:
            synsets.append(terms)
print("  synsets", len(synsets), flush=True)

# ---------------------------------------------------------------- Schreiben
if os.path.exists(OUT):
    os.remove(OUT)
db = sqlite3.connect(OUT)
db.execute("PRAGMA page_size=4096")
db.executescript("""
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT);
CREATE TABLE fr(id INTEGER PRIMARY KEY, w TEXT NOT NULL, wf TEXT NOT NULL);
CREATE TABLE tr(fr_id INTEGER NOT NULL, de TEXT NOT NULL, g TEXT, sense TEXT, score REAL);
CREATE TABLE frform(form TEXT PRIMARY KEY, lemma TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE dew(w TEXT PRIMARY KEY) WITHOUT ROWID;
CREATE TABLE syn(w TEXT NOT NULL, s INTEGER NOT NULL);
""")
MAX_TR = 30
fr_id = 0
rows_fr, rows_tr = [], []
for fr in sorted(pairs):
    m = pairs[fr]
    items = sorted(m.items(), key=lambda kv: (-kv[1][0], len(kv[0])))
    strong = sum(1 for _, e in items if e[0] >= 1.5)
    if strong >= 4:
        # nur umgekehrt gefundene Paare (Deutsch->Franzoesisch) sind oft ungenau: weglassen, wenn genug sichere da sind
        items = [kv for kv in items if kv[1][0] >= 1.5]
    items = items[:MAX_TR]
    for de, _ in items:
        add_de_word(de)
    fr_id += 1
    rows_fr.append((fr_id, fr, fr_fold(fr)))
    for de, (sc, g, sense) in items:
        rows_tr.append((fr_id, de, g or None, sense or None, round(sc, 2)))
db.executemany("INSERT INTO fr VALUES(?,?,?)", rows_fr)
db.executemany("INSERT INTO tr VALUES(?,?,?,?,?)", rows_tr)
db.executemany("INSERT OR IGNORE INTO frform VALUES(?,?)",
               [(k, v) for k, v in fr_forms.items() if k != v and k not in pairs])
db.executemany("INSERT OR IGNORE INTO dew VALUES(?)", ((w,) for w in sorted(de_words)))
db.executemany("INSERT INTO syn VALUES(?,?)", ((t, i) for i, terms in enumerate(synsets) for t in terms))
db.executescript("""
CREATE INDEX fr_w ON fr(w);
CREATE INDEX fr_wf ON fr(wf);
CREATE INDEX tr_fr ON tr(fr_id);
CREATE INDEX syn_w ON syn(w);
""")
db.executemany("INSERT INTO meta VALUES(?,?)", [
    ("version", "1"),
    ("fr_count", str(len(rows_fr))),
    ("tr_count", str(len(rows_tr))),
    ("de_words", str(len(de_words))),
    ("synsets", str(len(synsets))),
    ("sources", "Wiktionary (de, fr) via kaikki.org 2026-10-30; FreeDict fra-deu/deu-fra 2025.11.23; OpenThesaurus 2026-11-23"),
])
db.commit()
db.execute("VACUUM")
db.close()
print("fertig:", OUT, os.path.getsize(OUT) // (1024 * 1024), "MB; fr", len(rows_fr), "tr", len(rows_tr),
      "dew", len(de_words), "syn", len(synsets))
