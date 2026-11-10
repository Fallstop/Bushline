"""Summarise QGIS symbology (a .qgs project or .qml layer styles) as compact text.

Usage: python3 tools/qml_dump.py FILE [FILE...] > summary.txt
Only the properties that affect drawing are kept, so the LINZ NZTopo50 QGIS
styles can be read next to this renderer's YAML style.
"""
import sys
import xml.etree.ElementTree as ET

KEEP = {
    "SimpleLine": ["line_color", "line_width", "line_width_unit", "line_style", "customdash", "use_custom_dash", "customdash_unit", "dash_pattern_offset", "offset", "capstyle", "joinstyle", "draw_inside_polygon", "ring_filter", "trim_distance_start", "trim_distance_end"],
    "SimpleFill": ["color", "style", "outline_color", "outline_style", "outline_width", "outline_width_unit", "joinstyle", "offset"],
    "SimpleMarker": ["name", "color", "size", "size_unit", "outline_color", "outline_style", "outline_width", "angle", "offset", "joinstyle", "cap_style", "horizontal_anchor_point", "vertical_anchor_point"],
    "SvgMarker": ["name", "size", "size_unit", "color", "outline_color", "outline_width", "angle", "offset", "fixedAspectRatio", "horizontal_anchor_point", "vertical_anchor_point"],
    "EllipseMarker": ["symbol_name", "symbol_width", "symbol_height", "fill_color", "outline_color", "outline_width", "angle", "offset"],
    "FontMarker": ["font", "font_style", "chr", "size", "color", "angle", "offset"],
    "MarkerLine": ["placements", "placement", "interval", "interval_unit", "offset", "offset_along_line", "offset_along_line_unit", "rotate", "average_angle_length", "ring_filter"],
    "SVGFill": ["svgFile", "width", "pattern_width_unit", "color", "outline_color", "outline_width", "angle"],
    "PointPatternFill": ["distance_x", "distance_y", "displacement_x", "displacement_y", "offset_x", "offset_y", "angle", "random_deviation_x", "random_deviation_y", "seed", "clip_mode"],
    "LinePatternFill": ["angle", "distance", "distance_unit", "offset", "line_width", "color", "clip_mode"],
    "GeometryGenerator": ["geometryModifier", "SymbolType", "units"],
    "MaskMarker": [],
}
BLEND = {"0": "normal", "1": "lighten", "2": "screen", "3": "dodge", "4": "addition", "5": "darken", "6": "multiply", "7": "burn", "8": "overlay"}


def props(layer):
    return {o.get("name"): o.get("value") for o in layer.findall("Option/Option")}


def dump_symbol(sym, ind, out):
    alpha = sym.get("alpha")
    head = f"{ind}symbol type={sym.get('type')}" + (f" alpha={alpha}" if alpha not in (None, "1") else "")
    out.append(head)
    for layer in sym.findall("layer"):
        cls = layer.get("class")
        p = props(layer)
        if layer.get("enabled") == "0":
            out.append(f"{ind}  - {cls} DISABLED")
            continue
        kept = {k: p[k] for k in KEEP.get(cls, list(p)) if k in p and p[k] not in ("", None)}
        if kept.get("use_custom_dash") != "1":
            kept.pop("customdash", None)
            kept.pop("customdash_unit", None)
        for k in ("use_custom_dash", "dash_pattern_offset", "offset", "angle", "offset_along_line", "trim_distance_start", "trim_distance_end", "draw_inside_polygon"):
            if kept.get(k) in ("0", "0,0"):
                kept.pop(k)
        if "name" in kept and cls == "SvgMarker":
            kept["name"] = kept["name"].split("/")[-1]
        out.append(f"{ind}  - {cls} " + " ".join(f"{k}={v}" for k, v in kept.items()))
        for dd in layer.findall("data_defined_properties/Option/Option[@name='properties']/Option"):
            expr = {o.get("name"): o.get("value") for o in dd.findall("Option")}
            if expr.get("active") == "true":
                out.append(f"{ind}      data-defined {dd.get('name')} := {expr.get('expression') or expr.get('field')}")
        for sub in layer.findall("symbol"):
            dump_symbol(sub, ind + "      ", out)


