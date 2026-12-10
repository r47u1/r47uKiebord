# Dictionary sources

`bn.combined` is the source of truth for the Bengali dictionary
(`feature/ime/src/main/assets/dictionaries/bn.dict`).

- Rebuilt from OPUS OpenSubtitles bn (conversational register) and
  OPUS WikiMatrix bn / Wikipedia, merged with real unigram frequencies,
  bigram followers, and trigram followers (28,174 two-word-context pairs)
  for longer-context prediction. License: CC BY-SA 4.0 (see metadata
  header in the file).
- Build/audit tool: `tools/build_bn_dict.py` (corpus pipeline) and
  `tools/compile_bn_dict.py` (`.combined` → `.dict` compiler, byte-identical
  to the Rust `compile_dict`).
- `bn.dict` is KBDC v6 (trigram sections); dictionaries without trigrams
  still compile to v5 and the reader accepts v4/v5/v6.
- CI regenerates `bn.dict` from this file on every build
  (`.github/workflows/test.yml`), and `dictionary-sync.yml` commits the
  regenerated binary back to the branch.

To update the dictionary, edit `bn.combined` (or rerun the pipeline) and
push; do not edit `bn.dict` by hand.
