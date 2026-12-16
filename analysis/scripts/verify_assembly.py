"""Assemble TC32 listings in temporary storage and verify their recorded hashes."""
from functools import lru_cache
import hashlib
import os
from pathlib import Path
import platform
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
DEPS = ROOT / "firmware/.deps"
DIGESTS = {
    "boot": "b4fdbacbff1849187f48160d0c5c6b1c3931f678718eed4fc54548fc5926803c",
    "application": "44dfe9789cd6baf2392a986b445091cb93988d2e4079ed9b97ac2e004691c7b6",
}


@lru_cache(maxsize=2)
def assemble(name):
    expected = DIGESTS[name]
    source = ROOT / "analysis/recovered" / name / (name + ".s")
    env = os.environ.copy()
    runner = []
    if platform.system() == "Darwin":
        runner = [DEPS / "blink", "-jm"]
        env.update(LD_BIND_NOW="1", BLINK_OVERLAYS=str(DEPS / "linux") + ":", MALLOC_MMAP_THRESHOLD_="0")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        env["TMPDIR"] = tmp
        for tool, args in (("as", ["-o", "image.o", source]),
                           ("ld", ["-Ttext", "0", "-e", "0", "-o", "image.elf", "image.o"]),
                           ("objcopy", ["-j", ".text", "-O", "binary", "image.elf", "section"])):
            program = DEPS / "tc32/bin" / ("tc32-elf-" + tool)
            if not program.is_file() or (runner and not runner[0].is_file()):
                raise FileNotFoundError("Set up the TC32 toolchain as described in BUILD.md")
            subprocess.run([*runner, program, *args], env=env, cwd=work, check=True)
        data = (work / "section").read_bytes()
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"{name}: assembly checksum mismatch")
    return data


if __name__ == "__main__":
    for name, digest in DIGESTS.items():
        print(name, len(assemble(name)), digest)
