#!/usr/bin/env python3
"""Packt dict.db fuer das Repository: gzip und Aufteilung in Teile zu je 5 MB
(app/src/main/dictdata/dict.db.gz.00, .01, ...). GitHub nimmt so grosse Einzeldateien ueber die
Web-Schnittstelle nicht an; Gradle (Aufgabe unpackDict) setzt die Teile beim Bauen wieder zu assets/dict.db zusammen.
Aufruf: python3 tools/pack_dict.py <dict.db>
"""
import gzip, os, sys

PART = 5 * 1024 * 1024
src = sys.argv[1]
out_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "dictdata")
os.makedirs(out_dir, exist_ok=True)
for f in os.listdir(out_dir):
    if f.startswith("dict.db.gz."):
        os.remove(os.path.join(out_dir, f))
with open(src, "rb") as f:
    data = gzip.compress(f.read(), compresslevel=9, mtime=0)
for i in range(0, len(data), PART):
    with open(os.path.join(out_dir, "dict.db.gz.%02d" % (i // PART)), "wb") as f:
        f.write(data[i:i + PART])
print(f"{(len(data) + PART - 1) // PART} Teile, {len(data) // (1024 * 1024)} MB gepackt; Groesse fuer assets/dict.size: {os.path.getsize(src)}")
