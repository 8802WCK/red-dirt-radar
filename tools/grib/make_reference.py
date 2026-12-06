#!/usr/bin/env python3
"""v0.4.5 (P0-8): reference values for the GRIB2 reader tests, made with ECMWF ecCodes (pip install eccodes eccodeslib).
Box-only tool; the output (app/src/test/resources/grib2_reference.json) is checked in so the unit tests need no ecCodes.
For each fixture: grid shape, packing, stats, first/last grid point lat/lon, and 40 sampled values (fixed indices + Yukon)."""
import eccodes, json, sys, os, math
fx = sys.argv[1]; out = sys.argv[2]
files = ["grib/hrrr-20261112-12z-f01-TMP2m.grib2", "grib/hrrr-20261112-12z-f01-UGRD10m.grib2", "grib/hrrr-20261112-12z-f01-VGRD10m.grib2",
         "grib/gfs-20261112-12z-f003-PRMSL.grib2", "grib/gfs-20261112-12z-f003-UGRD10m.grib2"]
YUKON = (35.5067, -97.7625)
res = {"tool": "ecCodes " + eccodes.codes_get_api_version(), "fixtures": []}
for rel in files:
    with open(os.path.join(fx, rel), "rb") as fh:
        h = eccodes.codes_grib_new_from_file(fh)
        g = lambda k: eccodes.codes_get(h, k)
        vals = eccodes.codes_get_values(h); n = len(vals)
        lats = eccodes.codes_get_array(h, "latitudes"); lons = eccodes.codes_get_array(h, "longitudes")
        idx = sorted(set([0, 1, n // 7, n // 3, n // 2, n // 2 + 1, (2 * n) // 3, n - 2, n - 1] + [(i * 104729) % n for i in range(1, 30)]))
        # nearest grid point to Yukon, OK (plain distance on lat / cos-scaled lon; fine at this scale)
        best = min(range(n), key=lambda i: (lats[i] - YUKON[0]) ** 2 + (((lons[i] + 180) % 360 - 180 - YUKON[1]) * math.cos(math.radians(YUKON[0]))) ** 2)
        d = {"file": rel, "shortName": g("shortName"), "discipline": g("discipline"), "category": g("parameterCategory"), "number": g("parameterNumber"),
             "gridTemplate": g("gridDefinitionTemplateNumber"), "dataTemplate": g("dataRepresentationTemplateNumber"),
             "ni": g("Ni"), "nj": g("Nj"), "n": n, "refTime": "%08d%04d" % (g("dataDate"), g("dataTime")), "forecastHours": g("forecastTime"),
             "min": float(min(vals)), "max": float(max(vals)), "mean": float(sum(vals) / n),
             "lat0": float(lats[0]), "lon0": float(lons[0]), "latN": float(lats[-1]), "lonN": float(lons[-1]),
             "samples": [[i, float(vals[i]), float(lats[i]), float(lons[i])] for i in idx],
             "yukon": [best, float(vals[best]), float(lats[best]), float(lons[best])]}
        res["fixtures"].append(d); eccodes.codes_release(h)
json.dump(res, open(out, "w"), indent=1)
print("wrote", out)
