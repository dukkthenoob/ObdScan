generic.min.json - bundled so code descriptions work immediately, with no download needed.

Source: the OBDex project (github.com/foerbsnavi/OBDex), data dedicated to the public domain
(CC0 1.0 - see data/LICENSE-DATA in that repo). Built from that repo's
data/generic/P0xxx_enriched.yaml, P2xxx_enriched.yaml and P3xxx_enriched.yaml (the generic,
SAE-defined powertrain codes this app can actually read - this project doesn't touch body,
chassis or network modules, so those code families (B/C/U) are left out).

To keep the app small, each entry keeps only what CodeDb.kt actually reads (title, description,
common causes, symptoms, repair difficulty/cost, MIL/emissions/limp-mode flags, related codes),
in English only, dropping OBDex's German translations and its "sources"/"reviewed" metadata.

ObdSession.readPsaCmm()'s live-data feature still goes through this: a code like P0238 (read via
the normal mode 03/07/0A OBD-II port) gets looked up here regardless of which car it came from,
since OBDex's generic codes are SAE-standard and not PSA-specific.

CodeDb.download() can still fetch a fresher copy from OBDex's own published JSON at runtime, as an
optional update - it isn't required for the app to work, since this bundled copy is always there
as a fallback.
