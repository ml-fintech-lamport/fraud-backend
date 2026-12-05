"""Load the console configured by Compose from the registry or its public release."""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
REGISTRY = "ghcr.io/ml-fintech-lamport/fraud-frontend"
RELEASES = "https://github.com/ml-fintech-lamport/fraud-frontend/releases/download"


def load_console():
    config = subprocess.check_output(
        ["docker", "compose", "--profile", "apps", "--profile", "console", "config", "--format", "json"], cwd=ROOT
    )
    image = json.loads(config)["services"]["frontend"]["image"]
    if subprocess.run(["docker", "image", "inspect", image],
                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
        return
    pull = subprocess.run(["docker", "pull", image])
    if pull.returncode == 0:
        return
    version = re.fullmatch(re.escape(REGISTRY) + r":(\d+\.\d+\.\d+)", image)
    if not version:
        pull.check_returncode()
    machine = subprocess.check_output(["docker", "info", "--format", "{{.Architecture}}"], text=True).strip()
    arch = {"x86_64": "amd64", "amd64": "amd64", "aarch64": "arm64", "arm64": "arm64"}.get(machine)
    if not arch:
        raise SystemExit(f"The console release has no image archive for {machine}.")

    base = f"{RELEASES}/v{version.group(1)}"
    name = f"fraud-frontend-linux-{arch}.tar.gz"
    print(f"Loading {name} from the public frontend release.", flush=True)
    with urlopen(base + "/SHA256SUMS", timeout=60) as response:
        checksums = (line.split() for line in response.read().decode("ascii").splitlines())
        expected = next((digest for digest, filename in checksums if filename == name), None)
    if not expected:
        raise SystemExit(f"The release has no checksum for {name}.")
    with tempfile.TemporaryDirectory() as directory:
        archive = Path(directory) / name
        checksum = hashlib.sha256()
        with urlopen(f"{base}/{name}", timeout=90) as response, archive.open("wb") as out:
            while chunk := response.read(1024 * 1024):
                checksum.update(chunk)
                out.write(chunk)
        if checksum.hexdigest() != expected:
            raise SystemExit(f"The downloaded {name} failed its SHA-256 check.")
        subprocess.run(["docker", "load", "--input", str(archive)], check=True)
    subprocess.run(["docker", "image", "inspect", image], check=True, stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    load_console()
