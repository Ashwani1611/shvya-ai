"""Restore the immutable signed APK from lossless repository storage."""

import ast
import hashlib
import lzma
import os
from pathlib import Path
import re
import tempfile


MAX_APK_BYTES = 128 * 1024 * 1024


def assemble(root=None):
    root = Path(root) if root is not None else Path(__file__).resolve().parents[1]
    metadata = ast.parse((root / "apps/telephony/releases.py").read_text())
    values = {
        node.targets[0].id: ast.literal_eval(node.value)
        for node in metadata.body
        if isinstance(node, ast.Assign)
        and len(node.targets) == 1
        and isinstance(node.targets[0], ast.Name)
        and node.targets[0].id in {"APK_PATH", "APK_SHA256"}
    }
    relative, expected = values["APK_PATH"], values["APK_SHA256"]
    base = (root / "static/downloads").resolve()
    target = (root / "static" / relative).resolve()
    if not target.is_relative_to(base) or target.suffix != ".apk":
        raise ValueError("Android APK path must remain within static/downloads.")
    if not re.fullmatch(r"[0-9a-f]{64}", expected):
        raise ValueError("Invalid Android APK checksum.")
    if target.exists():
        with target.open("rb") as existing:
            actual = hashlib.file_digest(existing, "sha256").hexdigest()
        if actual != expected:
            raise ValueError("Existing Android APK checksum mismatch.")
        return target

    compressed = Path(str(target) + ".xz")
    temporary = None
    try:
        with lzma.open(compressed, "rb") as source, tempfile.NamedTemporaryFile(
            dir=base, prefix=".android-release-", delete=False,
        ) as output:
            temporary = Path(output.name)
            digest, size = hashlib.sha256(), 0
            while chunk := source.read(1024 * 1024):
                size += len(chunk)
                if size > MAX_APK_BYTES:
                    raise ValueError("Android APK exceeds assembly size limit.")
                digest.update(chunk)
                output.write(chunk)
        if digest.hexdigest() != expected:
            raise ValueError("Compressed Android APK checksum mismatch.")
        temporary.chmod(0o644)
        os.replace(temporary, target)
        return target
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    print(f"Verified signed Android APK: {assemble()}")
