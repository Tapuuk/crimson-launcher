#!/usr/bin/env python3
"""Writes Amethyst's LWJGL 3.3.3 GLCapabilities shim with EXT_framebuffer_blit_layers put back.

Usage: natives/lwjgl/caps-3.3.3.py <shim GLCapabilities.java> <out .java>

The shim was generated without that extension, but our 3.3.3 natives are built from upstream, whose JNI functions read
their GL entry point by index. Without the two entries every function from index 1733 on calls its neighbour two slots
down (glBindFramebufferEXT runs glGenFramebuffersEXT). Indices from 1733 move up by two and the entries go back in.
"""
import re, sys

FIRST, ADDED, OLD_SIZE = 1733, 2, 2226

src = open(sys.argv[1], encoding="utf-8").read()


def shift(m):
    n = int(m.group(0))
    return str(n + ADDED) if FIRST <= n < OLD_SIZE else m.group(0)


def one(pattern, repl, text):
    out, count = re.subn(pattern, repl, text, flags=re.S)
    if count != 1:
        sys.exit(f"expected one match for {pattern!r}, got {count}")
    return out


src = one(r"ADDRESS_BUFFER_SIZE = 2226;", f"ADDRESS_BUFFER_SIZE = {OLD_SIZE + ADDED};", src)
src = re.sub(r"(?<=caps\.get\()\d+(?=\))", shift, src)
src = re.sub(r"new int\[\] \{[^}]*\}", lambda m: re.sub(r"\b\d+\b", shift, m.group(0)), src)

src = one(r"(        glBlitFramebufferEXT;\n)",
          r"\1\n    // EXT_framebuffer_blit_layers\n    public final long\n        glBlitFramebufferLayersEXT,\n        glBlitFramebufferLayerEXT;\n", src)
src = one(r"(    public final boolean GL_EXT_framebuffer_blit;\n)",
          r"\1    /** When true, {@link EXTFramebufferBlitLayers} is supported. */\n    public final boolean GL_EXT_framebuffer_blit_layers;\n", src)
src = one(r"(        GL_EXT_framebuffer_blit = check_EXT_framebuffer_blit\(provider, caps, ext\);\n)",
          r"\1        GL_EXT_framebuffer_blit_layers = check_EXT_framebuffer_blit_layers(provider, caps, ext);\n", src)
src = one(r"(        glBlitFramebufferEXT = caps\.get\(1732\);\n)",
          r"\1        glBlitFramebufferLayersEXT = caps.get(1733);\n        glBlitFramebufferLayerEXT = caps.get(1734);\n", src)
src = one(r"(\n    private static boolean check_EXT_framebuffer_multisample\()",
          "\n    private static boolean check_EXT_framebuffer_blit_layers(FunctionProvider provider, PointerBuffer caps, Set<String> ext) {\n"
          "        if (!ext.contains(\"GL_EXT_framebuffer_blit_layers\")) {\n"
          "            return false;\n"
          "        }\n\n"
          "        return (checkFunctions(provider, caps, new int[] {\n"
          "            1733, 1734\n"
          "        },\n"
          "            \"glBlitFramebufferLayersEXT\", \"glBlitFramebufferLayerEXT\"\n"
          "        )) || reportMissing(\"GL\", \"GL_EXT_framebuffer_blit_layers\");\n"
          "    }\n\\1", src)

open(sys.argv[2], "w", encoding="utf-8").write(src)
