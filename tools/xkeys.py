#!/usr/bin/env python3
"""Send key presses to the focused X window (test helper, no xdotool needed).

  xkeys.py 'text' [more ...]   types each character
  Special tokens: {ctrl+a} {Return} {Escape} {Space} {Tab} {Up} {Down} {Left} {Right} {BackSpace}
                  {sleep:0.5}  pause
"""
import ctypes
import re
import sys
import time

x11 = ctypes.CDLL('libX11.so.6')
xtst = ctypes.CDLL('libXtst.so.6')
x11.XOpenDisplay.restype = ctypes.c_void_p
x11.XStringToKeysym.restype = ctypes.c_ulong
x11.XKeysymToKeycode.argtypes = [ctypes.c_void_p, ctypes.c_ulong]
x11.XFlush.argtypes = [ctypes.c_void_p]
xtst.XTestFakeKeyEvent.argtypes = [ctypes.c_void_p, ctypes.c_uint, ctypes.c_int, ctypes.c_ulong]
dpy = x11.XOpenDisplay(None)
SHIFT = x11.XKeysymToKeycode(dpy, x11.XStringToKeysym(b'Shift_L'))
NAMES = {' ': 'space', '\n': 'Return', '.': 'period', ',': 'comma', '-': 'minus', '/': 'slash',
         '<': 'less', '>': 'greater', '?': 'question', '!': 'exclam', '@': 'at', '#': 'numbersign',
         '$': 'dollar', '%': 'percent', '^': 'asciicircum', '&': 'ampersand', '*': 'asterisk',
         '(': 'parenleft', ')': 'parenright', '=': 'equal', '+': 'plus', ';': 'semicolon',
         ':': 'colon', "'": 'apostrophe', '"': 'quotedbl', '_': 'underscore', '~': 'asciitilde'}
SHIFTED = set('ABCDEFGHIJKLMNOPQRSTUVWXYZ<>?!@#$%^&*()+:"_~')


def press(keysym_name, shift=False):
    code = x11.XKeysymToKeycode(dpy, x11.XStringToKeysym(keysym_name.encode()))
    if shift:
        xtst.XTestFakeKeyEvent(dpy, SHIFT, 1, 0)
    xtst.XTestFakeKeyEvent(dpy, code, 1, 0)
    xtst.XTestFakeKeyEvent(dpy, code, 0, 0)
    if shift:
        xtst.XTestFakeKeyEvent(dpy, SHIFT, 0, 0)
    x11.XFlush(dpy)
    time.sleep(0.04)


for arg in sys.argv[1:]:
    for tok in re.findall(r'\{[^}]+\}|.', arg, re.S):
        if tok.startswith('{sleep:'):
            time.sleep(float(tok[7:-1]))
        elif tok.startswith('{ctrl+'):
            ctrl = x11.XKeysymToKeycode(dpy, x11.XStringToKeysym(b'Control_L'))
            xtst.XTestFakeKeyEvent(dpy, ctrl, 1, 0)
            press(tok[6:-1])
            xtst.XTestFakeKeyEvent(dpy, ctrl, 0, 0)
            x11.XFlush(dpy)
        elif tok.startswith('{'):
            press(tok[1:-1])
        else:
            press(NAMES.get(tok, tok), tok in SHIFTED)
