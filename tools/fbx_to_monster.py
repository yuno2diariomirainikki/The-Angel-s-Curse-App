#!/usr/bin/env python3
"""
Converte um FBX riggado (esqueleto estilo Mixamo, sem animacao) para o formato
simples "monster.bin" lido pelo jogo, ja com animacoes (idle / walk / run)
geradas proceduralmente em cima do esqueleto.

Uso:  python3 fbx_to_monster.py modelo.fbx saida/monster.bin [--preview preview.png --texture base.jpg]
Requer: numpy (e Pillow so para o preview).

Formato do monster.bin (little endian):
  'MNST' | int version=1 | int boneCount | int vertexCount | int indexCount | int clipCount
  float modelHeight (sempre 1.0: o jogo escala)
  vertices: vertexCount * 13 floats = pos(3) uv(2) bones(4, como float) weights(4)
  indices:  indexCount * int32
  clips:    clipCount vezes: int frameCount | float duration | frameCount*boneCount*16 floats
            (matrizes 4x4 coluna-principal que levam a pose de repouso para a pose animada)
  Clips: 0 = idle, 1 = walk, 2 = run, 3 = attack (toca uma vez; o golpe acerta em ATTACK_HIT = 0.42 do clipe)
"""
import sys, os, re, math, struct
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fbxparse import parse

MAX_BONES = 32
FRAMES = 40


def mat(lst):
    return np.array(lst, dtype=np.float64).reshape(4, 4).T  # FBX guarda por colunas


def T(v):
    m = np.eye(4)
    m[:3, 3] = v
    return m


def rot_axis(axis, ang):
    a = np.array(axis, dtype=np.float64)
    n = np.linalg.norm(a)
    if n < 1e-9 or abs(ang) < 1e-12:
        return np.eye(4)
    a /= n
    x, y, z = a
    c, s = math.cos(ang), math.sin(ang)
    C = 1 - c
    m = np.eye(4)
    m[:3, :3] = [[c + x * x * C, x * y * C - z * s, x * z * C + y * s],
                 [y * x * C + z * s, c + y * y * C, y * z * C - x * s],
                 [z * x * C - y * s, z * y * C + x * s, c + z * z * C]]
    return m


def RX(a): return rot_axis((1, 0, 0), a)
def RY(a): return rot_axis((0, 1, 0), a)
def RZ(a): return rot_axis((0, 0, 1), a)


def about(p, R):
    return T(p) @ R @ T(-np.asarray(p))


def rot_between(d, t):
    d = d / np.linalg.norm(d)
    t = t / np.linalg.norm(t)
    ax = np.cross(d, t)
    s = np.linalg.norm(ax)
    c = float(np.dot(d, t))
    if s < 1e-9:
        return np.eye(4)
    return rot_axis(ax, math.atan2(s, c))


def strip(n):
    return n.split(':')[-1]


def target_name(n):
    """Dedos viram a mao, pontas viram o osso anterior (menos ossos = mais leve)."""
    m = re.match(r'^(Left|Right)Hand(Index|Middle|Pinky|Ring|Thumb)\d$', n)
    if m:
        return m.group(1) + 'Hand'
    if n.endswith('Toe_End'):
        return n.replace('Toe_End', 'ToeBase')
    if n == 'HeadTop_End':
        return 'Head'
    return n


