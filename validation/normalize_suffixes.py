"""Convert the Mozilla PSL to DNS wire labels without relying on Android's IDNA version."""
from pathlib import Path
import sys

def label(s):
    return s if s.isascii() else "xn--" + s.encode("punycode").decode("ascii")

def rule(line):
    if not line or line.startswith("//"):
        return line
    prefix = "!" if line.startswith("!") else ""
    return prefix + ".".join(label(x) for x in line[len(prefix):].split("."))

if __name__ == "__main__":
    source = Path(sys.argv[1]).read_text(encoding="utf8")
    assert "// VERSION:" in source and "github.io" in source.splitlines()
    Path("app/src/main/assets/public_suffix_list.dat").write_text(
        "".join(rule(line) + "\n" for line in source.splitlines()), encoding="utf8", newline="\n")
