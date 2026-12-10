#!/usr/bin/env python3
"""Rebuild the Bangla dictionary (bn.combined + bn.dict) from open corpora.

The previous bn.dict had 75,310 words but 91% of them shared frequency 100
and only 7,379 bigrams, so suggestion ranking was mostly arbitrary.  This
script keeps the existing vocabulary, replaces the frequencies with real
corpus frequencies, adds frequent missing words, and builds rich bigram
and trigram tables.  It writes:

    assets-src/dictionaries/bn.combined   (source of truth, with provenance)
    feature/ime/src/main/assets/dictionaries/bn.dict   (compiled, KBDC v6)

Corpora (downloaded to a cache dir, sha256-pinned, retrieved 2026-12-10):

  1. OPUS OpenSubtitles v2018, Bengali monolingual text (conversational
     register; 663,544 subtitle lines).  Weight 0.65.
     https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2018/mono/bn.txt.gz
     The same OpenSubtitles 2018 collection underlies hermitdave's
     FrequencyWords bn list (content CC BY-SA 4.0), which was used as a
     sanity check on the unigram ranking.  OPUS itself lists no license
     for the OpenSubtitles release; only aggregate word/bigram frequency
     statistics are taken from it, no subtitle text is redistributed.
  2. OPUS WikiMatrix v1, Bengali monolingual text (sentences mined from
     Bengali Wikipedia; formal register; 1,220,341 lines).  Weight 0.35.
     License CC BY-SA 4.0 (per OPUS dataset page).
     https://object.pouta.csc.fi/OPUS-WikiMatrix/v1/mono/bn.txt.gz

Method summary (constants below):
  * Normalisation matches the existing dictionary: NFC, then recompose
    য়/ড়/ঢ় (U+09DF/U+09DC/U+09DD), which NFC would decompose; ZWJ/ZWNJ
    dropped.  WikiMatrix citation-template boilerplate phrases are removed
    before counting so words like প্যারামিটার are not inflated.
  * Unigram score is a domain-interpolated relative frequency
    p = 0.65*p_subs + 0.35*p_wiki (add-0.3 smoothing), mapped log-scale to
    1..255: f = 255 - 42*log10(p_max/p).  Words absent from both corpora
    keep a differentiated floor (old frequency class, word length, stem
    frequency, old-bigram evidence) instead of one junk value.
  * Missing words with f >= 90 are added (plus composed-ো/ৌ forms of
    old decomposed-only entries with f >= 60), after form filters.
  * Bigram followers are ranked by interpolated joint frequency
    0.65*c_subs/B_subs + 0.35*c_wiki/B_wiki, capped at 24/18/12/8 per
    head by head frequency, with count thresholds; remaining slots are
    filled with the previous dictionary's bigrams at low frequency.
  * Trigram followers of (prev2, prev1) pairs use the same interpolated
    joint frequency over trigram tokens; kept when subs>=4 or wiki>=20
    or (subs>=3 and wiki>=8), capped at 8 followers per pair. This gives
    two-word-context prediction (আমি ভালো -> আছি) with bigram backoff.

Runtime is a few minutes (mostly WikiMatrix tokenisation).  The seed
dictionary supplies the retained vocabulary, so run this against the
pre-rebuild bn.dict (or pass --seed-dict) to reproduce the same output.
"""

import argparse
import collections
import gzip
import hashlib
import math
import os
import re
import sys
import unicodedata
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from compile_bn_dict import BinaryDict, compile_combined, parse_combined

# --------------------------------------------------------------------------
# Parameters
# --------------------------------------------------------------------------

SUBS_WEIGHT = 0.65
WIKI_WEIGHT = 0.35
LOG_SLOPE = 42.0          # frequency points per decade of relative frequency
SMOOTHING = 0.3           # add-alpha pseudo-count per corpus
ADD_MIN_FREQ = 90         # add missing words at/above this mapped frequency
ADD_COMPOSED_MIN_FREQ = 60
BUILD_DATE = 1796860800   # 2026-12-10 00:00 UTC, fixed for reproducibility
DICT_VERSION = 3

