"""yt-dlp setup for the whole app: QuickJS runtime and imported cookies, with no yewtube session needed."""
import os
import sys


def _find_qjs():
    """QuickJS binary packaged as libqjs.so (executable from nativeLibraryDir), or None."""
    try:
        from com.chaquo.python import Python
        app = Python.getPlatform().getApplication()
        path = os.path.join(str(app.getApplicationInfo().nativeLibraryDir), "libqjs.so")
        return path if os.path.exists(path) else None
    except Exception:
        return None


def _files_dir():
    try:
        from com.chaquo.python import Python
        return str(Python.getPlatform().getApplication().getFilesDir().getAbsolutePath())
    except Exception:
        return os.environ.get("HOME", "")


def install():
    """Makes every yt_dlp.YoutubeDL created from now on use QuickJS and cookies.txt (when present).
    Safe to call more than once."""
    import yt_dlp
    if getattr(yt_dlp.YoutubeDL, "_yewdroid_patched", False):
        return True
    qjs = _find_qjs()
    files = _files_dir()
    if not qjs:
        sys.__stderr__.write("[js] libqjs.so not found: yt-dlp has no JS runtime\n")
    Base = yt_dlp.YoutubeDL

    class YoutubeDL(Base):
        _yewdroid_patched = True

        def __init__(self, params=None, auto_init=True):
            options = dict(params or {})
            if qjs:
                options.setdefault("js_runtimes", {"quickjs": {"path": qjs}})
            cookies = os.path.join(files, "cookies.txt")
            if os.path.isfile(cookies):
                options.setdefault("cookiefile", cookies)
            super().__init__(options, auto_init)

    yt_dlp.YoutubeDL = YoutubeDL
    return True