def dump_rules(rules, symbols, ind, out):
    for r in rules.findall("rule"):
        bits = [f"filter={r.get('filter')!r}" if r.get("filter") else "filter=<all>"]
        for k in ("label", "scalemaxdenom", "scalemindenom"):
            if r.get(k):
                bits.append(f"{k}={r.get(k)!r}")
        if r.get("checkstate") == "0":
            bits.append("OFF")
        out.append(f"{ind}rule " + " ".join(bits))
        if r.get("symbol") in symbols:
            dump_symbol(symbols[r.get("symbol")], ind + "  ", out)
        dump_rules(r, symbols, ind + "  ", out)


def dump_renderer(rend, out):
    out.append(f"  renderer={rend.get('type')} attr={rend.get('attr')} symbollevels={rend.get('symbollevels')}")
    symbols = {s.get("name"): s for s in rend.findall("symbols/symbol")}
    if rend.get("type") == "RuleRenderer":
        dump_rules(rend.find("rules"), symbols, "    ", out)
    elif rend.get("type") == "categorizedSymbol":
        for c in rend.findall("categories/category"):
            off = " OFF" if c.get("render") == "false" else ""
            out.append(f"    category value={c.get('value')!r} label={c.get('label')!r}{off}")
            if c.get("symbol") in symbols:
                dump_symbol(symbols[c.get("symbol")], "      ", out)
    else:
        for s in symbols.values():
            dump_symbol(s, "    ", out)
    for emb in rend.findall("renderer-v2"):
        out.append("    embedded:")
        dump_renderer(emb, out)


def dump_labeling(lab, out):
    for st in lab.iter("settings"):
        ts = st.find("text-style")
        if ts is None:
            continue
        buf = st.find("text-buffer")
        pl = st.find("placement")
        bits = [f"field={ts.get('fieldName')!r}", f"font={ts.get('fontFamily')!r}/{ts.get('namedStyle')}", f"size={ts.get('fontSize')}{ts.get('fontSizeUnit')}", f"color={ts.get('textColor')}", f"italic={ts.get('fontItalic')}", f"letterspacing={ts.get('fontLetterSpacing')}", f"blend={BLEND.get(ts.get('blendMode'), ts.get('blendMode'))}"]
        if buf is not None and buf.get("bufferDraw") == "1":
            bits.append(f"buffer={buf.get('bufferSize')}{buf.get('bufferSizeUnits')}/{buf.get('bufferColor')}")
        if pl is not None:
            bits.append(f"placement={pl.get('placement')} quad={pl.get('quadOffset')} xoff={pl.get('xOffset')} yoff={pl.get('yOffset')} dist={pl.get('dist')} rot={pl.get('rotationAngle')}")
        out.append("  label " + " ".join(bits))
        dd = st.find("dd_properties")
        if dd is not None:
            for o in dd.findall("Option/Option[@name='properties']/Option"):
                e = {x.get("name"): x.get("value") for x in o.findall("Option")}
                if e.get("active") == "true":
                    out.append(f"      data-defined {o.get('name')} := {e.get('expression') or e.get('field')}")
    for r in lab.iter("rule"):
        if r.get("filter"):
            out.append(f"  label-rule filter={r.get('filter')!r} desc={r.get('description')!r} active={r.get('active')}")


def dump_layer(node, name, out):
    out.append(f"\n## {name}")
    src = node.findtext("datasource")
    if src:
        out.append(f"  source={src}")
    bm, fbm, op = node.findtext("blendMode"), node.findtext("featureBlendMode"), node.findtext("layerOpacity")
    out.append(f"  blend={BLEND.get(bm, bm)} featureBlend={BLEND.get(fbm, fbm)} opacity={op}")
    rend = node.find("renderer-v2")
    if rend is not None:
        dump_renderer(rend, out)
    lab = node.find("labeling")
    if lab is not None:
        dump_labeling(lab, out)


def main():
    out = []
    for path in sys.argv[1:]:
        root = ET.parse(path).getroot()
        out.append(f"\n# {path}")
        if root.find("projectlayers") is not None:
            layers = {m.findtext("id"): m for m in root.find("projectlayers")}
            def walk(n, vis, depth):
                for c in n:
                    on = vis and c.get("checked") == "Qt::Checked"
                    if c.tag == "layer-tree-group":
                        out.append(f"\n{'#' * (depth + 2)} GROUP {c.get('name')} visible={on}")
                        walk(c, on, depth)
                    elif c.tag == "layer-tree-layer":
                        dump_layer(layers[c.get("id")], f"{c.get('name')} visible={on}", out)
            walk(root.find("layer-tree-group"), True, 0)
        else:
            dump_layer(root, path.split("/")[-1], out)
    print("\n".join(out))


main()
