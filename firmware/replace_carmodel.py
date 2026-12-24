#!/usr/bin/env python3
"""Replace the cluster car-model layer set (NomCar*.png) and repack.

Usage: python3 replace_carmodel.py <dir-with-NomCar-pngs> [base_update.bin]
Any N*.png / NomCar*.png in <dir> whose basename matches an existing
assets/default/raw/images/xx/<name>.png will replace that asset.
Outputs update_carmodel.bin + cluster_ICsystem_carmodel.zip
"""
import hashlib, os, struct, sys, zipfile
import repack

def main():
    d = sys.argv[1]
    base = sys.argv[2] if len(sys.argv) > 2 else "update_final.bin"
    blob = open(base, "rb").read()
    fw = repack.Firmware(blob)
    names = [a[0] for a in fw.assets if "/images/xx/NomCar" in a[0]]
    replaced = 0
    for name in names:
        bn = name.split("/")[-1]
        p = os.path.join(d, bn)
        if os.path.isfile(p):
            fw.set_asset(name, open(p, "rb").read())
            replaced += 1
    print("replaced", replaced, "of", len(names), "NomCar assets")
    if replaced == 0:
        print("nothing matched (expects NomCar*.png filenames)")
        return
    out = fw.rebuild()
    open("update_carmodel.bin", "wb").write(out)
    mcu = open("mcuapp.bin", "rb").read()
    with zipfile.ZipFile("cluster_ICsystem_carmodel.zip", "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("mcuapp.bin", mcu)
        z.writestr("update.bin", out)
    zb = open("cluster_ICsystem_carmodel.zip", "rb").read()
    print("update_carmodel.bin", len(out), "B; zip", len(zb), "B md5", hashlib.md5(zb).hexdigest())

if __name__ == "__main__":
    main()
