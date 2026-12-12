"""Exercise the actual deploy preflight against disposable certificates."""

from pathlib import Path
import os
import shutil
import subprocess
from textwrap import dedent

import pytest


ROOT = Path(__file__).resolve().parents[1]


def _preflight():
    workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
    start = workflow.index('            echo "Checking existing TLS certificate')
    end = workflow.index('            echo "Validating Docker Compose', start)
    assert end < workflow.index('            docker compose build web')
    return dedent(workflow[start:end])


@pytest.mark.skipif(not shutil.which("openssl"), reason="OpenSSL required")
@pytest.mark.parametrize("legacy_exit_status", [False, True])
@pytest.mark.parametrize("scenario", ["valid", "missing", "wrong_host", "wrong_key"])
def test_certificate_preflight_rejects_unusable_tls_before_rollout(
    tmp_path, scenario, legacy_exit_status,
):
    lineage = tmp_path / "nginx/certbot/conf/live/renamed-certificate-0001"
    lineage.mkdir(parents=True)
    config = tmp_path / "nginx/conf.d/dashboard.conf"
    config.parent.mkdir(parents=True)
    config.write_text(
        "ssl_certificate /etc/letsencrypt/live/shvya-ai.in/fullchain.pem;\n"
        "ssl_certificate_key /etc/letsencrypt/live/shvya-ai.in/privkey.pem;\n"
    )
    if scenario != "missing":
        hostname = "other.invalid" if scenario == "wrong_host" else "shvya-ai.in"
        subprocess.run(
            [
                "openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                "-keyout", str(lineage / "privkey.pem"),
                "-out", str(lineage / "fullchain.pem"), "-days", "2",
                "-subj", f"/CN={hostname}",
                "-addext", f"subjectAltName=DNS:{hostname}",
            ],
            check=True, capture_output=True,
        )
        if scenario == "wrong_key":
            subprocess.run(
                ["openssl", "genpkey", "-algorithm", "RSA", "-out",
                 str(lineage / "privkey.pem"), "-pkeyopt", "rsa_keygen_bits:2048"],
                check=True, capture_output=True,
            )
    environment = os.environ.copy()
    if legacy_exit_status:
        # Older OpenSSL reports hostname mismatch in stdout but exits zero.
        executable = shutil.which("openssl")
        bin_dir = tmp_path / "bin"
        bin_dir.mkdir()
        wrapper = bin_dir / "openssl"
        wrapper.write_text(
            f'#!/bin/sh\n"{executable}" "$@"\nstatus=$?\n'
            'case " $* " in *" -checkhost "*) exit 0 ;; esac\nexit "$status"\n'
        )
        wrapper.chmod(0o700)
        environment["PATH"] = f"{bin_dir}{os.pathsep}{environment['PATH']}"
    result = subprocess.run(
        ["bash", "-eu", "-c", _preflight()], cwd=tmp_path,
        capture_output=True, text=True, env=environment,
    )
    assert result.returncode == (0 if scenario == "valid" else 1)
    if scenario == "valid":
        assert "/live/renamed-certificate-0001/" in config.read_text()
    else:
        assert "services have not been restarted" in result.stdout
        assert "/live/shvya-ai.in/" in config.read_text()