def main():
    args = sys.argv[1:]
    fbx, out_bin = args[0], args[1]
    preview = texture = None
    if '--preview' in args:
        preview = args[args.index('--preview') + 1]
    if '--texture' in args:
        texture = args[args.index('--texture') + 1]

    root, ver = parse(fbx)
    obj = root.first("Objects")
    conns = root.first("Connections")
    byid = {c.props[0]: c for c in obj.children if c.props and isinstance(c.props[0], int)}
    models = {i: n for i, n in byid.items() if n.name == "Model"}
    mname = lambda n: n.props[1].split('\x00')[0]

    # ---- conexoes
    parent_model = {}
    cluster_bone = {}
    clusters = {i: n for i, n in byid.items() if n.name == "Deformer" and n.props[2] == "Cluster"}
    for c in conns.children:
        if c.props[0] != "OO":
            continue
        child, parent = c.props[1], c.props[2]
        if child in models and parent in models:
            parent_model[child] = parent
        if child in models and parent in clusters:
            cluster_bone[parent] = child

    # ---- ossos mantidos
    raw_names = {cid: strip(mname(models[b])) for cid, b in cluster_bone.items()}
    tnames = sorted(set(target_name(n) for n in raw_names.values()))
    by_tname_model = {}
    for cid, b in cluster_bone.items():
        n = strip(mname(models[b]))
        if target_name(n) == n:
            by_tname_model[n] = b
    # profundidade na hierarquia para ordenar (pais primeiro)
    def depth(mid):
        d = 0
        while mid in parent_model:
            mid = parent_model[mid]
            d += 1
        return d
    kept = sorted(tnames, key=lambda n: (depth(by_tname_model[n]), n))
    if len(kept) > MAX_BONES:
        raise SystemExit("ossos demais: %d (max %d)" % (len(kept), MAX_BONES))
    index = {n: i for i, n in enumerate(kept)}
    model_to_tname = {b: target_name(strip(mname(models[b]))) for b in cluster_bone.values()}

    parent_idx = []
    for n in kept:
        mid = by_tname_model[n]
        p = -1
        while mid in parent_model:
            mid = parent_model[mid]
            if mid in model_to_tname and model_to_tname[mid] in index:
                p = index[model_to_tname[mid]]
                break
        parent_idx.append(p)

    # ---- matrizes de bind
    bind_world = {}
    mesh_M = None
    for cid, cl in clusters.items():
        b = cluster_bone.get(cid)
        if b is None:
            continue
        n = strip(mname(models[b]))
        tl = mat(cl.first("TransformLink").props[0])
        bind_world[n] = tl
        # Neste exportador, Transform = inverso(TransformLink) * matrizGlobalDaMalha
        gm = tl @ mat(cl.first("Transform").props[0])
        if mesh_M is None:
            mesh_M = gm
        elif np.abs(gm - mesh_M).max() > 1e-4:
            print("aviso: matriz da malha difere entre clusters (%s): %.5f" % (n, np.abs(gm - mesh_M).max()))
    pivots = np.array([bind_world[n][:3, 3] for n in kept])

    # ---- geometria
    geom = [c for c in obj.children if c.name == "Geometry"][0]
    ctrl = np.array(geom.first("Vertices").props[0], dtype=np.float64).reshape(-1, 3)
    pvi = geom.first("PolygonVertexIndex").props[0]
    uvl = geom.first("LayerElementUV")
    uv_data = np.array(uvl.first("UV").props[0], dtype=np.float64).reshape(-1, 2)
    uv_idx = uvl.first("UVIndex").props[0]
    uv_map = uvl.first("MappingInformationType").props[0]
    assert uv_map == "ByPolygonVertex", "UV mapping nao suportado: " + uv_map

    # ---- pesos por ponto de controle
    weights = [[] for _ in range(len(ctrl))]
    for cid, cl in clusters.items():
        b = cluster_bone.get(cid)
        if b is None:
            continue
        bi = index[target_name(strip(mname(models[b])))]
        ind = cl.first("Indexes")
        wts = cl.first("Weights")
        if ind is None or wts is None:
            continue
        for i, w in zip(ind.props[0], wts.props[0]):
            if w > 1e-5:
                weights[i].append((bi, w))

    def top4(lst):
        acc = {}
        for bi, w in lst:
            acc[bi] = acc.get(bi, 0.0) + w
        items = sorted(acc.items(), key=lambda kv: -kv[1])[:4]
        if not items:
            items = [(0, 1.0)]
        s = sum(w for _, w in items)
        items = [(b, w / s) for b, w in items]
        while len(items) < 4:
            items.append((0, 0.0))
        return items

    ctrl_w = [top4(w) for w in weights]

    # ---- espaco do mundo no bind
    hom = np.hstack([ctrl, np.ones((len(ctrl), 1))])
    world = (mesh_M @ hom.T).T[:, :3]

    # ---- orientacao: frente = +Z, cima = +Y
    def fwd_from_feet():
        v = []
        for side in ('Left', 'Right'):
            if side + 'ToeBase' in bind_world and side + 'Foot' in bind_world:
                d = bind_world[side + 'ToeBase'][:3, 3] - bind_world[side + 'Foot'][:3, 3]
                v.append([d[0], d[2]])
        return np.mean(v, axis=0)
    f = fwd_from_feet()
    # reforco: os vertices mais baixos (sola/ponta do pe) ficam a frente do tornozelo
    low = world[world[:, 1] < world[:, 1].min() + 0.03 * (world[:, 1].max() - world[:, 1].min())]
    ank = np.mean([bind_world['LeftFoot'][:3, 3], bind_world['RightFoot'][:3, 3]], axis=0)
    f2 = np.array([low[:, 0].mean() - ank[0], low[:, 2].mean() - ank[2]])
    print("frente pelos ossos (x,z):", np.round(f, 3), " pelos vertices baixos:", np.round(f2, 3))
    if np.linalg.norm(f) < 1e-6 or np.dot(f, f2) < 0:
        f = f2 if np.linalg.norm(f2) > 1e-6 else f
    alpha = math.atan2(f[0], f[1])
    Rn = RY(-alpha)
    world = (Rn @ np.hstack([world, np.ones((len(world), 1))]).T).T[:, :3]
    pivots = (Rn @ np.hstack([pivots, np.ones((len(pivots), 1))]).T).T[:, :3]

    # normaliza: pes em y=0, centro nos tornozelos, altura 1
    miny = world[:, 1].min()
    height = world[:, 1].max() - miny
    cx = (pivots[index['LeftFoot']][0] + pivots[index['RightFoot']][0]) / 2
    cz = (pivots[index['LeftFoot']][2] + pivots[index['RightFoot']][2]) / 2
    off = np.array([cx, miny, cz])
    world = (world - off) / height
    pivots = (pivots - off) / height
    P = {n: pivots[i] for n, i in index.items()}
    print("altura original: %.3f   ossos mantidos: %d   vertices de controle: %d" % (height, len(kept), len(ctrl)))
    print("quadril y=%.3f  cabeca y=%.3f  mao esq x=%.3f" % (P['Hips'][1], P['Head'][1], P['LeftHand'][0]))
    print("lado esquerdo do personagem em x%s" % ('+' if P['LeftUpLeg'][0] > 0 else '-'))

    # ---- vertices finais (ponto de controle + uv) e triangulos
    verts = []
    vmap = {}
    tris = []
    poly = []
    for k, idx in enumerate(pvi):
        end = idx < 0
        ci = (-idx - 1) if end else idx
        key = (ci, uv_idx[k])
        if key not in vmap:
            vmap[key] = len(verts)
            u, v = uv_data[uv_idx[k]]
            wl = ctrl_w[ci]
            verts.append([*world[ci], u, 1.0 - v,
                          *[float(b) for b, _ in wl], *[w for _, w in wl]])
        poly.append(vmap[key])
        if end:
            for j in range(1, len(poly) - 1):
                tris.extend([poly[0], poly[j], poly[j + 1]])
            poly = []
    verts = np.array(verts, dtype=np.float32)
    tris = np.array(tris, dtype=np.int32)
    print("vertices finais:", len(verts), " triangulos:", len(tris) // 3)

    # ---- animacoes
    clips = [make_clip(kept, index, parent_idx, P, name) for name in ("idle", "walk", "run", "attack")]

    # ---- escreve
    os.makedirs(os.path.dirname(os.path.abspath(out_bin)), exist_ok=True)
    with open(out_bin, 'wb') as fh:
        fh.write(b'MNST')
        fh.write(struct.pack('<5i', 1, len(kept), len(verts), len(tris), len(clips)))
        fh.write(struct.pack('<f', 1.0))
        fh.write(verts.astype('<f4').tobytes())
        fh.write(tris.astype('<i4').tobytes())
        for dur, frames in clips:
            fh.write(struct.pack('<if', frames.shape[0], dur))
            fh.write(frames.astype('<f4').tobytes())
    print("escrito:", out_bin, os.path.getsize(out_bin), "bytes")

    if preview:
        make_preview(preview, texture, verts, tris, clips)


# ----------------------------------------------------------------------
# Animacao procedural (rotacoes no espaco do mundo em torno das juntas)
# ----------------------------------------------------------------------

PARAMS = {
    # leg/arm/knee/elbow em graus; lean = inclinacao do tronco; bob = sobe/desce do quadril (altura=1)
    'idle': dict(dur=3.2, leg=0, knee=0, kneeBase=0, arm=1.5, elbow=14, elbowAmp=3, lean=5, bob=0.0015,
                 twist=1.0, sway=0.0, head=8, breathe=1.6),
    'walk': dict(dur=1.15, leg=24, knee=32, kneeBase=3, arm=14, elbow=18, elbowAmp=8, lean=7, bob=0.010,
                 twist=7, sway=0.006, head=10, breathe=0.0),
    'run':  dict(dur=0.66, leg=46, knee=78, kneeBase=8, arm=32, elbow=52, elbowAmp=8, lean=16, bob=0.020,
                 twist=10, sway=0.008, head=6, breathe=0.0),
    # ataque: toca uma vez (nao e ciclo). Os valores ficam em ATTACK_CURVES, mais abaixo.
    'attack': dict(dur=1.0),
}


def make_clip(kept, index, parent, P, name):
    p = PARAMS[name]
    frames = np.zeros((FRAMES, len(kept), 4, 4))
    for k in range(FRAMES):
        phi = 2 * math.pi * k / FRAMES
        frames[k] = pose(kept, index, parent, P, p, phi, name)
    # coluna-principal para o OpenGL: transpoe cada matriz e achata
    out = np.transpose(frames, (0, 1, 3, 2)).reshape(FRAMES, len(kept) * 16)
    return p['dur'], out.reshape(FRAMES, len(kept) * 16)


def pose(kept, index, parent, P, p, phi, name):
    if name == 'attack':
        return pose_attack(kept, index, parent, P, phi)
    deg = math.radians
    s, c = math.sin, math.cos
    # rotacao do mundo (4x4) por osso, mais translacao do quadril
    R = {n: np.eye(4) for n in kept}
    trans = np.zeros(3)

    walking = name != 'idle'
    # --- pernas
    for side, ph in (('Left', 0.0), ('Right', math.pi)):
        if walking:
            th = p['leg'] * s(phi + ph)                         # coxa: positivo = pe para frente
            flex = p['knee'] * max(0.0, c(phi + ph)) + p['kneeBase']
        else:
            th, flex = 0.0, 0.0
        R[side + 'UpLeg'] = RX(-deg(th))
        R[side + 'Leg'] = RX(deg(flex))
        R[side + 'Foot'] = RX(deg(th - flex))                   # mantem o pe plano
    # --- quadril
    if walking:
        trans = np.array([p['sway'] * s(phi), p['bob'] * c(2 * phi), 0.0])
        R['Hips'] = RY(deg(p['twist'] * s(phi))) @ RZ(deg(2.0 * s(phi)))
    else:
        trans = np.array([0.0, p['bob'] * s(phi), 0.0])
        R['Hips'] = RY(deg(p['twist'] * s(phi)))
    # --- tronco (inclina para frente e contra-gira)
    lean = p['lean'] + p['breathe'] * s(phi)
    R['Spine'] = RX(deg(lean * 0.40)) @ RY(deg(-p['twist'] * 0.5 * s(phi)))
    R['Spine1'] = RX(deg(lean * 0.30)) @ RY(deg(-p['twist'] * 0.5 * s(phi)))
    R['Spine2'] = RX(deg(lean * 0.30)) @ RY(deg(-p['twist'] * 0.4 * s(phi)))
    R['Neck'] = RX(deg(p['head'] * 0.4))
    R['Head'] = RX(deg(p['head'] * 0.6)) @ RZ(deg(3.0 * s(phi * (1 if walking else 0.5))))
    # --- bracos: pendurados, balancam contra as pernas
    arm_rot = {}
    for side, ph in (('Left', math.pi), ('Right', 0.0)):
        if walking:
            fwd = p['arm'] * s(phi + ph)
            elbow = p['elbow'] + p['elbowAmp'] * s(phi + ph + 0.8)
        else:
            fwd = p['arm'] * s(phi + (0 if side == 'Left' else 1.0))
            elbow = p['elbow'] + p['elbowAmp'] * s(phi)
        arm_rot[side] = (fwd, elbow)
        R[side + 'ForeArm'] = RX(-deg(elbow))
    return assemble(kept, index, parent, P, R, trans, arm_rot)


def assemble(kept, index, parent, P, R, trans, arm_rot):
    """Junta as rotacoes por osso (pais primeiro) nas matrizes finais de cada osso."""
    deg = math.radians
    out_sign = {s_: (1.0 if P[s_ + 'Arm'][0] > P['Hips'][0] else -1.0) for s_ in ('Left', 'Right')}
    totals = {}
    for n in kept:  # pais primeiro
        i = index[n]
        par = parent[i]
        Tp = totals[kept[par]] if par >= 0 else np.eye(4)
        pivot_w = (Tp @ np.append(P[n], 1.0))[:3]
        Rn = R[n]
        if n.endswith('Arm') and n[:-3] in ('Left', 'Right'):
            side = n[:-3]
            fore = P[side + 'ForeArm']
            d = Tp[:3, :3] @ (fore - P[n])               # direcao do braco apos o tronco mexer
            tgt = np.array([out_sign[side] * 0.10, -1.0, 0.04])
            Rn = RX(-deg(arm_rot[side][0])) @ rot_between(d, tgt)
        M = about(pivot_w, Rn) @ Tp
        if n == 'Hips':
            M = T(trans) @ M
        totals[n] = M
    return np.array([totals[n] for n in kept])


# ----------------------------------------------------------------------
# Ataque: levanta os bracos (preparacao), avanca o corpo e golpeia para baixo com as garras
# ----------------------------------------------------------------------

# (tempo 0..1, valor): interpolado com suavizacao. Angulos em graus.
ATTACK_CURVES = {
    'arm':   [(0, 0), (0.30, 150), (0.42, 35), (0.60, 35), (1.0, 0)],   # braco: 0 = pendurado, 150 = acima da cabeca
    'elbow': [(0, 14), (0.30, 40), (0.42, 8), (0.60, 12), (1.0, 14)],
    'lean':  [(0, 5), (0.30, -8), (0.42, 32), (0.60, 28), (1.0, 5)],    # tronco: negativo = para tras
    'lunge': [(0, 0), (0.30, 0), (0.42, 1), (0.60, 0.9), (1.0, 0)],     # avanco do corpo (0..1)
    'head':  [(0, 8), (0.30, 2), (0.42, 22), (0.60, 18), (1.0, 8)],
}
ATTACK_HIT = 0.42        # instante (0..1) em que o golpe acerta: o jogo aplica o dano nesse ponto
ARM_LAG = 0.03           # o braco direito atrasa um pouco (menos robotico)


def curve(name, u):
    pts = ATTACK_CURVES[name]
    u = max(0.0, min(1.0, u))
    for (t0, v0), (t1, v1) in zip(pts, pts[1:]):
        if u <= t1:
            x = 0.0 if t1 == t0 else (u - t0) / (t1 - t0)
            x = max(0.0, min(1.0, x))
            x = x * x * (3 - 2 * x)
            return v0 + (v1 - v0) * x
    return pts[-1][1]


def pose_attack(kept, index, parent, P, phi):
    deg = math.radians
    u = (phi / (2 * math.pi)) % 1.0
    R = {n: np.eye(4) for n in kept}
    lunge = curve('lunge', u)
    lean = curve('lean', u)
    head = curve('head', u)
    # pernas: a esquerda avanca, a direita fica para tras
    R['LeftUpLeg'] = RX(-deg(18 * lunge));  R['LeftLeg'] = RX(deg(14 * lunge));  R['LeftFoot'] = RX(deg(4 * lunge))
    R['RightUpLeg'] = RX(deg(12 * lunge));  R['RightLeg'] = RX(deg(6 * lunge));  R['RightFoot'] = RX(deg(-6 * lunge))
    trans = np.array([0.0, -0.02 * lunge, 0.06 * lunge])
    R['Spine'] = RX(deg(lean * 0.40))
    R['Spine1'] = RX(deg(lean * 0.30))
    R['Spine2'] = RX(deg(lean * 0.30))
    R['Neck'] = RX(deg(head * 0.4))
    R['Head'] = RX(deg(head * 0.6))
    arm_rot = {}
    for side, lag in (('Left', 0.0), ('Right', ARM_LAG)):
        fwd = curve('arm', u - lag)
        elbow = curve('elbow', u - lag)
        arm_rot[side] = (fwd, elbow)
        R[side + 'ForeArm'] = RX(-deg(elbow))
    return assemble(kept, index, parent, P, R, trans, arm_rot)


# ----------------------------------------------------------------------
# Preview (rasterizador simples por pontos, so para conferir a pose)
# ----------------------------------------------------------------------

def make_preview(path, texture, verts, tris, clips):
    from PIL import Image
    tex = np.array(Image.open(texture).convert('RGB')) if texture else None
    bones = int(round(len(clips[0][1][0]) / 16))
    pos = verts[:, :3].astype(np.float64)
    uv = verts[:, 3:5]
    bi = verts[:, 5:9].astype(int)
    wt = verts[:, 9:13]
    if tex is not None:
        h, w = tex.shape[:2]
        px = np.clip((uv[:, 0] * w).astype(int), 0, w - 1)
        py = np.clip((uv[:, 1] * h).astype(int), 0, h - 1)
        col = tex[py, px]
    else:
        col = np.full((len(pos), 3), 200, dtype=np.uint8)

    def skin(dur_frames, k):
        dur, fr = dur_frames
        M = fr[k].reshape(bones, 4, 4).transpose(0, 2, 1)  # volta para linha-coluna padrao
        out = np.zeros_like(pos)
        hp = np.hstack([pos, np.ones((len(pos), 1))])
        for j in range(4):
            mats = M[bi[:, j]]
            out += wt[:, j:j + 1] * np.einsum('nij,nj->ni', mats, hp)[:, :3]
        return out

    def render(p, view, W=300, H=520):
        img = np.full((H, W, 3), 25, dtype=np.uint8)
        z = np.full((H, W), -1e9)
        if view == 'front':
            x, d = p[:, 0], p[:, 2]
        else:  # lado: z para a direita
            x, d = p[:, 2], -p[:, 0]
        sx = ((x + 0.5) * (H * 0.9) * 0.9 + W * 0.0).astype(int)
        sx = (W / 2 + x * H * 0.8).astype(int)
        sy = (H - 20 - p[:, 1] * H * 0.8).astype(int)
        order = np.argsort(d)
        for i in order:
            for dx in (0, 1):
                for dy in (0, 1):
                    xx, yy = sx[i] + dx, sy[i] + dy
                    if 0 <= xx < W and 0 <= yy < H and d[i] >= z[yy, xx]:
                        z[yy, xx] = d[i]
                        img[yy, xx] = col[i]
        return img

    tiles = []
    n = FRAMES
    cases = [(1, 0), (1, n // 4), (3, int(n * 0.30)), (3, int(n * 0.42)), (3, int(n * 0.60)), (2, n // 4), (0, 0)]
    for ci, k in cases[:7]:
        p = skin(clips[ci], k)
        tiles.append(np.vstack([render(p, 'front'), render(p, 'side')]))
    Image.fromarray(np.hstack(tiles)).save(path)
    print("preview:", path)


if __name__ == '__main__':
    main()