SOURCES = {
    "subs": {
        "file": "opensubtitles_bn.txt.gz",
        "url": "https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2018/mono/bn.txt.gz",
        "sha256": "682a12ddf35525bcb6fe2385de9ff2b4db44968d2d20014481e5dfffae9ec2c8",
    },
    "wiki": {
        "file": "wikimatrix_bn.txt.gz",
        "url": "https://object.pouta.csc.fi/OPUS-WikiMatrix/v1/mono/bn.txt.gz",
        "sha256": "46a5979010166b6849fe76baccea9f7d277ad9a52440169252d648ac17678cc0",
    },
}

TOKEN_RE = re.compile(r"[\u0980-\u09ff]+")
DIGITS = "\u09e6\u09e7\u09e8\u09e9\u09ea\u09eb\u09ec\u09ed\u09ee\u09ef"
# WikiMatrix citation-template boilerplate (see module docstring).
# Note: patterns are matched against normalised text, so য় must be the
# precomposed U+09DF (written as an escape to avoid decomposed literals).
WIKI_BOILERPLATE = [
    re.compile(r"উদ্ধৃতি টেমপ্লেট ইংরেজি প্যারামিটার ব্যবহার করেছে"),
    re.compile(r"অজানা প্যারামিটার[^;।]*?উপেক্ষা করা হ\u09dfেছে"),
    re.compile(r"উদ্ধৃতি শৈলী রক্ষণাবেক্ষণ"),
    re.compile(r"উদ্ধৃতি ত্রুটি"),
    re.compile(r"টেমপ্লেট:\S+"),
    re.compile(r"টেমপ্লেট লুপ সনাক্ত হ\u09dfেছে"),
    re.compile(r"সংগ্রহের তারিখ"),
    re.compile(r"সংগ্রহের-তারিখ"),
    re.compile(r"(?:তারিখে )?মূল থেকে আর্কাইভ করা"),
    re.compile(r"ও\u09dfেব্যাক মেশিনে আর্কাইভকৃত"),
    re.compile(r"ইন্টারনেট মুভি ডেটাবেজে"),
    re.compile(r"\(সাহায্য\)"),
    re.compile(r"আইএসবিএন"),
]
WIKI_BOILERPLATE_TRIGGERS = ("টেমপ্লেট", "প্যারামিটার", "উদ্ধৃতি", "সংগ্রহের",
                             "আর্কাইভ", "সাহায্য", "আইএসবিএন", "ডেটাবেজে")

# Subtitle typo/fragment forms that pass the frequency threshold but would
# block typo correction of the real word (e.g. আমদের for আমাদের) or are
# not words at all (পৃ, গে, য়ে).  Entries are normalised at runtime.
ADDITION_DENYLIST = [
    "আমদের", "আমকে", "তোমকে", "তদের", "ব্যপারে", "হয়ছে", "হিসবে",
    "এখনে", "খারপ", "অন্যন্য", "থকে", "কন", "গে", "য়ে", "চে", "এট",
    "থেক", "তুম", "মানু", "একট", "শুর", "আবে", "রবে", "পৃ",
]


def normalize(s):
    """NFC + recompose য়/ড়/ঢ় to match existing dictionary forms."""
    s = unicodedata.normalize("NFC", s)
    return (s.replace("\u09af\u09bc", "\u09df")
             .replace("\u09a1\u09bc", "\u09dc")
             .replace("\u09a2\u09bc", "\u09dd")
             .replace("\u200c", "").replace("\u200d", ""))


_NORM_TRIGGERS = ("\u09c7\u09be", "\u09c7\u09d7", "\u09af\u09bc",
                  "\u09a1\u09bc", "\u09a2\u09bc", "\u200c", "\u200d")


def normalize_line(s):
    if any(t in s for t in _NORM_TRIGGERS):
        return normalize(s)
    return s


def clean_token(tok):
    tok = tok.strip(DIGITS)
    if not tok or any(c in DIGITS for c in tok):
        return None
    return tok


def iter_tokens(line):
    """Yield (token_or_None, adjacent_to_previous) for a corpus line.

    Punctuation, digits, Latin text etc. break adjacency, so bigrams are
    only counted for whitespace-separated neighbours inside a segment.
    """
    prev_end = None
    for m in TOKEN_RE.finditer(line):
        adjacent = prev_end is not None and line[prev_end:m.start()].strip() == ""
        yield clean_token(m.group()), adjacent
        prev_end = m.end()


