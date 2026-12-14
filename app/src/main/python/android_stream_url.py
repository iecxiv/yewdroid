"""Gets a playable stream URL with yt-dlp, for the videos NewPipe Extractor cannot resolve (for example the
made-for-kids ones). Called from NewPipeClient.resolve when NewPipe fails."""
import json


def _format(want_video, max_height, audio_format, video_format):
    """yt-dlp format selector that gives ONE stream (no merging), as ExoPlayer plays a single URL."""
    audio_ext = "" if audio_format in ("", "auto") else "[ext=%s]" % audio_format
    video_ext = "" if video_format in ("", "auto") else "[ext=%s]" % video_format
    limit = "[height<=%d]" % max_height
    if want_video:
        # A video with sound inside the limit (the chosen format first); otherwise the sound only.
        return "b%s%s/b%s/ba%s/ba" % (limit, video_ext, limit, audio_ext)
    # The sound only; when there is no such stream, a video with sound inside the limit.
    return "ba%s/ba/b%s" % (audio_ext, limit)


def resolve(video_id, want_video, max_height, audio_format, video_format):
    """Returns a JSON text: url, title, author, length (seconds), has_video and height."""
    import android_ytdlp
    android_ytdlp.install()
    import yt_dlp

    options = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "skip_download": True,
        "socket_timeout": 20,
        "format": _format(bool(want_video), int(max_height), str(audio_format).lower(), str(video_format).lower()),
    }
    with yt_dlp.YoutubeDL(options) as ydl:
        info = ydl.extract_info("https://www.youtube.com/watch?v=%s" % video_id, download=False)
    if info.get("entries"):
        info = next(iter(info["entries"]))
    url = info.get("url")
    if not url:
        raise RuntimeError("yt-dlp gave no single stream for %s" % video_id)
    has_video = (info.get("vcodec") or "none") != "none"
    return json.dumps({
        "url": url,
        "title": info.get("title") or "",
        "author": info.get("uploader") or info.get("channel") or "",
        "length": int(info.get("duration") or 0),
        "has_video": has_video,
        "height": int(info.get("height") or 0),
    })
