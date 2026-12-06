# 11.2 match asset index audit

This offline research tool correlates paths explicitly present in the pinned
11.2 engine binary with chunk IDs from the ten saved 11.2 IoStore indexes.
It verifies the engine hash and the indexes against the supplied manifest. It
does not decrypt the asset directory, read the `.ucas` contents, or prove which
items the engine loads. Other asset names may be built dynamically or recorded
only in other assets. Do not use this output as a list of files safe to remove.

Install `requirements.txt` in a user-owned environment. `strings` is also
required. Pass the user's own binary and locally held archive explicitly:

```sh
python3 tools/match-asset-audit/asset_audit.py \
  --engine /path/to/verified/libUE4.so \
  --archive /path/to/verified/match-resources.zip \
  --manifest app/src/main/assets/game-host/match-resources-11.2.0.tsv \
  --output /path/to/new/audit.json
python3 -m unittest discover -s tools/match-asset-audit -p 'test_*.py'
```

To compare the older partial-match read profile with the new version:

```sh
python3 tools/match-asset-audit/compare_old_reads.py \
  --old-manifest app/src/main/assets/game-host/match-resources-11.1.1.tsv \
  --old-profile tests/evidence/headless-rendering-20261116/full-resource-match-read-ranges.json \
  --old-index-dir /path/to/preserved/old/indexes \
  --new-manifest app/src/main/assets/game-host/match-resources-11.2.0.tsv \
  --new-archive /path/to/verified/match-resources.zip \
  --output /path/to/new/comparison.json
```

The output path must not exist. Only `.utoc` indexes and matching `.ucas`
lengths are checked against the supplied manifest; it does not hash `.ucas`
files. The directory index is encrypted. Package IDs use the lowercase
UTF-16LE package path and CityHash64, following CUE4Parse's `FPackageId`.
The indexed logical ranges and compressed-block table follow CUE4Parse's
`FIoStoreTocResource`, `FIoOffsetAndLength` and
`FIoStoreTocCompressedBlockEntry` definitions.
The upstream definitions are available in the
[CUE4Parse IoStore objects](https://github.com/FabianFG/CUE4Parse/tree/master/CUE4Parse/UE4/IO/Objects).

In the December 6 local audit, 549 explicit engine paths matched 141,696
distinct IDs in the ten indexes. Those included the match-preloading and
match-widget tables inside `pc1000_mobile_and`. This is a starting point for
tracing dependencies, not evidence those tables alone are enough for halftime.
The earlier 11.1.1 partial-match read trace is not a complete 11.2 profile.
There is no smaller match-resource download or APK produced by this audit.

A separate local comparison checked the four preserved 11.1.1 indexes against
the old partial-match read trace and the ten verified 11.2 indexes. Of 5,274
distinct old chunk IDs whose compressed blocks intersected rounded old read
ranges, 5,217 were present in the ten new indexes and 57 were not found there.
The old trace covers only four of the 21 old packs in this comparison. Matching
IDs do not prove identical contents or that the new match uses those chunks,
and the other IDs may be needed for later match events or different squads.