def download_sources(cache_dir, offline=False):
    os.makedirs(cache_dir, exist_ok=True)
    paths = {}
    for name, src in SOURCES.items():
        path = os.path.join(cache_dir, src["file"])
        if not os.path.exists(path):
            if offline:
                raise SystemExit("missing cached corpus %s (offline)" % path)
            print("downloading %s" % src["url"])
            req = urllib.request.Request(
                src["url"], headers={"User-Agent": "kiebord-bn-dict-build"})
            with urllib.request.urlopen(req) as resp, open(path, "wb") as fh:
                while True:
                    chunk = resp.read(1 << 20)
                    if not chunk:
                        break
                    fh.write(chunk)
        digest = hashlib.sha256()
        with open(path, "rb") as fh:
            for chunk in iter(lambda: fh.read(1 << 20), b""):
                digest.update(chunk)
        if digest.hexdigest() != src["sha256"]:
            raise SystemExit(
                "%s sha256 mismatch (got %s, pinned %s); upstream file "
                "changed, review before rebuilding"
                % (path, digest.hexdigest(), src["sha256"]))
        paths[name] = path
    return paths


def clean_wiki_line(line):
    if any(t in line for t in WIKI_BOILERPLATE_TRIGGERS):
        for pat in WIKI_BOILERPLATE:
            line = pat.sub(" ", line)
    return line


def count_unigrams(path, wiki=False):
    counts = collections.Counter()
    total = 0
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as fh:
        for line in fh:
            line = normalize_line(line)
            if wiki:
                line = clean_wiki_line(line)
            for tok, _ in iter_tokens(line):
                if tok:
                    counts[tok] += 1
                    total += 1
    return counts, total


def count_bigrams(path, token_to_id, wiki=False):
    """Bigram counts keyed by (head_id << 20) | follower_id."""
    counts = collections.Counter()
    total = 0
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as fh:
        for line in fh:
            line = normalize_line(line)
            if wiki:
                line = clean_wiki_line(line)
            prev_id = None
            for tok, adjacent in iter_tokens(line):
                cur_id = token_to_id.get(tok) if tok else None
                if adjacent and prev_id is not None and cur_id is not None:
                    counts[(prev_id << 20) | cur_id] += 1
                    total += 1
                prev_id = cur_id
    return counts, total


def count_trigrams(path, token_to_id, wiki=False):
    """Trigram counts keyed by (prev2_id << 40) | (prev1_id << 20) | next_id."""
    counts = collections.Counter()
    total = 0
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as fh:
        for line in fh:
            line = normalize_line(line)
            if wiki:
                line = clean_wiki_line(line)
            prev2_id = prev1_id = None
            for tok, adjacent in iter_tokens(line):
                cur_id = token_to_id.get(tok) if tok else None
                if adjacent and prev2_id is not None and prev1_id is not None \
                        and cur_id is not None:
                    counts[(prev2_id << 40) | (prev1_id << 20) | cur_id] += 1
                    total += 1
                if adjacent:
                    prev2_id, prev1_id = prev1_id, cur_id
                else:
                    prev2_id, prev1_id = None, cur_id
    return counts, total


