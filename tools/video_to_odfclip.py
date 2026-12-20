#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Convert an ordinary phone video (e.g. a slow-motion recording) into an .odfclip for detector-cli.

usage: python3 video_to_odfclip.py input.mp4 output.odfclip [--fps 240] [--speed 8] [--roi x,y,w,h] [--max-width 960] [--sensor-orientation]

--sensor-orientation ignores the rotation flag of phone videos, so frames (and --roi) are in sensor
orientation like the app sees them. Without it OpenCV rotates frames upright first.

Timestamps come from the video's own frame times divided by the slow-motion factor (--speed, by default
--fps ÷ the file's frame rate, rounded; use the same value as detector-cli fuse --audio-speed). Phone videos
skip frames now and then (vid4: three gaps of 300–430 ms in file time); counting frames instead shifted the
clock by up to 0.2 s. Exposure is unknown, so the frame interval stands in for it.

Requires opencv-python (pip install opencv-python-headless).
"""
import argparse, json, struct, zlib, sys
import cv2

p = argparse.ArgumentParser()
p.add_argument("input"); p.add_argument("output")
p.add_argument("--fps", type=float, default=None, help="capture fps (slow-motion files often report playback fps)")
p.add_argument("--speed", type=float, default=None, help="slow-motion factor: file time / real time")
p.add_argument("--roi", default=None, help="x,y,w,h in the frame after --max-width scaling")
p.add_argument("--max-width", type=int, default=960)
p.add_argument("--sensor-orientation", action="store_true", help="do not apply the video rotation flag")
a = p.parse_args()
cap = cv2.VideoCapture(a.input)
if a.sensor_orientation: cap.set(cv2.CAP_PROP_ORIENTATION_AUTO, 0)
if not cap.isOpened(): sys.exit("cannot open video")
file_fps = cap.get(cv2.CAP_PROP_FPS) or 30.0
fps = a.fps or file_fps
speed = a.speed or max(1, round(fps / file_fps))
ok, frame = cap.read()
if not ok: sys.exit("no frames")
scale = min(1.0, a.max_width / frame.shape[1])
def prep(f):
    if scale < 1.0: f = cv2.resize(f, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
    return cv2.cvtColor(f, cv2.COLOR_BGR2YCrCb)
ycc = prep(frame); H, W = ycc.shape[:2]
x, y, w, h = map(int, a.roi.split(",")) if a.roi else (0, 0, W - W % 2, H - H % 2)
# The ROI is in the scaled frame (after --max-width). One that does not fit would write frames shorter than the
# header says, and every reader would see garbage.
if x < 0 or y < 0 or w <= 0 or h <= 0 or x + w > W or y + h > H:
    sys.exit(f"--roi {x},{y},{w},{h} does not fit the {W}x{H} frame (after --max-width {a.max_width}); "
             f"use coordinates of the scaled frame or a larger --max-width")
hdr = json.dumps({"version": 1, "device": "video-import", "roi": {"left": x, "top": y, "right": x + w, "bottom": y + h},
                  "fps": int(round(fps)), "notes": f"imported from {a.input}"}).encode()
frame_ns = int(1e9 / fps)
with open(a.output, "wb") as out:
    out.write(struct.pack(">iii", 0x4F444643, 1, len(hdr))); out.write(hdr)
    i = 0
    while ok:
        ycc = prep(frame)
        Y = ycc[y:y + h, x:x + w, 0].tobytes()
        Cr = cv2.resize(ycc[y:y + h, x:x + w, 1], ((w + 1) // 2, (h + 1) // 2), interpolation=cv2.INTER_AREA).tobytes()
        comp = zlib.compress(Y + Cr, 1)
        ts_ns = int(cap.get(cv2.CAP_PROP_POS_MSEC) * 1e6 / speed)
        out.write(struct.pack(">qqqqiii", ts_ns, frame_ns, frame_ns, 0, 100, h, len(comp))); out.write(comp)
        i += 1
        ok, frame = cap.read()
print(f"wrote {i} frames {w}x{h} at {fps:.1f} fps, slow-motion ×{speed:g} → {a.output}")
