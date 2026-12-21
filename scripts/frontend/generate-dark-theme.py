#!/usr/bin/env python3
"""Generate frontend-service/public/theme-dark.css from the light stylesheets.

Every declaration of a colour property is repeated under `:where(:root[data-theme="dark"])`, with its colours mapped
to dark ones. `:where()` adds no specificity and the file loads last, so each dark rule wins exactly where its light
rule won and the cascade stays as it was; only the colours change. Non-colour values of colour properties (none,
inherit, var(...)) are repeated unchanged for the same reason.

Colours: neutral colours and pale tints have their lightness reversed (white becomes near black, dark text becomes
near white); text is never darker than 66% lightness. Saturated mid-tone accents keep their colour as backgrounds and
borders and get lighter as text. A rule that puts light text on a dark or coloured background (a badge, a primary
button) keeps both colours. A custom property counts as text when it is only ever used for text.

Usage: generate-dark-theme.py            write the file
       generate-dark-theme.py --check    exit 1 when the file is missing or out of date
"""
import colorsys
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
PUBLIC = ROOT / "frontend-service" / "public"
OUTPUT = PUBLIC / "theme-dark.css"
# The order pages load them in; app-shell.css always comes last.
SOURCES = ["rag-flow.css", "how-map.css", "assistant.css", "rag-overview.css", "data-display.css", "files.css",
           "ops-metrics.css", "how-it-works.css", "app-shell.css"]
PREFIX = ':where(:root[data-theme="dark"])'
COLOR_PROPERTIES = re.compile(
    r"^(color|background(-color|-image)?|border(-(top|right|bottom|left|block|inline)(-(start|end))?)?(-color)?"
    r"|outline(-color)?|box-shadow|text-shadow|fill|stroke|caret-color|accent-color|text-decoration(-color)?"
    r"|column-rule(-color)?|--[\w-]+)$")
TEXT_PROPERTIES = {"color", "fill", "caret-color", "text-decoration", "text-decoration-color"}
HEX = re.compile(r"#([0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3,4})\b")
NAMED = re.compile(r"(?<![\w-])(white|black)(?![\w-])")
VAR = re.compile(r"var\((--[\w-]+)\)")


def parse_hex(value):
    digits = value[1:]
    if len(digits) in (3, 4):
        digits = "".join(c * 2 for c in digits)
    r, g, b = (int(digits[i:i + 2], 16) / 255 for i in (0, 2, 4))
    alpha = digits[6:8] if len(digits) == 8 else ""
    return r, g, b, alpha


def is_accent(value):
    match = HEX.search(value or "")
    if not match:
        return False
    r, g, b, _ = parse_hex(match.group(0))
    h, l, s = colorsys.rgb_to_hls(r, g, b)
    return s >= 0.35 and 0.25 <= l <= 0.72


def lightness(value):
    match = HEX.search(value or "") or None
    if match:
        r, g, b, _ = parse_hex(match.group(0))
        return colorsys.rgb_to_hls(r, g, b)[1]
    named = NAMED.search(value or "")
    if named:
        return 1.0 if named.group(1) == "white" else 0.0
    return None


def map_color(value, text, keep_light_text):
    r, g, b, alpha = parse_hex(value)
    h, l, s = colorsys.rgb_to_hls(r, g, b)
    if s >= 0.35 and 0.25 <= l <= 0.72:
        # An accent: the same colour as a background or border, lighter as text on a dark background.
        l = max(l, 0.70) if text else l
    elif keep_light_text and text and l > 0.85:
        pass  # light text on an accent background stays light
    else:
        l = 0.09 + (1 - l) * 0.83
        if text:
            l = max(l, 0.66)
        s = min(s, 0.12)
    r, g, b = colorsys.hls_to_rgb(h, l, s)
    return "#" + "".join(f"{round(c * 255):02x}" for c in (r, g, b)) + alpha


def strip_comments(css):
    return re.sub(r"/\*.*?\*/", "", css, flags=re.S)


def blocks(css):
    """Yields (prelude, body) for each top-level block."""
    i = 0
    while True:
        start = css.find("{", i)
        if start < 0:
            return
        depth, j = 1, start + 1
        while depth:
            if css[j] == "{":
                depth += 1
            elif css[j] == "}":
                depth -= 1
            j += 1
        prelude = css[i:start].strip()
        # A stray declaration-less fragment before the prelude (shouldn't happen in these files) is ignored.
        yield prelude.split(";")[-1].strip(), css[start + 1:j - 1]
        i = j


