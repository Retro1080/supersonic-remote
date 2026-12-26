#!/usr/bin/env python3
import os
import re
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

CACERT_URL = "https://curl.se/ca/cacert.pem"
CERT_RE = re.compile(
    r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----",
    re.DOTALL,
)


def run_openssl(args, pem_bytes):
    res = subprocess.run(
        ["openssl", "x509"] + args,
        input=pem_bytes,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=True,
    )
    return res.stdout.decode("utf-8", errors="replace")


def main():
    if len(sys.argv) != 2:
        print(f"Usage: {sys.argv[0]} <libcore/luni/src/main/files/cacerts>")
        sys.exit(2)

    out_dir = Path(sys.argv[1])
    if not out_dir.is_dir():
        print(f"Error: target directory does not exist: {out_dir}")
        sys.exit(1)

    bundle_path = Path("/home/antigravity/supersonic-rom/scripts/cacert.pem")
    print(f"Downloading {CACERT_URL} -> {bundle_path}")
    urllib.request.urlretrieve(CACERT_URL, bundle_path)

    pem_text = bundle_path.read_text(encoding="utf-8")
    certs = CERT_RE.findall(pem_text)
    print(f"Found {len(certs)} certificates in cacert.pem")
    if len(certs) < 100:
        raise RuntimeError(f"Unexpectedly low cert count: {len(certs)}")

    # Clear existing old certs
    for entry in list(out_dir.iterdir()):
        if entry.is_file() or entry.is_symlink():
            entry.unlink()

    counts = {}
    written = 0
    for cert in certs:
        pem_bytes = (cert.strip() + "\n").encode("ascii")
        subj_hash = run_openssl(["-subject_hash_old", "-noout"], pem_bytes).strip()
        if not re.fullmatch(r"[0-9a-f]{8}", subj_hash):
            raise RuntimeError(f"Invalid subject_hash_old: {subj_hash!r}")
        idx = counts.get(subj_hash, 0)
        counts[subj_hash] = idx + 1
        target = out_dir / f"{subj_hash}.{idx}"
        text_out = run_openssl(
            ["-text", "-fingerprint", "-sha1", "-noout"], pem_bytes
        )
        target.write_text(cert.strip() + "\n" + text_out, encoding="utf-8")
        written += 1

    isrg = out_dir / "6187b673.0"
    print(f"Wrote {written} hashed CA files to {out_dir}")
    print(f"ISRG Root X1 (6187b673.0) present: {isrg.exists()}")
    if not isrg.exists():
        # Double-check whether ISRG Root X1 is under a collision suffix or different hash
        hits = []
        for p in sorted(out_dir.glob("*.[0-9]*")):
            txt = p.read_text(encoding="utf-8", errors="ignore")
            if "ISRG Root X1" in txt:
                hits.append(p.name)
        print(f"ISRG Root X1 matches: {hits}")
        if not hits:
            raise RuntimeError("ISRG Root X1 missing from generated cacerts!")


if __name__ == "__main__":
    main()
