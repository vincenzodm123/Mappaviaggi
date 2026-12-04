"""Prepara i confini delle regioni (Natural Earth admin-1, pubblico dominio) per l'app.

- Dove gli stati sono divisi in province/dipartimenti con un campo "region"
  (es. Italia, Francia, Spagna), le unisce in regioni.
- Semplifica le forme e arrotonda le coordinate per tenere il file piccolo.
Uscita: JSON compatto {"r": [{"a": "ITA", "n": "Piemonte", "g": [[lon,lat,lon,lat,...], ...]}]}
"""
import json
import sys
from collections import defaultdict

from shapely.geometry import shape, Polygon, MultiPolygon
from shapely.ops import unary_union

src, dst = sys.argv[1], sys.argv[2]
feats = json.load(open(src, encoding="utf-8"))["features"]

by_country = defaultdict(list)
for f in feats:
    p = f.get("properties") or {}
    a3 = p.get("adm0_a3") or p.get("ADM0_A3") or ""
    if not a3 or not f.get("geometry"):
        continue
    by_country[a3].append(f)

def region_name(p):
    return (p.get("name_it") or p.get("name") or "").strip()

out = []
for a3, fs in by_country.items():
    regions = [(f["properties"].get("region") or "").strip() for f in fs]
    filled = [r for r in regions if r]
    distinct = len(set(filled))
    use_region = len(fs) > 40 and len(filled) >= 0.8 * len(fs) and 5 <= distinct <= 30
    groups = defaultdict(list)
    for f in fs:
        p = f["properties"]
        key = (p.get("region") or "").strip() if use_region else region_name(p)
        if not key:
            key = region_name(p)
        if not key:
            continue
        try:
            groups[key].append(shape(f["geometry"]).buffer(0))
        except Exception:
            pass
    for name, geoms in groups.items():
        try:
            g = unary_union(geoms).simplify(0.01, preserve_topology=True)
        except Exception:
            continue
        polys = [g] if isinstance(g, Polygon) else list(getattr(g, "geoms", []))
        rings = []
        for poly in polys:
            if not isinstance(poly, Polygon) or poly.is_empty:
                continue
            for ring in [poly.exterior] + list(poly.interiors):
                flat = []
                for x, y in ring.coords:
                    flat += [round(x, 3), round(y, 3)]
                if len(flat) >= 8:
                    rings.append(flat)
        name = {"Apulia": "Puglia", "Sicily": "Sicilia"}.get(name, name)
        if rings:
            out.append({"a": a3, "n": name, "g": rings})

json.dump({"r": out}, open(dst, "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
print("regioni:", len(out), "paesi:", len(by_country))
for a3 in ("ITA", "FRA", "ESP", "DEU", "USA", "CHE"):
    names = sorted(o["n"] for o in out if o["a"] == a3)
    print(a3, len(names), ", ".join(names[:25]))