def declarations(body):
    for part in body.split(";"):
        if ":" not in part:
            continue
        name, value = part.split(":", 1)
        name, value = name.strip(), value.strip()
        if name and value:
            yield name, value


def variables(css):
    found = {}
    for prelude, body in blocks(css):
        if prelude == ":root":
            for name, value in declarations(body):
                if name.startswith("--"):
                    found[name] = value
    return found


def resolve(value, known):
    return VAR.sub(lambda m: known.get(m.group(1), m.group(0)), value or "")


def prefixed(selectors):
    out = []
    for selector in selectors.split(","):
        selector = " ".join(selector.split())
        if selector in (":root", "html"):
            out.append(f':root[data-theme="dark"]')
        elif selector.startswith((":root", "html")):
            rest = selector.split(None, 1)[1] if " " in selector else ""
            head = selector.split(None, 1)[0].replace("html", ":root", 1)
            out.append(f'{head}[data-theme="dark"]' + (f" {rest}" if rest else ""))
        else:
            out.append(f"{PREFIX} {selector}")
    return ", ".join(out)


def rule(prelude, body, known, text_variables):
    decls = [(n, v) for n, v in declarations(body) if COLOR_PROPERTIES.match(n)]
    if not decls:
        return ""
    background = next((resolve(v, known) for n, v in decls if n in ("background", "background-color")), "")
    foreground = next((resolve(v, known) for n, v in decls if n == "color"), "")
    accent_background = is_accent(background)
    # Light text on a dark or coloured background: a badge or a primary button looks the same in both themes.
    badge = (lightness(foreground) or 0) > 0.85 and (lightness(background) if lightness(background) is not None
                                                      else 1) < 0.6
    lines = []
    for name, value in decls:
        if badge and name in ("color", "background", "background-color"):
            lines.append(f"  {name}: {value};")
            continue
        text = name in TEXT_PROPERTIES or name in text_variables

        def swap(match):
            return map_color(match.group(0), text, accent_background)
        mapped = HEX.sub(swap, value)
        mapped = NAMED.sub(lambda m: map_color("#ffffff" if m.group(1) == "white" else "#000000", text,
                                               accent_background), mapped)
        lines.append(f"  {name}: {mapped};")
    if prelude in (":root", "html", "html, body", "html,body"):
        lines.append("  color-scheme: dark;")
    return f"{prefixed(prelude)} {{\n" + "\n".join(lines) + "\n}\n"


def text_variables(sheets):
    """Custom properties used only for text colours."""
    text, other = set(), set()
    for css in sheets:
        for _, body in all_rules(css):
            for name, value in declarations(body):
                for variable in VAR.findall(value):
                    (text if name in TEXT_PROPERTIES else other).add(variable)
    return text - other


def all_rules(css):
    for prelude, body in blocks(css):
        if prelude.startswith("@media") or prelude.startswith("@supports"):
            yield from blocks(body)
        elif not prelude.startswith("@"):
            yield prelude, body


def generate():
    sheets = {name: strip_comments((PUBLIC / name).read_text()) for name in SOURCES}
    text_only = text_variables(sheets.values())
    out = ["/* Generated by scripts/frontend/generate-dark-theme.py from the light stylesheets. Do not edit. */\n",
           ':root[data-theme="dark"] { color-scheme: dark; }\n']
    for name in SOURCES:
        css = sheets[name]
        known = variables(css)
        out.append(f"\n/* {name} */\n")
        for prelude, body in blocks(css):
            if prelude.startswith("@keyframes") or prelude.startswith("@font-face"):
                continue
            if prelude.startswith("@media") or prelude.startswith("@supports"):
                inner = "".join(rule(p, b, known, text_only) for p, b in blocks(body)
                                if not p.startswith("@"))
                if inner:
                    out.append(f"{prelude} {{\n" + inner + "}\n")
                continue
            out.append(rule(prelude, body, known, text_only))
    return "".join(out)


def main():
    text = generate()
    if "--check" in sys.argv:
        if not OUTPUT.is_file() or OUTPUT.read_text() != text:
            print("theme-dark.css is out of date: run scripts/frontend/generate-dark-theme.py")
            return 1
        return 0
    OUTPUT.write_text(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
