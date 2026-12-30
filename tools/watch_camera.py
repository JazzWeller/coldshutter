#!/usr/bin/env python3
"""See which programs write to storage while a photo is taken, including Google's camera process.

Needs only Python 3 and adb. Plug the phone in with USB debugging on, then run:

    python3 watch_camera.py            and take photos in ColdShutter during the countdown
    python3 watch_camera.py --idle     and leave the phone alone, to see what's normal

It uses Android's built-in tracer, which records every ordinary file write with the program that made it.
It gives sizes, not file names, and it misses memory-mapped writes. Use a throwaway photo: a phone with a
computer attached is not a phone to take private pictures on. Turn USB debugging off again afterwards.
"""
import argparse
import re
import subprocess
import sys
from collections import defaultdict

LINE = re.compile(r"-(?P<thread>\d+)\s+\(\s*(?P<process>\d+|-+)\)\s+\[\d+\].*?:\s+(?:f2fs_write_end|ext4_da_write_end):\s+(?P<rest>.*)$")
FILE = re.compile(r"dev\s*=?\s*\(?(\d+),(\d+)\)?,?\s+ino\s*=?\s*(\d+)")
SIZE = re.compile(r"copied\s*=?\s*(\d+)")


def parse(trace):
    """Trace text to {process id: (bytes, set of files)}."""
    total, files = defaultdict(int), defaultdict(set)
    for line in trace.splitlines():
        found = LINE.search(line)
        if not found:
            continue
        where, size = FILE.search(found["rest"]), SIZE.search(found["rest"])
        if not where or not size:
            continue
        pid = int(found["process"]) if found["process"].isdigit() else int(found["thread"])
        total[pid] += int(size[1])
        files[pid].add(where.groups())
    return {pid: (total[pid], files[pid]) for pid in total}


def parse_names(listing):
    """Output of `ps -A -o PID,NAME` to {process id: name}."""
    rows = (line.split(None, 1) for line in listing.splitlines())
    return {int(row[0]): row[1].strip() for row in rows if len(row) == 2 and row[0].isdigit()}


def is_camera(name):
    return "camera" in name.lower() and "coldshutter" not in name


def readable(size):
    return f"{size} bytes" if size < 1000 else f"{size / 1000:.0f} KB" if size < 1_000_000 else f"{size / 1e6:.1f} MB"


def report(writes, names):
    lines = []
    for pid, (size, files) in sorted(writes.items(), key=lambda item: -item[1][0]):
        name = names.get(pid, f"process {pid}")
        lines.append(f"{'>' if is_camera(name) else ' '} {readable(size):>10}  {len(files):>4} files  {name}")
    camera = [names[pid] for pid in names if is_camera(names[pid])]
    wrote = sum(writes[pid][0] for pid in writes if is_camera(names.get(pid, "")))
    lines.append("")
    if not camera:
        lines.append("No camera process was running. Open the camera in ColdShutter before the countdown ends.")
    elif wrote:
        lines.append(f"Camera processes (marked >) wrote {readable(wrote)}. A photo is usually 2 to 5 MB, a shrunken copy 50 KB or more.")
    else:
        lines.append("Camera processes wrote nothing.")
    return "\n".join(lines)


def adb(*command):
    try:
        done = subprocess.run(["adb", *command], capture_output=True, text=True, errors="replace")
    except FileNotFoundError:
        sys.exit("adb isn't installed. It comes with Android Studio, or as Google's platform-tools.")
    if done.returncode:
        sys.exit(done.stderr.strip() or "adb couldn't reach the phone.")
    return done.stdout


def main():
    options = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    options.add_argument("--seconds", type=int, default=30)
    options.add_argument("--idle", action="store_true", help="measure without taking photos")
    chosen = options.parse_args()

    names = parse_names(adb("shell", "ps", "-A", "-o", "PID,NAME"))
    print(f"Watching for {chosen.seconds} seconds. " + ("Leave the phone alone." if chosen.idle else "Take a few photos in ColdShutter now."))
    trace = adb("shell", "atrace", "-b", "16384", "-t", str(chosen.seconds), "disk")
    names.update(parse_names(adb("shell", "ps", "-A", "-o", "PID,NAME")))
    if "tracer:" not in trace:
        sys.exit("The phone didn't return a trace:\n" + trace[:500])
    print(report(parse(trace), names))


if __name__ == "__main__":
    main()
