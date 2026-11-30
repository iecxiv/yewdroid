"""Encoding presets for audio downloads: which files a preset accepts, its FFmpeg arguments and a check of FFmpeg."""
import os
import re
import shlex
import subprocess


def accepts(profile, extension):
    return profile.get("ext") != "COPY" and extension in profile.get("valid", "").split(",")


def arguments(profile, source, output):
    tokens = shlex.split(profile.get("command", ""))
    if not tokens or tokens[0] != "ENCODER_PATH":
        raise RuntimeError("The profile must start with ENCODER_PATH")
    if "IN" not in tokens or not any(token in ("OUT", "OUT.EXT") for token in tokens):
        raise RuntimeError("The profile does not declare input and output")
    extension = profile.get("ext", "")
    if not re.fullmatch(r"[a-zA-Z0-9]+", extension):
        raise RuntimeError("Invalid profile extension")
    replacements = {"IN": source, "OUT": os.path.splitext(output)[0], "OUT.EXT": output}
    return [replacements.get(token, token) for token in tokens[1:]]


def validate(profile):
    from android_ffmpeg import binaries
    ffmpeg, ffprobe = binaries()
    for path in (ffmpeg, ffprobe):
        subprocess.run([path, "-version"], check=True, capture_output=True, timeout=15)
    tokens = arguments(profile, "input", "output." + profile.get("ext", ""))
    codec = None
    for flag in ("-codec:a", "-c:a", "-acodec"):
        if flag in tokens:
            index = tokens.index(flag) + 1
            if index >= len(tokens):
                raise RuntimeError("Profile has no encoder")
            codec = tokens[index]
            break
    if codec and codec != "copy":
        result = subprocess.run([ffmpeg, "-hide_banner", "-encoders"], check=True,
                                capture_output=True, text=True, timeout=20)
        if not re.search(r"^\s*[A-Z.]+\s+" + re.escape(codec) + r"\s", result.stdout, re.MULTILINE):
            raise RuntimeError("Required encoder is missing: " + codec)