def main(argv=None):
    repo = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--seed-dict", default=os.path.join(
        repo, "feature/ime/src/main/assets/dictionaries/bn.dict"))
    ap.add_argument("--cache-dir", default=os.path.expanduser(
        "~/.cache/kiebord-bn-dict"))
    ap.add_argument("--out-combined", default=os.path.join(
        repo, "assets-src/dictionaries/bn.combined"))
    ap.add_argument("--out-dict", default=os.path.join(
        repo, "feature/ime/src/main/assets/dictionaries/bn.dict"))
    ap.add_argument("--offline", action="store_true",
                    help="use cached corpora only")
    args = ap.parse_args(argv)

    with open(args.seed_dict, "rb") as fh:
        seed = BinaryDict(fh.read())
    if seed.meta.get("version", 1) >= DICT_VERSION:
        print("warning: seed dictionary is already a rebuilt (v%d) "
              "dictionary; pass the pre-rebuild bn.dict via --seed-dict "
              "to reproduce the original output exactly" % DICT_VERSION)
    denylist = {normalize(w) for w in ADDITION_DENYLIST}
    old_freq = {w: f for w, f in seed.words().items()
                if normalize(w) not in denylist}
    old_bigrams = seed.bigrams()
    print("seed vocabulary: %d words, %d bigram heads"
          % (len(old_freq), len(old_bigrams)))

    paths = download_sources(args.cache_dir, args.offline)
    subs, n_subs = count_unigrams(paths["subs"])
    print("subs: %d tokens, %d types" % (n_subs, len(subs)))
    wiki, n_wiki = count_unigrams(paths["wiki"], wiki=True)
    print("wiki: %d tokens, %d types" % (n_wiki, len(wiki)))

    def rel_freq(word):
        """Interpolated relative frequency with add-alpha smoothing."""
        return (SUBS_WEIGHT * (subs.get(word, 0) + SMOOTHING) / n_subs
                + WIKI_WEIGHT * (wiki.get(word, 0) + SMOOTHING) / n_wiki)

    # --- additions -------------------------------------------------------
    charset = set(c for w in old_freq for c in w) | {"\u09bc"}
    charset.discard("\u09f5")
    charset.discard("'")

    def valid_addition(w):
        if len(w) < 2:
            return w in ("এ", "ঐ", "আ")
        if not unicodedata.category(w[0]).startswith("L"):
            return False
        if any(c not in charset for c in w):
            return False
        if w.endswith("\u0983"):  # trailing visarga: citation fragment
            return False
        return True

    # p_max over seed vocab + frequent corpus types (আমি in practice)
    p_max = max(rel_freq(w) for w in set(old_freq) | set(subs))

    def mapped_freq(word):
        return 255.0 - LOG_SLOPE * math.log10(p_max / rel_freq(word))

    additions = set()
    for w in set(subs) | set(wiki):
        if w not in old_freq and w not in denylist and valid_addition(w) \
                and mapped_freq(w) >= ADD_MIN_FREQ:
            additions.add(w)
    # Composed-ো/ৌ forms of old entries that only exist decomposed
    # (e.g. গোধূলি -> গোধূলি), when the corpus actually uses them.
    composed_added = 0
    for w in old_freq:
        nw = normalize(w)
        if nw != w and nw not in old_freq and nw not in additions \
                and valid_addition(nw) \
                and mapped_freq(nw) >= ADD_COMPOSED_MIN_FREQ:
            additions.add(nw)
            composed_added += 1
    print("additions: %d (incl. %d composed forms)"
          % (len(additions), composed_added))

    vocab = sorted(set(old_freq) | additions)
    vocab_set = set(vocab)
    print("final vocabulary: %d words" % len(vocab))

    # --- unigram frequencies ---------------------------------------------
    old_bigram_words = set(old_bigrams)
    for followers in old_bigrams.values():
        old_bigram_words.update(w for w, _ in followers)

    freq = {}
    seen_freq = {}
    for w in vocab:
        nw = normalize(w)
        if subs.get(nw, 0) + wiki.get(nw, 0) > 0:
            seen_freq[w] = mapped_freq(nw)
    for w in vocab:
        nw = normalize(w)
        cs, cw = subs.get(nw, 0), wiki.get(nw, 0)
        if cs + cw > 0:
            f = seen_freq[w]
            if nw != w and nw in vocab_set:
                f -= 30  # decomposed duplicate: prefer the composed form
            freq[w] = max(8, min(255, round(f)))
        else:
            # Absent from both corpora: differentiated floor.
            f = mapped_freq(nw)  # smoothing-only value, ~30
            if old_freq.get(w) == 5:
                f += 6
            elif old_freq.get(w, 100) > 100:
                f += 10
            if len(w) <= 4:
                f += 2
            f -= 1.2 * max(0, len(w) - 7)
            # Stem evidence: longest seen prefix that is itself a word.
            for cut in range(len(nw) - 1, 3, -1):
                stem = nw[:cut]
                if stem in seen_freq:
                    f += min(10.0, max(0.0, (seen_freq[stem] - 90) / 12.0))
                    break
            if w in old_bigram_words:
                f += 4
            freq[w] = max(12, min(52, round(f)))

    # --- bigrams ----------------------------------------------------------
    # Map corpus tokens to vocabulary ids; exact (composed) form wins over
    # a decomposed old variant with the same normalisation.
    token_to_id = {}
    for i, w in enumerate(vocab):
        nw = normalize(w)
        if nw == w or nw not in token_to_id:
            token_to_id[nw] = i
    bi_subs, b_subs = count_bigrams(paths["subs"], token_to_id)
    print("subs bigrams in vocab: %d tokens, %d distinct"
          % (b_subs, len(bi_subs)))
    bi_wiki, b_wiki = count_bigrams(paths["wiki"], token_to_id, wiki=True)
    print("wiki bigrams in vocab: %d tokens, %d distinct"
          % (b_wiki, len(bi_wiki)))

    followers = collections.defaultdict(dict)  # head -> {next: [cs, cw]}
    for key, c in bi_subs.items():
        followers[vocab[key >> 20]][vocab[key & 0xFFFFF]] = [c, 0]
    for key, c in bi_wiki.items():
        entry = followers[vocab[key >> 20]].get(vocab[key & 0xFFFFF])
        if entry is None:
            followers[vocab[key >> 20]][vocab[key & 0xFFFFF]] = [0, c]
        else:
            entry[1] = c
    del bi_subs, bi_wiki

    def joint(cs, cw):
        return SUBS_WEIGHT * cs / b_subs + WIKI_WEIGHT * cw / b_wiki

    j_max = max(joint(cs, cw)
                for d in followers.values() for cs, cw in d.values())

    def head_cap(head):
        f = freq[head]
        return 24 if f >= 130 else 18 if f >= 105 else 12 if f >= 80 else 8

    bigrams = {}
    for head in vocab:
        cap = head_cap(head)
        cand = [(nxt, cs, cw) for nxt, (cs, cw) in followers.get(head, {}).items()
                if cs >= 2 or cw >= 10 or (cs >= 1 and cw >= 4)]
        cand.sort(key=lambda x: (-joint(x[1], x[2]), -x[1], x[0]))
        ranked = []
        for nxt, cs, cw in cand[:cap]:
            f = round(255 - 65 * math.log10(j_max / joint(cs, cw)))
            ranked.append([nxt, max(8, min(255, f))])
        # Fill remaining slots with the previous dictionary's bigrams.
        chosen = {nxt for nxt, _ in ranked}
        for nxt, old_f in old_bigrams.get(head, []):
            if len(ranked) >= cap:
                break
            if nxt in vocab_set and nxt not in chosen:
                ranked.append([nxt, 10 + min(old_f, 10)])
                chosen.add(nxt)
        if ranked:
            # Frequency bytes must be non-increasing along the ranked list,
            # because the compiler sorts followers by frequency (stable).
            for i in range(1, len(ranked)):
                ranked[i][1] = min(ranked[i][1], ranked[i - 1][1])
            bigrams[head] = [(nxt, f) for nxt, f in ranked]
    n_followers = sum(len(v) for v in bigrams.values())
    print("bigrams: %d heads, %d followers" % (len(bigrams), n_followers))

    # --- trigrams ---------------------------------------------------------
    tri_subs, t_subs = count_trigrams(paths["subs"], token_to_id)
    print("subs trigrams in vocab: %d tokens, %d distinct"
          % (t_subs, len(tri_subs)))
    tri_wiki, t_wiki = count_trigrams(paths["wiki"], token_to_id, wiki=True)
    print("wiki trigrams in vocab: %d tokens, %d distinct"
          % (t_wiki, len(tri_wiki)))

    pair_followers = collections.defaultdict(dict)  # (p2, p1) -> {next: [cs, cw]}
    for key, c in tri_subs.items():
        pair_followers[(vocab[key >> 40], vocab[(key >> 20) & 0xFFFFF])][
            vocab[key & 0xFFFFF]] = [c, 0]
    for key, c in tri_wiki.items():
        entry = pair_followers[(vocab[key >> 40], vocab[(key >> 20) & 0xFFFFF])].get(
            vocab[key & 0xFFFFF])
        if entry is None:
            pair_followers[(vocab[key >> 40], vocab[(key >> 20) & 0xFFFFF])][
                vocab[key & 0xFFFFF]] = [0, c]
        else:
            entry[1] = c
    del tri_subs, tri_wiki

    def tri_joint(cs, cw):
        return SUBS_WEIGHT * cs / t_subs + WIKI_WEIGHT * cw / t_wiki

    tri_j_max = max(tri_joint(cs, cw)
                    for d in pair_followers.values() for cs, cw in d.values())

    trigrams = {}
    for pair, cand_map in pair_followers.items():
        cand = [(nxt, cs, cw) for nxt, (cs, cw) in cand_map.items()
                if cs >= 4 or cw >= 20 or (cs >= 3 and cw >= 8)]
        if not cand:
            continue
        cand.sort(key=lambda x: (-tri_joint(x[1], x[2]), -x[1], x[0]))
        ranked = []
        for nxt, cs, cw in cand[:8]:
            f = round(255 - 65 * math.log10(tri_j_max / tri_joint(cs, cw)))
            ranked.append([nxt, max(8, min(255, f))])
        for i in range(1, len(ranked)):
            ranked[i][1] = min(ranked[i][1], ranked[i - 1][1])
        trigrams[pair] = [(nxt, f) for nxt, f in ranked]
    n_tri_followers = sum(len(v) for v in trigrams.values())
    print("trigrams: %d pairs, %d followers" % (len(trigrams), n_tri_followers))

    # --- write .combined ---------------------------------------------------
    header = """\
# Kiebord Bangla dictionary -- source of truth.  Regenerate with:
#   python3 tools/build_bn_dict.py
# Compile alone (no corpus needed) with:
#   python3 tools/compile_bn_dict.py compile \\
#       assets-src/dictionaries/bn.combined \\
#       feature/ime/src/main/assets/dictionaries/bn.dict
#
# Vocabulary: previous bn.dict ({old_words} words, retained in full) plus
# {additions} frequent missing words from the corpora below.
# Frequencies, bigrams, and trigrams: real corpus statistics,
# log-scaled to 1..255. Trigrams: {tri_pairs} (prev2, prev1) pairs,
# {tri_followers} followers, same corpora/weights as bigrams; kept when
# subs>=4 or wiki>=20 or (subs>=3 and wiki>=8), capped at 8 per pair.
# (see tools/build_bn_dict.py for the exact method and parameters).
#
# Sources (retrieved 2026-12-10, sha256-pinned in the build script):
#  1. OPUS OpenSubtitles v2018 bn monolingual text, weight 0.65
#     https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2018/mono/bn.txt.gz
#     Same collection as hermitdave FrequencyWords bn (content
#     CC BY-SA 4.0).  Only aggregate frequency statistics are used.
#  2. OPUS WikiMatrix v1 bn monolingual text (Bengali Wikipedia
#     sentences), weight 0.35, CC BY-SA 4.0
#     https://object.pouta.csc.fi/OPUS-WikiMatrix/v1/mono/bn.txt.gz
# Dictionary data license: CC BY-SA 4.0.
name=Kiebord Bangla Word Dictionary;author=Kiebord contributors;version={version};date={date};license=CC BY-SA 4.0;
""".format(old_words=len(old_freq), additions=len(additions),
           tri_pairs=len(trigrams), tri_followers=n_tri_followers,
           version=DICT_VERSION, date=BUILD_DATE)

    lines = [header.rstrip("\n")]
    for w in vocab:
        lines.append("word=%s,f=%d" % (w, freq[w]))
        for nxt, f in bigrams.get(w, []):
            lines.append("  bigram=%s,f=%d" % (nxt, f))
            lines.append("  prev_word[0]=%s" % w)
    for prev2, prev1 in sorted(trigrams):
        for nxt, f in trigrams[(prev2, prev1)]:
            lines.append("  trigram=%s,f=%d" % (nxt, f))
            lines.append("  prev_word[1]=%s" % prev2)
            lines.append("  prev_word[0]=%s" % prev1)
    text = "\n".join(lines) + "\n"
    os.makedirs(os.path.dirname(args.out_combined), exist_ok=True)
    with open(args.out_combined, "w", encoding="utf-8") as fh:
        fh.write(text)
    print("wrote %s (%d bytes)" % (args.out_combined, len(text.encode())))

    # Compile from the generated text itself, so .combined and .dict are
    # guaranteed consistent.
    meta, unigrams, parsed_bigrams, parsed_trigrams = parse_combined(text)
    data = compile_combined(meta, unigrams, parsed_bigrams, parsed_trigrams)
    os.makedirs(os.path.dirname(args.out_dict), exist_ok=True)
    with open(args.out_dict, "wb") as fh:
        fh.write(data)
    print("wrote %s (%d bytes)" % (args.out_dict, len(data)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
