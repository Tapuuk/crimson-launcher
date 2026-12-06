#!/usr/bin/env python3
"""Checks every ELF file given (or found under given directories) for 16 KB page compatibility.

Pass: every PT_LOAD has p_align >= 0x4000, and PT_GNU_RELRO ends on a 16 KB boundary or no
writable LOAD continues inside the last 16 KB page of RELRO (the linker would mprotect that page read-only).
Prints one line per file and exits 1 if any file fails.
"""
import os, struct, sys

PAGE = 0x4000

def phdrs(path):
    with open(path, 'rb') as f:
        h = f.read(64)
        if h[:4] != b'\x7fELF':
            return None
        is64 = h[4] == 2
        end = '<' if h[5] == 1 else '>'
        if is64:
            phoff, = struct.unpack_from(end + 'Q', h, 32)
            phentsize, phnum = struct.unpack_from(end + 'HH', h, 54)
        else:
            phoff, = struct.unpack_from(end + 'I', h, 28)
            phentsize, phnum = struct.unpack_from(end + 'HH', h, 42)
        etype, = struct.unpack_from(end + 'H', h, 16)
        f.seek(phoff)
        out = []
        for _ in range(phnum):
            e = f.read(phentsize)
            if is64:
                t, fl, off, va, pa, fsz, msz, al = struct.unpack_from(end + 'IIQQQQQQ', e)
            else:
                t, off, va, pa, fsz, msz, fl, al = struct.unpack_from(end + 'IIIIIIII', e)
            out.append((t, fl, off, va, fsz, msz, al))
        return etype, is64, out

def check(path):
    r = phdrs(path)
    if r is None:
        return None
    etype, is64, ph = r
    loads = [p for p in ph if p[0] == 1]
    if not loads:
        return None
    minalign = min(p[6] for p in loads)
    problems = []
    if minalign < PAGE:
        problems.append('p_align=%#x' % minalign)
    for p in ph:
        if p[0] == 0x6474e552:
            relro_end = p[3] + p[5]
            if relro_end % PAGE:
                page_end = (relro_end + PAGE - 1) & ~(PAGE - 1)
                for l in loads:
                    if l[1] & 2 and l[3] + l[5] > relro_end and l[3] < page_end:
                        problems.append('relro_end=%#x shares a 16K page with RW data' % relro_end)
                        break
    return minalign, problems, ('64' if is64 else '32')

def files(args):
    for a in args:
        if os.path.isdir(a):
            for root, _, names in os.walk(a):
                for n in sorted(names):
                    p = os.path.join(root, n)
                    if os.path.isfile(p) and not os.path.islink(p):
                        yield p
        else:
            yield a

bad = 0
for p in files(sys.argv[1:]):
    r = check(p)
    if r is None:
        continue
    minalign, problems, bits = r
    status = 'OK  ' if not problems else 'FAIL'
    bad += bool(problems)
    print('%s %-6s elf%s %s %s' % (status, hex(minalign), bits, p, '; '.join(problems)))
sys.exit(1 if bad else 0)
