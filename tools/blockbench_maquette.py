#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Chaîne Blockbench des maquettes (GUIDE_STYLE §11). La source d'un modèle est son projet Blockbench
tools/maquettes/blockbench/<bloc>.bbmodel (format « Java Block/Item ») ; la maquette tools/maquettes/<bloc>.json est l'export de ce
projet par le codec Java de Blockbench, remis au format des maquettes par ce script ; multicell_models.py split et check suivent.

Ce que le codec Java de Blockbench perd ou change, et que ce script rétablit :
  - « uv »: « proj » (uv projetée, recalculée par case par split) n'existe pas dans un modèle Java. À l'import, une face sans uv
    donne un cube en « UV auto relative » (autouv 2 : Blockbench recalcule la même projection quand on déplace le cube) ; à
    l'export, toutes les uv sont écrites. Règle : **les faces d'un cube en UV auto (relative, ou simple : celle que pose
    place_cube) sont « proj »**, lue dans le .bbmodel ; un cube dont l'UV auto est coupée (uv saisies) a des uv explicites ;
  - une face active **sans texture** (exportée « #missing ») est une face omise : on ne dessine que les faces visibles ;
  - rotation de plus de 45° ou sur plusieurs axes exportée en forme d'Euler x/y/z : ramenée à « angle »/« axis » quand un seul axe
    tourne, gardée en forme d'Euler du jeu {"origin", "x", "y", "z"} quand plusieurs axes tournent (x, puis y, puis z autour des
    axes fixes : la géométrie de Blockbench, ordre ZYX) ; rotation nulle écrite pour un pivot non nul (réglage « exporter les
    pivots ») : retirée ;
  - __comment devient « credit » (rétabli ; le crédit par défaut « Made with Blockbench » est retiré) ; « format_version »,
    « textures », « texture_size », « groups » et « display » sont ajoutés (retirés : les emplacements restent les clés « #rôle ») ;
  - « when » d'un élément (états visibles) : porté par un suffixe du nom, « nom {when=2,3} » ;
  - les clés racine propres aux maquettes (block, size, particle, state, absent) sont gardées par Blockbench (champs racine non gérés) ;
    « ambientocclusion » est la case « Ambient Occlusion » du projet, écrite seulement décochée (false) : gardée si false.
Clé racine « blockbench » : {"scale": s, "offset": [x, y, z]} pour un bloc plus grand que l'espace de travail du format
(−16..32 px) : la maquette vaut s × (coordonnées Blockbench) + offset (bornes et pivots ; uv inchangées).

Commandes
  java <bloc> [--out FICHIER]
        maquette existante -> modèle Java à ouvrir dans Blockbench (défaut : build/blockbench/<bloc>.import.json) : textures
        spacecraft:block/<bloc>_<rôle> (communes : machine_*),
        faces d'un élément tout « proj » sans uv (UV auto relative), uv explicites ailleurs (une face « proj » d'un élément mixte
        reçoit sa projection locale : l'élément doit tenir dans une case).
  maquette <bloc> --export JAVA [--bbmodel PROJET] [--out FICHIER]
        export Java de Blockbench -> maquette (défauts : tools/maquettes/blockbench/<bloc>.bbmodel, tools/maquettes/<bloc>.json).
  compare-java A B
        compare deux modèles Java champ par champ (le modèle importé dans Blockbench et son export par le codec Java).
  compare A B
        compare deux maquettes élément par élément (bornes, rotations, uv, faces, émission…) puis leurs gabarits découpés par split ;
        code de sortie 1 si les gabarits diffèrent.

Usage : python -I -X utf8 tools/blockbench_maquette.py <commande> ...   Tests : python -I tools/test_blockbench_maquette.py
"""
import argparse
import json
import math
import os
import re
import sys

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(HERE)

import multicell_models as mm  # noqa: E402

MAQUETTES = os.path.join(HERE, "maquettes")
BLOCKBENCH = os.path.join(MAQUETTES, "blockbench")
BUILD = os.path.join(os.path.dirname(HERE), "build", "blockbench")      # exports et imports intermédiaires (hors dépôt)
NAMESPACE = "spacecraft"
COMMON_TEXTURES = {"panel": "machine_panel", "panel_port": "machine_panel_port", "frame": "machine_frame", "common": "machine_parts"}
# Matières communes SE (tools/block_art.py) : l'emplacement « se_<matière> » est la texture du même nom.
COMMON_TEXTURES.update({m: m for m in ("se_plate", "se_dark", "se_chrome", "se_copper", "se_hazard", "se_grate", "se_vent", "se_port")})
DEFAULT_CREDIT = "Made with Blockbench"
ROOT_KEYS = ("block", "size", "particle", "state", "absent", "ambientocclusion")   # clés racine des maquettes, gardées par
# Blockbench (« absent » : cases absentes d'une empreinte creuse, lues par multicell_models.py split, item et check)
# (« ambientocclusion » : case « Ambient Occlusion » du projet, écrite par le codec Java quand elle est décochée)
FACE_KEYS_JAVA = ("uv", "texture", "rotation", "tintindex")  # clés de face que le codec Java garde
DIRS = ("north", "south", "east", "west", "up", "down")
WHEN_RE = re.compile(r"^(.*?)\s*\{when=([^{}]*)\}$")
EPS = 1e-6


def _clean(v):
    r = round(v, 4)
    return int(r) if r == int(r) else r


def texture_path(block, role):
    return "%s:block/%s" % (NAMESPACE, COMMON_TEXTURES.get(role, "%s_%s" % (block, role)))


def _transform(maquette):
    t = maquette.get("blockbench") or {}
    return float(t.get("scale", 1.0)), [float(v) for v in t.get("offset", (0.0, 0.0, 0.0))]


# --------------------------------------------------------------------------------------
# Maquette -> modèle Java (import dans Blockbench)
# --------------------------------------------------------------------------------------
def _in_one_case(el):
    if el.get("rotation"):
        return True
    return all(int(el["from"][a] // 16) == int(math.ceil(el["to"][a] / 16.0)) - 1 for a in range(3))


def _local_proj(el, d):
    frm, to = el["from"], el["to"]
    off = [16 * int(frm[a] // 16) for a in range(3)]
    return [_clean(v) for v in mm.face_uv_proj([frm[a] - off[a] for a in range(3)], [to[a] - off[a] for a in range(3)], d)]


def cut_at_joints(el):
    """Morceaux d'un élément non tourné coupé aux plans des joints (comme split) : faces de coupe retirées, uv explicites découpées
    en fenêtres contiguës, uv « proj » gardées. Un élément qui tient dans une case est rendu tel quel."""
    if el.get("rotation") or _in_one_case(el):
        return [el]
    frm, to = el["from"], el["to"]
    ranges = [range(int(frm[a] // 16), max(int(frm[a] // 16), int(math.ceil(to[a] / 16.0)) - 1) + 1) for a in range(3)]
    pieces = []
    for i in ranges[0]:
        for j in ranges[1]:
            for k in ranges[2]:
                cell = (i, j, k)
                pf = [max(frm[a], 16 * cell[a]) for a in range(3)]
                pt = [min(to[a], 16 * cell[a] + 16) for a in range(3)]
                if any(pt[a] - pf[a] <= EPS for a in range(3)):
                    continue
                faces = {}
                for d, spec in el.get("faces", {}).items():
                    axis, sign = mm.AXIS[d]
                    if abs((pt[axis] if sign > 0 else pf[axis]) - (to[axis] if sign > 0 else frm[axis])) > EPS:
                        continue                                    # face de coupe
                    face = dict(spec)
                    uv = spec.get("uv", "proj")
                    if uv != "proj":
                        p00, p10, p01 = mm.screen_corners(frm, to, d)
                        q00, q10, q01 = mm.screen_corners(pf, pt, d)
                        es, et = mm._sub(p10, p00), mm._sub(p01, p00)
                        ws, wt = mm._dot3(es, es), mm._dot3(et, et)
                        s0, s1 = mm._dot3(mm._sub(q00, p00), es) / ws, mm._dot3(mm._sub(q10, p00), es) / ws
                        t0, t1 = mm._dot3(mm._sub(q00, p00), et) / wt, mm._dot3(mm._sub(q01, p00), et) / wt
                        face["uv"] = [_clean(v) for v in mm.window_uv(uv, spec.get("rotation", 0), s0, s1, t0, t1)]
                    faces[d] = face
                piece = {key: value for key, value in el.items() if key not in ("from", "to", "faces")}
                piece["name"] = "%s, morceau %s" % (el.get("name", "?"), mm.cell_name(cell))
                piece["from"], piece["to"] = [_clean(v) for v in pf], [_clean(v) for v in pt]
                piece["faces"] = faces
                pieces.append(piece)
    return pieces


def to_java(maquette, scale=1.0, offset=(0.0, 0.0, 0.0)):
    """Modèle Java (dict) d'une maquette, à ouvrir dans Blockbench. Un élément mixte (uv « proj » et explicites) qui franchit un
    joint est coupé au joint (cut_at_joints : mêmes gabarits après split). Erreur (ValueError) pour ce que Blockbench ne peut pas
    porter : clé de face inconnue (item_uv, cullface…)."""
    block = maquette["block"]
    roles = []
    elements = []

    def bb(p):
        return [_clean((p[a] - offset[a]) / scale) for a in range(3)]

    source = []
    for el in maquette["elements"]:
        faces = el.get("faces", {}).values()
        mixed = any(f.get("uv", "proj") == "proj" for f in faces) and any(f.get("uv", "proj") != "proj" for f in faces)
        source.extend(cut_at_joints(el) if mixed else [el])
    for index, el in enumerate(source):
        name = el.get("name", "#%d" % index)
        faces = el.get("faces", {})
        all_proj = all(f.get("uv", "proj") == "proj" for f in faces.values())
        out = {"name": name}
        if "when" in el:
            out["name"] = "%s {when=%s}" % (name, ",".join(mm.state_text(v) for v in el["when"]))
        out["from"], out["to"] = bb(el["from"]), bb(el["to"])
        if el.get("rotation"):
            rot = dict(el["rotation"])
            if "origin" not in rot:
                raise ValueError("%s : élément tourné sans « origin »" % name)
            rot["origin"] = bb(rot["origin"])
            out["rotation"] = rot
        for key in ("light_emission", "shade"):
            if key in el:
                out[key] = el[key]
        jfaces = {}
        for d, spec in faces.items():
            unknown = sorted(k for k in spec if k not in FACE_KEYS_JAVA)
            if unknown:
                raise ValueError("%s/%s : clé(s) de face que Blockbench ne garde pas : %s" % (name, d, ", ".join(unknown)))
            role = spec["texture"].lstrip("#")
            if role not in roles:
                roles.append(role)
            f = {"texture": spec["texture"]}
            uv = spec.get("uv", "proj")
            if uv != "proj":
                f["uv"] = list(uv)
            elif not all_proj:
                if not _in_one_case(el):
                    raise ValueError("%s/%s : face « proj » d'un élément mixte qui franchit un joint : couper l'élément" % (name, d))
                f["uv"] = _local_proj(el, d)
            for key in ("rotation", "tintindex"):
                if key in spec:
                    f[key] = spec[key]
            jfaces[d] = f
        out["faces"] = jfaces
        elements.append(out)
    model = {"__comment": maquette.get("__comment", "")}
    model["textures"] = {role: texture_path(block, role) for role in roles}
    for key in ROOT_KEYS:
        if key in maquette:
            model[key] = maquette[key]
    if scale != 1.0 or any(offset):
        model["blockbench"] = {"scale": _clean(scale), "offset": [_clean(v) for v in offset]}
    model["elements"] = elements
    return model


# --------------------------------------------------------------------------------------
# Export Java de Blockbench (+ projet .bbmodel) -> maquette
# --------------------------------------------------------------------------------------
def _bb_cubes(project):
    """Cubes du projet dans l'ordre de l'export Java (parcours de l'arbre), sans ceux que le codec n'exporte pas (export faux,
    aucune face active)."""
    by_uuid = {e["uuid"]: e for e in project.get("elements", []) if e.get("type", "cube") == "cube"}
    order = []

    def walk(nodes):
        for node in nodes:
            if isinstance(node, str):
                if node in by_uuid:
                    order.append(by_uuid[node])
            elif isinstance(node, dict):
                walk(node.get("children", []))

    walk(project.get("outliner", []))
    out = []
    for e in order:
        if e.get("export") is False:
            continue
        if not any(f.get("texture") is not None for f in e.get("faces", {}).values()):
            continue
        out.append(e)
    return out


def _normalize_rotation(rot, name):
    """Rotation de l'export ramenée à la forme des maquettes : None si nulle (sans rescale) ; « angle »/« axis » si un seul axe
    tourne (forme d'Euler de Blockbench au-delà de 45°) ; forme d'Euler du jeu {"origin", "x", "y", "z"} si plusieurs axes
    tournent (segment de cloche incliné : x, puis y, puis z autour des axes fixes, voir mm.rotation_steps). « rescale » gardé.
    Comme le jeu, la forme d'Euler n'est lue que sans « axis » ni « angle » ; une forme incomplète (« axis » sans « angle » ou
    l'inverse, aucun axe, pas d'« origin ») lève ValueError, même à angle nul."""
    if not rot:
        return None
    rot = dict(rot)
    if "origin" not in rot:
        raise ValueError("%s : rotation sans « origin » (le jeu l'exige) : %r" % (name, rot))
    if ("axis" in rot) != ("angle" in rot) or not ("axis" in rot or any(k in rot for k in mm.EULER_AXES)):
        raise ValueError("%s : rotation sans « axis »/« angle » ni « x »/« y »/« z » : %r" % (name, rot))
    if "axis" not in rot:
        angles = {k: float(rot.pop(k, 0) or 0) for k in mm.EULER_AXES}
        turning = [k for k, v in angles.items() if abs(v) > EPS]
        if len(turning) > 1:
            out = {"origin": rot["origin"]}
            out.update((k, _clean(angles[k])) for k in mm.EULER_AXES)
            if rot.get("rescale"):
                out["rescale"] = True
            return out
        if turning:
            rot["axis"], rot["angle"] = turning[0], _clean(angles[turning[0]])
        else:
            rot["axis"], rot["angle"] = "y", 0
    if abs(float(rot["angle"])) <= EPS and not rot.get("rescale"):
        return None
    out = {"origin": rot["origin"], "axis": rot["axis"], "angle": _clean(float(rot["angle"]))}
    if rot.get("rescale"):
        out["rescale"] = True
    return out


def _parse_when(text):
    values = []
    for part in text.split(","):
        part = part.strip()
        try:
            values.append(json.loads(part))
        except ValueError:
            values.append(part)
    return values


def from_java(model, project=None):
    """Maquette (dict) d'un export Java de Blockbench ; {@code project} : le .bbmodel du même état (UV auto relative des cubes ->
    faces « proj »). Sans projet, toutes les uv restent explicites."""
    missing = [k for k in ("block", "size") if k not in model]
    if missing:
        raise ValueError("export sans les clés de maquette %s : le projet doit les garder (champs racine)" % ", ".join(missing))
    scale, offset = _transform(model)
    cubes = _bb_cubes(project) if project is not None else None
    elements = model.get("elements", [])
    if cubes is not None and len(cubes) != len(elements):
        raise ValueError("le projet (%d cubes exportés) ne correspond pas à l'export (%d éléments) : réexporter" % (len(cubes), len(elements)))

    def mq(p):
        return [_clean(p[a] * scale + offset[a]) for a in range(3)]

    out_elements = []
    for index, jel in enumerate(elements):
        raw = jel.get("name", "#%d" % index)
        m = WHEN_RE.match(raw)
        name, when = (m.group(1), _parse_when(m.group(2))) if m else (raw, None)
        proj = False
        if cubes is not None:
            cube = cubes[index]
            inflate = float(cube.get("inflate", 0) or 0)
            for a in range(3):
                if abs(cube["from"][a] - inflate - jel["from"][a]) > EPS or abs(cube["to"][a] + inflate - jel["to"][a]) > EPS:
                    raise ValueError("%s : bornes différentes dans le projet et l'export : réexporter les deux ensemble" % name)
            proj = cube.get("autouv") in (1, 2)
        el = {"name": name, "from": mq(jel["from"]), "to": mq(jel["to"])}
        rot = _normalize_rotation(jel.get("rotation"), name)
        if rot:
            rot["origin"] = mq(rot["origin"])
            el["rotation"] = rot
        for key in ("light_emission", "shade"):
            if key in jel:
                el[key] = jel[key]
        if when is not None:
            el["when"] = when
        faces = {}
        for d in DIRS:
            spec = jel.get("faces", {}).get(d)
            if spec is None:
                continue
            texture = spec.get("texture", "#missing")
            if texture == "#missing":
                continue                                        # face sans texture dans Blockbench : face omise
            if not texture.startswith("#"):
                raise ValueError("%s/%s : texture sans emplacement « #rôle » (%s)" % (name, d, texture))
            face = {"texture": texture, "uv": "proj" if proj else [_clean(v) for v in spec["uv"]]}
            if spec.get("rotation"):
                face["rotation"] = spec["rotation"]
            if "tintindex" in spec:
                face["tintindex"] = spec["tintindex"]
            faces[d] = face
        el["faces"] = faces
        out_elements.append(el)
    credit = model.get("credit", model.get("__comment", ""))
    maquette = {}
    if credit and credit != DEFAULT_CREDIT:
        maquette["__comment"] = credit
    for key in ROOT_KEYS:
        if key in model:
            maquette[key] = model[key]
    if maquette.get("ambientocclusion") is not False:
        maquette.pop("ambientocclusion", None)         # le codec n'écrit la case que décochée : true = absent
    maquette.setdefault("particle", "panel")
    maquette["elements"] = out_elements
    return maquette


def _compact(m):
    return re.sub(r"\s+", " ", m.group(0)).replace("[ ", "[").replace(" ]", "]").replace("{ ", "{").replace(" }", "}")


def dumps_maquette(maquette):
    """Texte de maquette au format de tools/maquettes (faces et bornes sur une ligne)."""
    text = json.dumps(maquette, ensure_ascii=False, indent="\t")
    text = re.sub(r'"(north|south|east|west|up|down)": \{[^{}]*\}', _compact, text)
    text = re.sub(r'"(from|to|origin|size)": \[[^\[\]]*\]', _compact, text)
    return text + "\n"


# --------------------------------------------------------------------------------------
# Comparaison
# --------------------------------------------------------------------------------------
def _face_uv_equiv(el, d, uv_a, uv_b):
    """Deux uv d'une même face sont-elles équivalentes après split ? Égales, ou « proj » contre la projection locale d'un élément
    qui tient dans une case."""
    if uv_a == uv_b:
        return True
    if "proj" in (uv_a, uv_b):
        other = uv_b if uv_a == "proj" else uv_a
        return _in_one_case(el) and not el.get("rotation") and [float(v) for v in other] == [float(v) for v in _local_proj(el, d)]
    return all(abs(float(a) - float(b)) <= EPS for a, b in zip(uv_a, uv_b))


def _unnamed(elements):
    return [{k: v for k, v in e.items() if k != "name"} for e in elements or []]


def compare_java(a, b):
    """Écarts champ par champ entre deux modèles Java (le modèle importé dans Blockbench et son export) : clés racine, puis pour
    chaque élément nom, bornes, rotation (forme comprise), émission, ombrage, clés inconnues, et pour chaque face uv, texture,
    rotation, tintindex, cullface, clés inconnues."""
    diffs = []
    for key in sorted(set(a) | set(b)):
        if key == "elements":
            continue
        if a.get(key) != b.get(key):
            diffs.append("racine %s : %s -> %s" % (key, json.dumps(a.get(key), ensure_ascii=False)[:90],
                                                  json.dumps(b.get(key), ensure_ascii=False)[:90]))
    ea, eb = a.get("elements", []), b.get("elements", [])
    if len(ea) != len(eb):
        diffs.append("éléments : %d -> %d" % (len(ea), len(eb)))
    for x, y in zip(ea, eb):
        name = x.get("name")
        for key in sorted((set(x) | set(y)) - {"faces"}):
            p, q = x.get(key), y.get(key)
            if key in ("from", "to") and p and q and all(abs(float(u) - float(v)) <= EPS for u, v in zip(p, q)):
                continue
            if p != q:
                diffs.append("%s : %s %s -> %s" % (name, key, json.dumps(p, ensure_ascii=False), json.dumps(q, ensure_ascii=False)))
        fx, fy = x.get("faces", {}), y.get("faces", {})
        if set(fx) != set(fy):
            diffs.append("%s : faces %s -> %s" % (name, sorted(fx), sorted(fy)))
        for d in sorted(set(fx) & set(fy)):
            for key in sorted(set(fx[d]) | set(fy[d])):
                p, q = fx[d].get(key), fy[d].get(key)
                if key == "uv" and p and q and all(abs(float(u) - float(v)) <= EPS for u, v in zip(p, q)):
                    continue
                if p != q:
                    diffs.append("%s/%s : %s %s -> %s" % (name, d, key, json.dumps(p), json.dumps(q)))
    return diffs


def compare(a, b):
    """Écarts entre deux maquettes : (différences élément par élément si elles ont autant d'éléments, différences des gabarits
    découpés par split, noms d'éléments ignorés)."""
    diffs = []
    for key in ROOT_KEYS + ("__comment",):
        if a.get(key) != b.get(key):
            diffs.append("racine %s : %r -> %r" % (key, a.get(key), b.get(key)))
    ea, eb = a["elements"], b["elements"]
    if len(ea) != len(eb):
        diffs.append("éléments : %d -> %d (éléments mixtes coupés aux joints ?) : comparaison par gabarits seulement" % (len(ea), len(eb)))
        ea, eb = [], []
    for x, y in zip(ea, eb):
        name = x.get("name")
        if x.get("name") != y.get("name"):
            diffs.append("nom : %r -> %r" % (x.get("name"), y.get("name")))
        for key in ("from", "to"):
            if any(abs(float(p) - float(q)) > EPS for p, q in zip(x[key], y[key])):
                diffs.append("%s : %s %s -> %s" % (name, key, x[key], y[key]))
        for key in ("rotation", "light_emission", "shade", "when"):
            if x.get(key) != y.get(key):
                diffs.append("%s : %s %r -> %r" % (name, key, x.get(key), y.get(key)))
        fx, fy = x.get("faces", {}), y.get("faces", {})
        if set(fx) != set(fy):
            diffs.append("%s : faces %s -> %s" % (name, sorted(fx), sorted(fy)))
        for d in set(fx) & set(fy):
            p, q = fx[d], fy[d]
            for key in ("texture", "rotation", "tintindex", "cullface"):
                if p.get(key) != q.get(key):
                    diffs.append("%s/%s : %s %r -> %r" % (name, d, key, p.get(key), q.get(key)))
            if not _face_uv_equiv(x, d, p.get("uv", "proj"), q.get("uv", "proj")):
                diffs.append("%s/%s : uv %r -> %r" % (name, d, p.get("uv", "proj"), q.get("uv", "proj")))
    split_diffs = []
    sa, sb = mm.split_states(a), mm.split_states(b)
    for suffix in sorted(set(sa) | set(sb)):
        ca, cb = sa.get(suffix, {}), sb.get(suffix, {})
        for cell in sorted(set(ca) | set(cb)):
            ma = _canonical(ca.get(cell, {}).get("elements"))
            mb = _canonical(cb.get(cell, {}).get("elements"))
            if ma != mb:
                split_diffs.append("gabarit %s%s diffère (%d -> %d éléments)" % (mm.cell_name(cell), suffix, len(ma), len(mb)))
    return diffs, split_diffs


def _canonical(elements):
    """Éléments d'un gabarit sans leurs noms, triés : deux découpes équivalentes (élément coupé à l'import ou par split) donnent la
    même liste."""
    def numbers(v):
        if isinstance(v, bool) or v is None or isinstance(v, str):
            return v
        if isinstance(v, (int, float)):
            return round(float(v), 4)
        if isinstance(v, list):
            return [numbers(x) for x in v]
        return {k: numbers(x) for k, x in v.items()}

    return sorted(json.dumps(numbers(e), sort_keys=True) for e in _unnamed(elements))


# --------------------------------------------------------------------------------------
# Point d'entrée
# --------------------------------------------------------------------------------------
def _load(path):
    with open(path, "r", encoding="utf-8") as fh:
        return json.load(fh)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Chaîne Blockbench des maquettes (SpaceCraft).")
    sub = ap.add_subparsers(dest="command", required=True)
    p = sub.add_parser("java")
    p.add_argument("block")
    p.add_argument("--out", default=None)
    p.add_argument("--scale", type=float, default=1.0)
    p.add_argument("--offset", type=float, nargs=3, default=(0.0, 0.0, 0.0))
    p = sub.add_parser("maquette")
    p.add_argument("block")
    p.add_argument("--export", required=True, help="modèle exporté par le codec Java de Blockbench")
    p.add_argument("--bbmodel", default=None, help="projet du même état (défaut : tools/maquettes/blockbench/<bloc>.bbmodel)")
    p.add_argument("--out", default=None, help="défaut : tools/maquettes/<bloc>.json")
    for name in ("compare", "compare-java"):
        p = sub.add_parser(name)
        p.add_argument("a")
        p.add_argument("b")
    args = ap.parse_args(argv)
    try:
        if args.command == "java":
            maquette = _load(os.path.join(MAQUETTES, args.block + ".json"))
            model = to_java(maquette, args.scale, tuple(args.offset))
            out = args.out or os.path.join(BUILD, args.block + ".import.json")
            os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
            with open(out, "w", encoding="utf-8", newline="\n") as fh:
                fh.write(json.dumps(model, ensure_ascii=False, indent="\t") + "\n")
            print("%s : modèle Java de %d éléments -> %s" % (args.block, len(model["elements"]), out))
            return 0
        if args.command == "maquette":
            project = _load(args.bbmodel or os.path.join(BLOCKBENCH, args.block + ".bbmodel"))
            maquette = from_java(_load(args.export), project)
            if maquette["block"] != args.block:
                raise ValueError("l'export décrit « %s », pas « %s »" % (maquette["block"], args.block))
            out = args.out or os.path.join(MAQUETTES, args.block + ".json")
            with open(out, "w", encoding="utf-8", newline="\n") as fh:
                fh.write(dumps_maquette(maquette))
            proj = sum(1 for e in maquette["elements"] if any(f["uv"] == "proj" for f in e["faces"].values()))
            print("%s : maquette de %d éléments (%d en uv projetées) -> %s" % (args.block, len(maquette["elements"]), proj, out))
            return 0
        if args.command == "compare-java":
            diffs = compare_java(_load(args.a), _load(args.b))
            for line in diffs:
                print("  " + line)
            print("%d écart(s)" % len(diffs))
            return 1 if diffs else 0
        diffs, split_diffs = compare(_load(args.a), _load(args.b))
        for line in diffs:
            print("  " + line)
        for line in split_diffs:
            print("  " + line)
        print("%d écart(s) d'éléments, %d gabarit(s) différent(s)" % (len(diffs), len(split_diffs)))
        return 1 if split_diffs else 0
    except ValueError as exc:
        print("ERREUR : %s" % exc)
        return 2


if __name__ == "__main__":
    sys.exit(main())
