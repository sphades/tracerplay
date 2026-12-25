#!/usr/bin/env python3
"""Press-to-picture latency from a mock dash run.

Reads RUN/presses.tsv (when each button went down), RUN/frames.tsv (when each video message arrived)
and RUN/video.h264 (the messages themselves, in the same order). For each press, the reference is the
last frame that arrived before the button went down; the press's latency is the time until the first
later frame in which more than CHANGED_SHARE of pixels differ from it by more than PIXEL_DELTA.
This times the whole path the rider waits on except the dash's own decoder: the dash's button event,
the app, the iPhone redrawing CarPlay, decoding, re-encoding and the link to the dash.

With --moves, each press instead reports how many separate picture changes (focus moves) happened
from button down until 0.5 s after it came up: one for a tap, several when a held direction repeats.

usage: latency.py RUN_DIR [--since MONOTONIC_SECONDS] [--moves]
"""
import argparse, os, statistics, subprocess, sys

W, H = 160, 90
PIXEL_DELTA = 25
CHANGED_SHARE = 0.003
GIVE_UP_S = 3.0


AUD = b"\x00\x00\x00\x01\x09\xf0"  # access unit delimiter: marks where each dash message's picture starts


def frames(run):
    """Each decoded picture with the arrival time of the dash message it came in. Each message is one
    picture (the app sends one access unit per message); an AUD in front of each makes ffmpeg's frame
    split follow the messages, which its own parser does not always do."""
    with open(os.path.join(run, "frames.tsv")) as f:
        rows = [line.split("\t") for line in f if line.strip()]
    times = [float(r[0]) for r in rows]
    with open(os.path.join(run, "video.h264"), "rb") as f:
        data = f.read()
    out, off = bytearray(), 0
    for r in rows:
        size = int(r[1])
        out += AUD + data[off:off + size]
        off += size
    raw = subprocess.run(
        ["ffmpeg", "-v", "error", "-f", "h264", "-i", "-", "-fps_mode", "passthrough",
         "-vf", "scale=%d:%d,format=gray" % (W, H), "-f", "rawvideo", "-"],
        input=bytes(out), capture_output=True, check=True).stdout
    pics = [raw[i:i + W * H] for i in range(0, len(raw), W * H)]
    if len(pics) != len(times):
        sys.exit("frames.tsv has %d messages but they decode to %d pictures" % (len(times), len(pics)))
    return times, pics


def changed(a, b):
    return sum(1 for x, y in zip(a, b) if abs(x - y) > PIXEL_DELTA) / (W * H)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("run")
    ap.add_argument("--since", type=float, default=0.0, help="ignore presses before this monotonic time")
    ap.add_argument("--moves", action="store_true", help="count focus moves during each press instead of latency")
    args = ap.parse_args()
    presses = []
    with open(os.path.join(args.run, "presses.tsv")) as f:
        for line in f:
            t, name, mode, hold = line.rstrip("\n").split("\t")
            if float(t) >= args.since:
                presses.append((float(t), name, mode, int(hold)))
    times, pics = frames(args.run)
    if args.moves:
        for t, name, mode, hold in presses:
            window = [i for i, ft in enumerate(times) if t <= ft <= t + hold / 1000 + 0.5]
            before = [i for i, ft in enumerate(times) if ft < t]
            if not window or not before:
                continue
            last, moves, at = pics[before[-1]], 0, []
            for i in window:
                if changed(last, pics[i]) > CHANGED_SHARE:
                    moves += 1; at.append("%.0f" % ((times[i] - t) * 1000)); last = pics[i]
            print("%-9s hold %4d ms   %2d moves   at ms: %s" % (name, hold, moves, " ".join(at)))
        return
    out, missed = [], 0
    for t, name, mode, hold in presses:
        before = [i for i, ft in enumerate(times) if ft < t]
        if not before:
            continue
        ref = pics[before[-1]]
        hit = next((i for i in range(before[-1] + 1, len(times))
                    if times[i] - t <= GIVE_UP_S and changed(ref, pics[i]) > CHANGED_SHARE), None)
        if hit is None:
            missed += 1
            print("%-9s hold %3d ms   no change within %.0f s" % (name, hold, GIVE_UP_S))
            continue
        ms = (times[hit] - t) * 1000
        out.append(ms)
        print("%-9s hold %3d ms   %6.0f ms   (%.1f %% of pixels)" % (name, hold, ms, changed(ref, pics[hit]) * 100))
    if out:
        out.sort()
        p90 = out[min(len(out) - 1, int(round(0.9 * (len(out) - 1))))]
        print("presses %d  changed %d  missed %d  median %.0f ms  p90 %.0f ms  min %.0f  max %.0f"
              % (len(presses), len(out), missed, statistics.median(out), p90, out[0], out[-1]))
    else:
        print("presses %d  none changed the picture" % len(presses))


if __name__ == "__main__":
    main()
