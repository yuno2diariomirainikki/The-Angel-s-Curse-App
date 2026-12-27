"""Leitor minimo de FBX binario (versao 7.x). Devolve uma arvore de nos."""
import struct, zlib

class Node:
    __slots__ = ("name", "props", "children")
    def __init__(self, name):
        self.name = name
        self.props = []
        self.children = []
    def find(self, name):
        return [c for c in self.children if c.name == name]
    def first(self, name):
        for c in self.children:
            if c.name == name:
                return c
        return None

def _read_prop(data, pos):
    t = chr(data[pos]); pos += 1
    if t == 'Y':
        return struct.unpack_from('<h', data, pos)[0], pos + 2
    if t == 'C':
        return data[pos] != 0, pos + 1
    if t == 'I':
        return struct.unpack_from('<i', data, pos)[0], pos + 4
    if t == 'F':
        return struct.unpack_from('<f', data, pos)[0], pos + 4
    if t == 'D':
        return struct.unpack_from('<d', data, pos)[0], pos + 8
    if t == 'L':
        return struct.unpack_from('<q', data, pos)[0], pos + 8
    if t in 'fdliub' or t == 'b':
        n, enc, clen = struct.unpack_from('<III', data, pos); pos += 12
        fmt = {'f': 'f', 'd': 'd', 'l': 'q', 'i': 'i', 'b': 'b'}[t]
        size = struct.calcsize(fmt)
        if enc == 1:
            raw = zlib.decompress(data[pos:pos + clen])
        else:
            raw = data[pos:pos + clen]
        pos += clen
        return list(struct.unpack('<%d%s' % (n, fmt), raw[:n * size])), pos
    if t == 'S':
        n = struct.unpack_from('<I', data, pos)[0]; pos += 4
        return data[pos:pos + n].decode('utf-8', 'replace'), pos + n
    if t == 'R':
        n = struct.unpack_from('<I', data, pos)[0]; pos += 4
        return bytes(data[pos:pos + n]), pos + n
    raise ValueError("tipo de propriedade desconhecido: %r" % t)

def parse(path):
    data = open(path, 'rb').read()
    assert data[:20] == b'Kaydara FBX Binary  ', "nao e FBX binario"
    version = struct.unpack_from('<I', data, 23)[0]
    wide = version >= 7500
    pos = 27
    root = Node("root")

    def read_node(pos):
        if wide:
            end, nprops, plen = struct.unpack_from('<QQQ', data, pos); pos += 24
        else:
            end, nprops, plen = struct.unpack_from('<III', data, pos); pos += 12
        nlen = data[pos]; pos += 1
        if end == 0:
            return None, pos
        name = data[pos:pos + nlen].decode('utf-8', 'replace'); pos += nlen
        node = Node(name)
        for _ in range(nprops):
            v, pos = _read_prop(data, pos)
            node.props.append(v)
        while pos < end:
            child, pos = read_node(pos)
            if child is None:
                break
            node.children.append(child)
        return node, end

    while pos < len(data) - 200:
        n, pos2 = read_node(pos)
        if n is None:
            break
        root.children.append(n)
        pos = pos2
    return root, version
