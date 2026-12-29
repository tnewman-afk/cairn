"""Compare every APK payload entry before and after local fixture signing."""
import hashlib
import sys
import zipfile


def entries(path):
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        if len(names) != len(set(names)):
            raise SystemExit("Duplicate APK entry")
        return {name: hashlib.sha256(apk.read(name)).digest() for name in names}


if __name__ == "__main__":
    unsigned, signed = map(entries, sys.argv[1:])
    if not unsigned or unsigned != signed:
        raise SystemExit("APK contents differ")
    print(f"PASS {len(signed)} identical uncompressed payload entries")
