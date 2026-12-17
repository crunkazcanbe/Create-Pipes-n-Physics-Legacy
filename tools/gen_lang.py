#!/usr/bin/env python3
"""Build assets/pipesnphysics/lang/en_us.lang: the original's lang (JSON, MIT) + our Ponder texts pulled from PnpPonder.java."""
import json, re, os, sys
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ref = os.path.expanduser('~/mc-mods/_reference/create-pipes-n-physics/src')
out = {}
for f in ['main/resources/assets/pipesnphysics/lang/default/en_us.json', 'generated/resources/assets/pipesnphysics/lang/en_us.json']:
    out.update(json.load(open(os.path.join(ref, f))))
src = open(os.path.join(root, 'src/main/java/com/pride/pipesnphysics/PnpPonder.java')).read()
# each plan's tooltips in order: plans call scene methods; resolve method bodies
methods = {m.group(1): m.group(2) for m in re.finditer(r'static void (\w+)\(CreatePonderPlanBuilder b\) \{(.*?)\n    \}', src, re.S)}
def texts(body):
    t = []
    for m in re.finditer(r'addTooltip\([^"]*"((?:[^"\\]|\\.)*)"|(\b\w+)\(b\);|PnpPonder::(\w+)', body):
        if m.group(1) is not None: t.append(m.group(1))
        else:
            name = m.group(2) or m.group(3)
            if name in methods: t += texts(methods[name])
    return t
titles = {}
for m in re.finditer(r'plan\(r, base, "pipesnphysics\.(\w+)", (b -> \{(.*?)\n        \}|PnpPonder::(\w+))', src, re.S):
    name = m.group(1)
    body = m.group(3) if m.group(3) is not None else ''
    tl = texts(body) if m.group(3) is not None else texts(methods[m.group(4)])
    out['title.ponder.pipesnphysics.%s' % name] = out.get('pipesnphysics.ponder.%s.header' % name, name)
    for i, t in enumerate(tl): out['tooltip.ponder.pipesnphysics.%s.%d' % (name, i)] = t
p = os.path.join(root, 'src/main/resources/assets/pipesnphysics/lang/en_us.lang')
with open(p, 'w') as f:
    f.write('# Create: Pipes\'n Physics Legacy - texts from the original (MIT, StaticFX) + Ponder lines\n')
    for k in sorted(out): f.write('%s=%s\n' % (k, out[k].replace('\n', '\\n')))
print(len(out), 'keys ->', p)
