import hashlib
import lzma

import pytest

from scripts import assemble_android_release as assembly


def fixture(root, data=b"signed-apk-fixture", relative="downloads/release.apk"):
    (root / "apps/telephony").mkdir(parents=True)
    (root / "static/downloads").mkdir(parents=True)
    expected = hashlib.sha256(data).hexdigest()
    (root / "apps/telephony/releases.py").write_text(
        f"APK_PATH = {relative!r}\nAPK_SHA256 = {expected!r}\n"
    )
    compressed = root / "static/downloads/release.apk.xz"
    compressed.write_bytes(lzma.compress(data))
    return compressed


def test_assembly_is_exact_and_idempotent(tmp_path):
    compressed = fixture(tmp_path)
    target = assembly.assemble(tmp_path)
    assert target.read_bytes() == b"signed-apk-fixture"
    compressed.unlink()
    assert assembly.assemble(tmp_path) == target


def test_corrupt_publication_never_leaves_partial_apk(tmp_path):
    compressed = fixture(tmp_path)
    compressed.write_bytes(lzma.compress(b"different-binary"))
    with pytest.raises(ValueError, match="checksum mismatch"):
        assembly.assemble(tmp_path)
    assert not (compressed.parent / "release.apk").exists()
    assert not list(compressed.parent.glob(".android-release-*"))


def test_existing_mismatched_apk_is_preserved_and_rejected(tmp_path):
    compressed = fixture(tmp_path)
    target = compressed.parent / "release.apk"
    target.write_bytes(b"existing-different-binary")
    with pytest.raises(ValueError, match="checksum mismatch"):
        assembly.assemble(tmp_path)
    assert target.read_bytes() == b"existing-different-binary"


def test_assembly_cannot_escape_download_directory(tmp_path):
    fixture(tmp_path, relative="../../outside.apk")
    with pytest.raises(ValueError, match="within static/downloads"):
        assembly.assemble(tmp_path)
    assert not (tmp_path.parent / "outside.apk").exists()


def test_decompressed_size_is_bounded(tmp_path, monkeypatch):
    compressed = fixture(tmp_path, data=b"too-large")
    monkeypatch.setattr(assembly, "MAX_APK_BYTES", 3)
    with pytest.raises(ValueError, match="size limit"):
        assembly.assemble(tmp_path)
    assert not (compressed.parent / "release.apk").exists()
    assert not list(compressed.parent.glob(".android-release-*"))
