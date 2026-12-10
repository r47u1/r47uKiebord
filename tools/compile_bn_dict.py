#!/usr/bin/env python3
"""Compile / audit / extract Kiebord ``.combined`` dictionaries without Rust.

This is a faithful Python re-implementation of the Rust code in
``native/borno-engine/src/dictionary/combined_parser.rs`` (parsing) and
``binary_dict.rs::BinaryDict::compile_combined`` (binary ``KBDC`` v5 layout,
or v6 when the source carries trigram data),
so the Bangla dictionary can be rebuilt and validated on machines with no
Rust/Android toolchain.  Compiling the extracted contents of a dictionary
that was itself produced by ``compile_combined`` reproduces it byte for
byte (provided the metadata ``date`` is preserved, which ``extract`` does).

Subcommands:
    compile  <in.combined> <out.dict>   .combined -> .dict
    extract  <in.dict> <out.combined>   .dict -> .combined (lossless)
    audit    <in.dict>                  statistics + internal consistency
    probe    <in.dict> [--prefix P]... [--predict W]... [--limit N]
                                        simulate suggest()/predict_next()

``.combined`` format recap (see combined_parser.rs):
    name=...;author=...;version=N;date=EPOCH;license=...;
    word=<word>,f=<0-255>
      bigram=<next_word>,f=<0-255>
      prev_word[0]=<word>          # means <word> -> <next_word>
      trigram=<next_word>,f=<0-255>
      prev_word[1]=<word two back>
      prev_word[0]=<previous word> # means <two back> <previous> -> <next>
Lines starting with '#' are comments.  Metadata values must not contain
';' and words must not contain ',' (the Rust parser splits on those).
Bigram followers are stored sorted by frequency descending (stable for
ties, i.e. file order wins) and truncated to 24 per head word; trigram
followers likewise, truncated to 8 per (prev2, prev1) pair.
"""

import argparse
import collections
import heapq
import json
import re
import struct
import sys
import time

MAGIC = 0x4B424443  # "KBDC"
VERSION = 6  # written when trigram data is present
VERSION_NO_TRIGRAMS = 5
FLAG_LABELS_U8 = 1
FLAG_DEGREE_U8 = 2
MAX_SYMBOLS = 256
CHECKPOINT_SHIFT = 5
MAX_FOLLOWERS = 24
MAX_TRIGRAM_FOLLOWERS = 8

DEFAULT_METADATA = {
    "name": "Kiebord Word Dictionary",
    "author": "Jayed Ahsan Saad",
    "version": 1,
    "date": 0,
    "license": "Only for Kiebord",
}


# --------------------------------------------------------------------------
# .combined parsing (mirror of combined_parser.rs)
# --------------------------------------------------------------------------

def _apply_header(meta, header):
    delimiter = ";" if ";" in header else ","
    for part in header.split(delimiter):
        trimmed = part.strip()
        if not trimmed or "=" not in trimmed:
            continue
        key, val = trimmed.split("=", 1)
        key, val = key.strip(), val.strip()
        if key in ("name", "description"):
            if val:
                meta["name"] = val
        elif key == "author":
            if val:
                meta["author"] = val
        elif key == "version":
            if re.fullmatch(r"\+?[0-9]+", val) and int(val) <= 0xFFFFFFFF:
                meta["version"] = int(val)
        elif key == "date":
            if re.fullmatch(r"\+?[0-9]+", val) and int(val) <= 0xFFFFFFFFFFFFFFFF:
                meta["date"] = int(val)
        elif key == "license":
            if val:
                meta["license"] = val


def _parse_freq(parts):
    """parts are the comma-separated fields after word=/bigram= (Rust rules:
    a field must be exactly 'f=<u16>'; anything else is ignored)."""
    freq = 0
    for p in parts:
        if p.startswith("f="):
            s = p[2:]
            if re.fullmatch(r"\+?[0-9]+", s) and int(s) <= 65535:
                freq = min(int(s), 255)
    return freq


def parse_combined(content):
    """Return (metadata, unigrams, bigrams, trigrams).

    unigrams: [(word, freq)]; bigrams: {head: [(next, freq)]};
    trigrams: {(prev2, prev1): [(next, freq)]}.  Follower lists are sorted
    by frequency descending, stably, exactly as CombinedParser::parse_str.
    """
    meta = dict(DEFAULT_METADATA)
    unigrams = []
    bigrams = {}
    trigrams = {}
    curr_bigram = None
    curr_bigram_f = 0
    curr_trigram = None
    curr_trigram_f = 0
    curr_prev2 = None
    for line in content.splitlines():
        trimmed = line.strip()
        if not trimmed or trimmed.startswith("#"):
            continue
        if trimmed.startswith("word="):
            parts = trimmed.split(",")
            word = parts[0][len("word="):]
            unigrams.append((word, _parse_freq(parts[1:])))
            curr_bigram = None
            curr_trigram = None
            curr_prev2 = None
        elif trimmed.startswith("bigram="):
            parts = trimmed.split(",")
            curr_bigram = parts[0][len("bigram="):]
            curr_bigram_f = _parse_freq(parts[1:])
            curr_trigram = None
            curr_prev2 = None
        elif trimmed.startswith("trigram="):
            parts = trimmed.split(",")
            curr_trigram = parts[0][len("trigram="):]
            curr_trigram_f = _parse_freq(parts[1:])
            curr_prev2 = None
            curr_bigram = None
        elif trimmed.startswith("prev_word[1]="):
            if curr_trigram is not None:
                curr_prev2 = trimmed[len("prev_word[1]="):]
        elif trimmed.startswith("prev_word[0]="):
            prev = trimmed[len("prev_word[0]="):]
            if curr_trigram is not None and curr_prev2 is not None:
                trigrams.setdefault((curr_prev2, prev), []).append(
                    (curr_trigram, curr_trigram_f))
                curr_trigram = None
                curr_prev2 = None
            elif curr_bigram is not None:
                bigrams.setdefault(prev, []).append((curr_bigram, curr_bigram_f))
                curr_bigram = None
        elif not unigrams and any(
            k in trimmed
            for k in ("name=", "author=", "version=", "license=", "dictionary=")
        ):
            _apply_header(meta, trimmed)
    for followers in bigrams.values():
        followers.sort(key=lambda wf: -wf[1])  # stable, like Rust sort_by
    for followers in trigrams.values():
        followers.sort(key=lambda wf: -wf[1])
    return meta, unigrams, bigrams, trigrams


def metadata_header(meta):
    return (
        "name={name};author={author};version={version};"
        "date={date};license={license};"
    ).format(**meta)


# --------------------------------------------------------------------------
# .combined -> .dict (mirror of BinaryDict::compile_combined)
# --------------------------------------------------------------------------

def _utf16_units(word):
    data = word.encode("utf-16-be")
    return struct.unpack(">%dH" % (len(data) // 2), data) if data else ()


def compile_combined(meta, unigrams, bigrams, trigrams=None):
    trigrams = trigrams or {}
    # 1. Vocabulary: unigrams + bigram heads/followers, trimmed, sorted.
    #    Rust BTreeSet<String> order == UTF-8 byte order == codepoint order.
    vocab = set()
    for w, _ in unigrams:
        if w.strip():
            vocab.add(w.strip())
    for prev, cands in bigrams.items():
        if prev.strip():
            vocab.add(prev.strip())
        for nw, _ in cands:
            if nw.strip():
                vocab.add(nw.strip())
    for (prev2, prev1), cands in trigrams.items():
        for w in (prev2, prev1):
            if w.strip():
                vocab.add(w.strip())
        for nw, _ in cands:
            if nw.strip():
                vocab.add(nw.strip())
    vocab = sorted(vocab)
    word_count = len(vocab)

    freq_map = {}
    for w, f in unigrams:
        clean = w.strip()
        if f > freq_map.get(clean, -1):
            freq_map[clean] = f

    # 2. Prefix tree over UTF-16 units.  Node = [freq, is_word, {unit: node}]
    root = [0, False, {}]
    for word in vocab:
        node = root
        for unit in _utf16_units(word):
            node = node[2].setdefault(unit, [0, False, {}])
        node[1] = True
        node[0] = freq_map.get(word, 1)

    # 3. Flatten breadth-first; children sorted by unit; edge e -> node e+1.
    degrees, edge_labels, freqs, is_word = [], [], [], []
    queue = collections.deque([root])
    degrees.append(len(root[2]))
    freqs.append(root[0])
    is_word.append(root[1])
    while queue:
        node = queue.popleft()
        for unit in sorted(node[2]):
            child = node[2][unit]
            edge_labels.append(unit)
            degrees.append(len(child[2]))
            freqs.append(child[0])
            is_word.append(child[1])
            queue.append(child)
    if degrees and max(degrees) > 255:
        raise ValueError("trie node degree exceeds u8 (FLAG_DEGREE_U8)")
    node_count = len(freqs)
    edge_count = len(edge_labels)

    child_starts = []
    running = 0
    for deg in degrees:
        child_starts.append(running)
        running += deg

    # 4. max_subtree_freq, bottom-up.
    max_subtree = list(freqs)
    for nid in range(node_count - 1, -1, -1):
        best = freqs[nid] if is_word[nid] else 0
        start = child_starts[nid]
        for e in range(start, start + degrees[nid]):
            if e + 1 < node_count and max_subtree[e + 1] > best:
                best = max_subtree[e + 1]
        max_subtree[nid] = best

    # 5. Symbol table for 1-byte edge labels.
    symbols = sorted(set(edge_labels))
    labels_are_u8 = len(symbols) <= MAX_SYMBOLS
    symbol_count = len(symbols) if labels_are_u8 else 0

    # 6. Checkpoints (stride 32).
    checkpoint_count = (node_count >> CHECKPOINT_SHIFT) + 1
    checkpoints = [
        child_starts[min(k << CHECKPOINT_SHIFT, node_count - 1)]
        for k in range(checkpoint_count)
    ]

    # 7. Word -> terminal node id.
    label_index = {}
    for e, lbl in enumerate(edge_labels):
        label_index[e] = lbl
    word_to_node = {}
    for word in vocab:
        curr = 0
        for unit in _utf16_units(word):
            start = child_starts[curr]
            # children are sorted by label, so binary search the slice
            lo, hi = start, start + degrees[curr] - 1
            found = None
            while lo <= hi:
                mid = (lo + hi) // 2
                if edge_labels[mid] < unit:
                    lo = mid + 1
                elif edge_labels[mid] > unit:
                    hi = mid - 1
                else:
                    found = mid + 1
                    break
            assert found is not None, "inserted word missing from trie"
            curr = found
        word_to_node[word] = curr

    # 8. Bigram section.  Note the Rust quirk preserved here: head/follower
    #    lookup uses the *untrimmed* strings, followers are sorted by freq
    #    descending (stable) and truncated to 24 *before* lookup filtering,
    #    and duplicate followers are kept.
    head_bigrams = []
    for head_word, cands in bigrams.items():
        if head_word in word_to_node:
            sorted_cands = sorted(cands, key=lambda wf: -wf[1])
            followers = [
                (word_to_node[nw], f)
                for nw, f in sorted_cands[:MAX_FOLLOWERS]
                if nw in word_to_node
            ]
            if followers:
                head_bigrams.append((word_to_node[head_word], followers))
    head_bigrams.sort(key=lambda hf: hf[0])

    bigram_head_nodes, bigram_run_start = [], []
    bigram_followers, bigram_freqs = [], []
    for head_node, followers in head_bigrams:
        bigram_head_nodes.append(head_node)
        bigram_run_start.append(len(bigram_followers))
        for node_id, f in followers:
            bigram_followers.append(node_id)
            bigram_freqs.append(f)
    bigram_run_start.append(len(bigram_followers))
    total_bigrams = len(bigram_followers)
    bigram_head_count = len(bigram_head_nodes)

    # 8b. Trigram section: (prev2_node, prev1_node) pairs sorted
    # lexicographically, followers freq-descending, truncated to 8.
    pair_trigrams = []
    for (prev2, prev1), cands in trigrams.items():
        if prev2 in word_to_node and prev1 in word_to_node:
            sorted_cands = sorted(cands, key=lambda wf: -wf[1])
            followers = [
                (word_to_node[nw], f)
                for nw, f in sorted_cands[:MAX_TRIGRAM_FOLLOWERS]
                if nw in word_to_node
            ]
            if followers:
                pair_trigrams.append(
                    ((word_to_node[prev2], word_to_node[prev1]), followers))
    pair_trigrams.sort(key=lambda pf: pf[0])

    trigram_pair_nodes, trigram_run_start = [], []
    trigram_followers, trigram_freqs = [], []
    for pair, followers in pair_trigrams:
        trigram_pair_nodes.append(pair)
        trigram_run_start.append(len(trigram_followers))
        for node_id, f in followers:
            trigram_followers.append(node_id)
            trigram_freqs.append(f)
    trigram_run_start.append(len(trigram_followers))
    total_trigrams = len(trigram_followers)
    trigram_pair_count = len(trigram_pair_nodes)
    has_trigrams = trigram_pair_count > 0

    # 9. Metadata + section offsets (each section padded to 4 bytes).
    meta = dict(meta)
    if meta["date"] == 0:
        meta["date"] = int(time.time())
    meta_bytes = metadata_header(meta).encode("utf-8")

    header_bytes = (4 + 2 + 2 + 4 * 8 + 16 * 4) if has_trigrams else (4 + 2 + 2 + 4 * 6 + 12 * 4)
    cursor = header_bytes
    offsets = []
    section_sizes = [
        symbol_count * 2,
        node_count,
        checkpoint_count * 4,
        edge_count if labels_are_u8 else edge_count * 2,
        node_count,
        node_count,
        (node_count + 7) // 8,
        bigram_head_count * 4,
        (bigram_head_count + 1) * 4,
        total_bigrams * 4,
        total_bigrams,
        4 + len(meta_bytes),
    ]
    if has_trigrams:
        section_sizes += [
            trigram_pair_count * 8,
            (trigram_pair_count + 1) * 4,
            total_trigrams * 4,
            total_trigrams,
        ]
    for size in section_sizes:
        offsets.append(cursor)
        cursor += (size + 3) & ~3

    # 10. Serialise (all integers big-endian).
    out = bytearray()
    out += struct.pack(">IHH", MAGIC,
                       VERSION if has_trigrams else VERSION_NO_TRIGRAMS,
                       (FLAG_LABELS_U8 if labels_are_u8 else 0) | FLAG_DEGREE_U8)
    out += struct.pack(">6I", word_count, node_count, edge_count,
                       symbol_count, total_bigrams, bigram_head_count)
    if has_trigrams:
        out += struct.pack(">2I", total_trigrams, trigram_pair_count)
    out += struct.pack(">%dI" % len(offsets), *offsets)

    def pad_to(offset):
        out.extend(b"\x00" * (offset - len(out)))

    if labels_are_u8:
        out += struct.pack(">%dH" % symbol_count, *symbols[:symbol_count])
    pad_to(offsets[1])
    out += bytes(degrees)
    pad_to(offsets[2])
    out += struct.pack(">%dI" % checkpoint_count, *checkpoints)
    pad_to(offsets[3])
    if labels_are_u8:
        index_of = {sym: i for i, sym in enumerate(symbols)}
        out += bytes(index_of[lbl] for lbl in edge_labels)
    else:
        out += struct.pack(">%dH" % edge_count, *edge_labels)
    pad_to(offsets[4])
    out += bytes(freqs)
    pad_to(offsets[5])
    out += bytes(max_subtree)
    pad_to(offsets[6])
    bitset = bytearray((node_count + 7) // 8)
    for nid, w in enumerate(is_word):
        if w:
            bitset[nid >> 3] |= 1 << (nid & 7)
    out += bitset
    pad_to(offsets[7])
    if bigram_head_count:
        out += struct.pack(">%dI" % bigram_head_count, *bigram_head_nodes)
    pad_to(offsets[8])
    out += struct.pack(">%dI" % (bigram_head_count + 1), *bigram_run_start)
    pad_to(offsets[9])
    if total_bigrams:
        out += struct.pack(">%dI" % total_bigrams, *bigram_followers)
    pad_to(offsets[10])
    out += bytes(bigram_freqs)
    pad_to(offsets[11])
    out += struct.pack(">I", len(meta_bytes)) + meta_bytes
    if has_trigrams:
        pad_to(offsets[12])
        for p2, p1 in trigram_pair_nodes:
            out += struct.pack(">2I", p2, p1)
        pad_to(offsets[13])
        out += struct.pack(">%dI" % (trigram_pair_count + 1), *trigram_run_start)
        pad_to(offsets[14])
        if total_trigrams:
            out += struct.pack(">%dI" % total_trigrams, *trigram_followers)
        pad_to(offsets[15])
        out += bytes(trigram_freqs)
    pad_to(cursor)
    return bytes(out)


# --------------------------------------------------------------------------
# .dict reading (mirror of BinaryDict::from_bytes + accessors)
# --------------------------------------------------------------------------

class BinaryDict:
    def __init__(self, data):
        if len(data) < 4 + 2 + 2 + 4 * 6 + 11 * 4:
            raise ValueError("binary dict too small")
        magic, self.version, self.flags = struct.unpack_from(">IHH", data, 0)
        if magic != MAGIC:
            raise ValueError("invalid magic (expected KBDC)")
        if self.version not in (4, VERSION_NO_TRIGRAMS, VERSION):
            raise ValueError("unsupported version %d" % self.version)
        (self.word_count, self.node_count, self.edge_count, self.symbol_count,
         self.bigram_count, self.bigram_head_count) = struct.unpack_from(
            ">6I", data, 8)
        self.has_trigrams = self.version >= 6
        if self.has_trigrams:
            (self.trigram_count, self.trigram_pair_count) = struct.unpack_from(
                ">2I", data, 32)
            counts_end = 40
        else:
            self.trigram_count = 0
            self.trigram_pair_count = 0
            counts_end = 32
        self.labels_are_u8 = bool(self.flags & FLAG_LABELS_U8)
        self.offsets = list(struct.unpack_from(
            ">%dI" % (16 if self.has_trigrams else 11), data, counts_end))
        self.data = data
        self.meta = dict(DEFAULT_METADATA)
        if self.version >= 5 and len(data) >= counts_end + 12 * 4:
            meta_off = struct.unpack_from(">I", data, counts_end + 11 * 4)[0]
            if not self.has_trigrams:
                self.offsets.append(meta_off)
            if meta_off + 4 <= len(data):
                meta_len = struct.unpack_from(">I", data, meta_off)[0]
                raw = data[meta_off + 4: meta_off + 4 + meta_len]
                _apply_header(self.meta, raw.decode("utf-8", "replace"))
        self.symbols = []
        if self.labels_are_u8:
            self.symbols = list(struct.unpack_from(
                ">%dH" % self.symbol_count, data, self.offsets[0]))
        # child_start per node, computed directly (checkpoints verified in audit)
        self.degrees = data[self.offsets[1]: self.offsets[1] + self.node_count]
        self.child_starts = []
        running = 0
        for deg in self.degrees:
            self.child_starts.append(running)
            running += deg
        self._words = None        # node_id -> word (only word nodes)
        self._freq = None         # word -> freq
        self._bigrams = None      # head word -> [(next word, freq)] stored order
        self._trigrams = None     # (prev2, prev1) -> [(next word, freq)]

    def edge_label(self, edge):
        if self.labels_are_u8:
            return self.symbols[self.data[self.offsets[3] + edge]]
        return struct.unpack_from(">H", self.data, self.offsets[3] + edge * 2)[0]

    def is_word(self, node):
        return (self.data[self.offsets[6] + (node >> 3)] >> (node & 7)) & 1 != 0

    def freq_at(self, node):
        return self.data[self.offsets[4] + node]

    def words(self):
        """{word: freq} for every terminal node, via DFS over the trie."""
        if self._freq is None:
            self._words = {}
            self._freq = {}
            stack = [(0, ())]
            while stack:
                node, units = stack.pop()
                if node != 0 and self.is_word(node):
                    word = struct.pack(">%dH" % len(units), *units).decode(
                        "utf-16-be")
                    self._words[node] = word
                    self._freq[word] = self.freq_at(node)
                start = self.child_starts[node]
                for e in range(start + self.degrees[node] - 1, start - 1, -1):
                    stack.append((e + 1, units + (self.edge_label(e),)))
        return self._freq

    def bigrams(self):
        """{head: [(next, freq), ...]} in stored (ranked) order."""
        if self._bigrams is None:
            self.words()
            self._bigrams = {}
            head_off, run_off = self.offsets[7], self.offsets[8]
            fol_off, freq_off = self.offsets[9], self.offsets[10]
            for i in range(self.bigram_head_count):
                head_node = struct.unpack_from(">I", self.data, head_off + i * 4)[0]
                start = struct.unpack_from(">I", self.data, run_off + i * 4)[0]
                end = struct.unpack_from(">I", self.data, run_off + (i + 1) * 4)[0]
                followers = []
                for j in range(start, end):
                    node = struct.unpack_from(">I", self.data, fol_off + j * 4)[0]
                    followers.append((self._words.get(node), self.data[freq_off + j]))
                self._bigrams[self._words.get(head_node)] = followers
        return self._bigrams

    def trigrams(self):
        """{(prev2, prev1): [(next, freq), ...]} in stored (ranked) order."""
        if self._trigrams is None:
            self.words()
            self._trigrams = {}
            if self.has_trigrams:
                pair_off, run_off = self.offsets[12], self.offsets[13]
                fol_off, freq_off = self.offsets[14], self.offsets[15]
                for i in range(self.trigram_pair_count):
                    p2_node, p1_node = struct.unpack_from(
                        ">2I", self.data, pair_off + i * 8)
                    start = struct.unpack_from(">I", self.data, run_off + i * 4)[0]
                    end = struct.unpack_from(
                        ">I", self.data, run_off + (i + 1) * 4)[0]
                    followers = []
                    for j in range(start, end):
                        node = struct.unpack_from(
                            ">I", self.data, fol_off + j * 4)[0]
                        followers.append(
                            (self._words.get(node), self.data[freq_off + j]))
                    self._trigrams[(self._words.get(p2_node),
                                     self._words.get(p1_node))] = followers
        return self._trigrams

    def predict_next(self, prev_word, limit=10):
        """Mirror of BinaryDict::predict_next (stored order, truncated)."""
        followers = self.bigrams().get(prev_word.strip().lower())
        if followers is None:
            followers = self.bigrams().get(prev_word.strip(), [])
        return [w for w, _ in followers[:limit]]

    def predict_next2(self, prev2_word, prev_word, limit=10):
        """Trigram followers first, then bigram backoff (engine order)."""
        words = []
        tri = self.trigrams().get(
            (prev2_word.strip(), prev_word.strip()), [])
        for w, _ in tri:
            if len(words) >= limit:
                break
            if w not in words:
                words.append(w)
        for w in self.predict_next(prev_word, limit):
            if len(words) >= limit:
                break
            if w not in words:
                words.append(w)
        return words

    def audit(self):
        freq = self.words()
        bigrams = self.bigrams()
        hist = collections.Counter(freq.values())
        follower_counts = [len(v) for v in bigrams.values()]
        bigram_freqs = [f for v in bigrams.values() for _, f in v]
        # internal consistency: checkpoints, max_subtree, sorted children,
        # follower order, head order, section bounds
        problems = []
        checkpoint_count = (self.node_count >> CHECKPOINT_SHIFT) + 1
        for k in range(checkpoint_count):
            stored = struct.unpack_from(
                ">I", self.data, self.offsets[2] + k * 4)[0]
            expect = self.child_starts[min(k << CHECKPOINT_SHIFT,
                                           self.node_count - 1)]
            if stored != expect:
                problems.append("checkpoint %d: %d != %d" % (k, stored, expect))
                break
        max_subtree = self.data[self.offsets[5]: self.offsets[5] + self.node_count]
        for nid in range(self.node_count - 1, -1, -1):
            best = self.freq_at(nid) if self.is_word(nid) else 0
            start = self.child_starts[nid]
            labels = [self.edge_label(e)
                      for e in range(start, start + self.degrees[nid])]
            if labels != sorted(labels):
                problems.append("children of node %d not sorted" % nid)
                break
            for e in range(start, start + self.degrees[nid]):
                best = max(best, max_subtree[e + 1])
            if max_subtree[nid] != best:
                problems.append("max_subtree[%d]: %d != %d"
                                % (nid, max_subtree[nid], best))
                break
        if len(freq) != self.word_count:
            problems.append("word_count header %d != %d terminal nodes"
                            % (self.word_count, len(freq)))
        if sum(follower_counts) != self.bigram_count:
            problems.append("bigram_count header %d != %d stored"
                            % (self.bigram_count, sum(follower_counts)))
        if len(bigrams) != self.bigram_head_count:
            problems.append("bigram_head_count header %d != %d"
                            % (self.bigram_head_count, len(bigrams)))
        trigrams = self.trigrams()
        if sum(len(v) for v in trigrams.values()) != self.trigram_count:
            problems.append("trigram_count header %d != %d stored"
                            % (self.trigram_count,
                               sum(len(v) for v in trigrams.values())))
        if len(trigrams) != self.trigram_pair_count:
            problems.append("trigram_pair_count header %d != %d"
                            % (self.trigram_pair_count, len(trigrams)))
        for pair, followers in trigrams.items():
            if any(w is None for w in pair) or any(w is None for w, _ in followers):
                problems.append("trigram references non-word node")
                break
            fs = [f for _, f in followers]
            if fs != sorted(fs, reverse=True):
                problems.append("trigram followers of %r not freq-descending"
                                % (pair,))
                break
        for head, followers in bigrams.items():
            if head is None or any(w is None for w, _ in followers):
                problems.append("bigram references non-word node")
                break
            fs = [f for _, f in followers]
            if fs != sorted(fs, reverse=True):
                problems.append("followers of %r not freq-descending" % head)
                break
        return {
            "bytes": len(self.data),
            "version": self.version,
            "flags": self.flags,
            "labels_are_u8": self.labels_are_u8,
            "symbol_count": self.symbol_count,
            "word_count": self.word_count,
            "node_count": self.node_count,
            "edge_count": self.edge_count,
            "bigram_count": self.bigram_count,
            "bigram_head_count": self.bigram_head_count,
            "trigram_count": self.trigram_count,
            "trigram_pair_count": self.trigram_pair_count,
            "metadata": self.meta,
            "freq_distinct": len(hist),
            "freq_min": min(hist) if hist else None,
            "freq_max": max(hist) if hist else None,
            "freq_histogram_top": hist.most_common(10),
            "words_freq_100": hist.get(100, 0),
            "followers_per_head_max": max(follower_counts) if follower_counts else 0,
            "followers_per_head_mean": (round(sum(follower_counts) /
                                              len(follower_counts), 2)
                                        if follower_counts else 0),
            "heads_with_24_followers": sum(1 for c in follower_counts if c == 24),
            "bigram_freq_distinct": len(set(bigram_freqs)),
            "bigram_freq_max": max(bigram_freqs) if bigram_freqs else None,
            "top_words": sorted(freq.items(), key=lambda kv: (-kv[1], kv[0]))[:20],
            "problems": problems,
        }


# --------------------------------------------------------------------------
# suggest() simulation (scoring rules from BinaryDict::suggest, bn proximity)
# --------------------------------------------------------------------------

def _borno_proximity():
    """(neighbors, case_pairs) mirroring KeyProximity::borno_phonetic."""
    neighbors = collections.defaultdict(set)
    case_pairs = set()

    def add(a, b, case=False):
        if a == b:
            return
        neighbors[a].add(b)
        neighbors[b].add(a)
        if case:
            case_pairs.add((a, b))
            case_pairs.add((b, a))

    phonetic_pairs = [
        ("ত", "ট"), ("থ", "ঠ"), ("দ", "ড"), ("ধ", "ঢ"), ("ন", "ণ"),
        ("ি", "ী"), ("ু", "ূ"), ("ই", "ঈ"), ("উ", "ঊ"), ("ব", "ভ"),
        ("প", "ফ"), ("ক", "খ"), ("গ", "ঘ"), ("চ", "ছ"), ("জ", "ঝ"),
        ("য", "\u09df"), ("জ", "য"), ("জ", "\u09df"), ("ে", "া"), ("এ", "আ"),
        ("অ", "আ"), ("অ", "ও"), ("ো", "ৌ"), ("এ", "ঐ"), ("ও", "ঔ"),
        ("ৈ", "ৌ"), ("উ", "ৌ"), ("ঊ", "ৌ"), ("ু", "ৌ"), ("ই", "ৈ"),
        ("ঈ", "ৈ"), ("ি", "ৈ"), ("ত", "ৎ"), ("ং", "ঙ"), ("ঁ", "ং"),
        ("হ", "ঃ"),
    ]
    for a, b in phonetic_pairs:
        add(a, b, case=True)
    for group in ("শষস", "র\u09dc\u09dd"):
        for a in group:
            for b in group:
                add(a, b, case=True)
    rows = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
    qwerty = collections.defaultdict(set)
    for r, row in enumerate(rows):
        for c, ch in enumerate(row):
            for rr in (r - 1, r, r + 1):
                if 0 <= rr < len(rows):
                    for cc in (c - 1, c, c + 1):
                        if 0 <= cc < len(rows[rr]) and rows[rr][cc] != ch:
                            qwerty[ch].add(rows[rr][cc])
    key_map = {
        "w": "ওব", "e": "েএ", "r": "র\u09dc\u09dd", "t": "তটথঠ", "y": "য\u09df",
        "u": "ুউূঊৌ", "i": "িইীঈৈ", "o": "ওঅোঐঔৈৌ", "p": "পফ", "a": "াআ",
        "s": "সশষ", "d": "দডধঢ", "f": "ফপ", "g": "গঘ", "h": "হ", "j": "জঝ",
        "k": "কখ", "l": "ল", "z": "যজ", "x": "কস", "c": "চছ", "v": "ভব",
        "b": "বভ", "n": "নণ", "m": "ম",
    }
    for k1, chars1 in key_map.items():
        for k2 in qwerty[k1]:
            for a in chars1:
                for b in key_map.get(k2, ""):
                    add(a, b)
    return neighbors, case_pairs


def _probhat_proximity():
    """(neighbors, case_pairs) mirroring KeyProximity::probhat."""
    neighbors = collections.defaultdict(set)
    case_pairs = set()

    def add(a, b, case=False):
        if a == b:
            return
        neighbors[a].add(b)
        neighbors[b].add(a)
        if case:
            case_pairs.add((a, b))
            case_pairs.add((b, a))

    rows = ["দধপফবভতমযয", "আঅেসহকখগঘ", "\u09df\u09dc\u09ddণতথদধ"]
    for r, row in enumerate(rows):
        for c, ch in enumerate(row):
            for rr in (r - 1, r, r + 1):
                if 0 <= rr < len(rows):
                    for cc in (c - 1, c, c + 1):
                        if 0 <= cc < len(rows[rr]):
                            add(ch, rows[rr][cc])
    for group in ("শষস", "র\u09dc\u09dd", "নণ", "যজ", "বভ", "পফ", "কখ",
                  "গঘ", "তৎথ", "দধ", "িী", "ুূ", "এঐ", "ওঔ"):
        for a in group:
            for b in group:
                add(a, b, case=True)
    return neighbors, case_pairs


def simulate_suggest(freq, typed, limit=10, proximity="borno"):
    """Approximate BinaryDict::suggest for Bangla input by enumerating the
    same single-edit candidate classes the Rust beam search explores
    (exact prefix, proximity substitution, transposition, omission of a
    dictionary letter, extra typed letter, repeated letter) and applying
    its score: freq + 50 if full exact match - 80*cost - 75 if the first
    character mismatches - 0.001*extra length.  Unlike the Rust version
    this is not truncated by the 1500-expansion beam cap, so it shows the
    ideal ranking the stored frequencies imply."""
    typed = typed.strip().lower()
    if not typed:
        return []
    if proximity == "probhat":
        neighbors, case_pairs = _probhat_proximity()
    else:
        neighbors, case_pairs = _borno_proximity()
    max_cost = 0.45 if len(typed) <= 2 else 0.75 if len(typed) <= 4 else 1.1
    best = {}  # word -> (score, freq)

    def consider(word, cost):
        if cost > max_cost:
            return
        # typo candidates may extend at most 1 char past the typed length;
        # exact-cost candidates up to 10 (Rust max_extra rule)
        if len(word) > len(typed) + (10 if cost <= 0.01 else 1):
            return
        f = freq[word]
        is_full_exact = cost == 0.0 and len(word) == len(typed)
        first_mismatch = False
        if word[0] != typed[0] and (typed[0], word[0]) not in case_pairs:
            swapped = (
                len(typed) > 1 and len(word) > 1
                and word[0] == typed[1] and word[1] == typed[0]
            )
            first_mismatch = not swapped
        score = (f + (50.0 if is_full_exact else 0.0) - 80.0 * cost
                 - (75.0 if first_mismatch else 0.0)
                 - 0.001 * max(0, len(word) - len(typed)))
        if word not in best or score > best[word][0]:
            best[word] = (score, f)

    for word in freq:
        if word.startswith(typed):
            consider(word, 0.0)
            continue
        # single proximity substitution, then exact completion
        for i in range(min(len(typed), len(word))):
            if word[i] == typed[i]:
                continue
            if word[:i] == typed[:i] and word[i] in neighbors.get(typed[i], ()):
                rest_t, rest_w = typed[i + 1:], word[i + 1:]
                if rest_w.startswith(rest_t):
                    cost = 0.10 if (typed[i], word[i]) in case_pairs else 0.40
                    consider(word, cost)
            break
        # adjacent transposition
        for i in range(len(typed) - 1):
            swapped = typed[:i] + typed[i + 1] + typed[i] + typed[i + 2:]
            if word.startswith(swapped):
                consider(word, 0.40)
                break
        # dictionary letter omitted by typist (আমদের -> আমাদের), cost 0.60,
        # requires at least one matched char before the gap
        if max_cost >= 0.60:
            for i in range(1, len(word)):
                if word[:i] + word[i + 1:] == typed[:len(word) - 1] and \
                        word[i + 1:].startswith(typed[i:]):
                    if len(word) - 1 <= len(typed):
                        consider(word, 0.60)
                    break
        # extra typed letter, cost 0.65, requires >=2 matched chars
        if max_cost >= 0.65 and len(typed) >= 3:
            for i in range(2, len(typed)):
                if word.startswith(typed[:i] + typed[i + 1:]):
                    consider(word, 0.65)
                    break
        # repeated dictionary letter omitted by typist, cost 0.15 each
        # (single repeat is enough for probe purposes)
        for i in range(1, len(word)):
            if word[i] == word[i - 1] and \
                    (word[:i] + word[i + 1:]).startswith(typed):
                consider(word, 0.15)
                break
    ranked = sorted(best.items(), key=lambda kv: (-kv[1][0], -kv[1][1], kv[0]))
    return [(w, round(s, 2), f) for w, (s, f) in ranked[:limit]]


# --------------------------------------------------------------------------
# CLI
# --------------------------------------------------------------------------

def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("compile", help=".combined -> .dict")
    p.add_argument("src")
    p.add_argument("dst")

    p = sub.add_parser("extract", help=".dict -> .combined (lossless)")
    p.add_argument("src")
    p.add_argument("dst")

    p = sub.add_parser("audit", help="statistics + consistency checks")
    p.add_argument("src")
    p.add_argument("--json", action="store_true")

    p = sub.add_parser("probe", help="simulate suggest()/predict_next()")
    p.add_argument("src")
    p.add_argument("--prefix", action="append", default=[])
    p.add_argument("--predict", action="append", default=[])
    p.add_argument("--predict2", action="append", default=[],
                   help="'prev2 prev1' two-word prediction probe")
    p.add_argument("--limit", type=int, default=10)
    p.add_argument("--proximity", choices=["borno", "probhat"], default="borno",
                   help="layout proximity model (Rust: bn/bn_borno=borno, "
                        "bn_probhat=probhat)")

    args = ap.parse_args(argv)

    if args.cmd == "compile":
        with open(args.src, encoding="utf-8") as fh:
            content = fh.read()
        meta, unigrams, bigrams, trigrams = parse_combined(content)
        # Integrity check: bn.combined is pushed in bn.combined.d/part-*
        # chunks and reassembled by CI; a partial assembly (some parts not
        # yet pushed) must fail loudly instead of compiling a truncated
        # dictionary that dictionary-sync would then commit.
        declared = re.search(
            r"Trigrams: (\d+) \(prev2, prev1\) pairs,\s*# (\d+) followers",
            content)
        if declared:
            want_pairs, want_followers = int(declared.group(1)), int(declared.group(2))
            got_followers = sum(len(v) for v in trigrams.values())
            if len(trigrams) != want_pairs or got_followers != want_followers:
                raise SystemExit(
                    "trigram integrity check failed: header declares %d pairs / "
                    "%d followers, parsed %d / %d (partial bn.combined assembly?)"
                    % (want_pairs, want_followers, len(trigrams), got_followers))
        data = compile_combined(meta, unigrams, bigrams, trigrams)
        with open(args.dst, "wb") as fh:
            fh.write(data)
        print("compiled %s -> %s (%d bytes, %d unigram lines, %d bigram heads, "
              "%d trigram pairs)"
              % (args.src, args.dst, len(data), len(unigrams), len(bigrams),
                 len(trigrams)))
    elif args.cmd == "extract":
        with open(args.src, "rb") as fh:
            d = BinaryDict(fh.read())
        freq, bigrams, trigrams = d.words(), d.bigrams(), d.trigrams()
        lines = [metadata_header(d.meta)]
        for word in sorted(freq):
            lines.append("word=%s,f=%d" % (word, freq[word]))
        for head in sorted(bigrams):
            for nxt, f in bigrams[head]:
                lines.append("  bigram=%s,f=%d" % (nxt, f))
                lines.append("  prev_word[0]=%s" % head)
        for prev2, prev1 in sorted(trigrams):
            for nxt, f in trigrams[(prev2, prev1)]:
                lines.append("  trigram=%s,f=%d" % (nxt, f))
                lines.append("  prev_word[1]=%s" % prev2)
                lines.append("  prev_word[0]=%s" % prev1)
        with open(args.dst, "w", encoding="utf-8") as fh:
            fh.write("\n".join(lines) + "\n")
        print("extracted %s -> %s (%d words, %d bigram heads, %d trigram pairs)"
              % (args.src, args.dst, len(freq), len(bigrams), len(trigrams)))
    elif args.cmd == "audit":
        with open(args.src, "rb") as fh:
            d = BinaryDict(fh.read())
        report = d.audit()
        if args.json:
            print(json.dumps(report, ensure_ascii=False, indent=2))
        else:
            for key, val in report.items():
                print("%s: %s" % (key, val))
        return 1 if report["problems"] else 0
    elif args.cmd == "probe":
        with open(args.src, "rb") as fh:
            d = BinaryDict(fh.read())
        freq = d.words()
        for prefix in args.prefix:
            print("suggest(%r): %s" % (
                prefix,
                ", ".join("%s(f=%d,s=%s)" % (w, f, s)
                          for w, s, f in simulate_suggest(
                              freq, prefix, args.limit, args.proximity))))
        for prev in args.predict:
            print("predict(%r): %s" % (
                prev, ", ".join(d.predict_next(prev, args.limit)) or "(none)"))
        for pair in args.predict2:
            parts = pair.split()
            if len(parts) == 2:
                print("predict2(%r, %r): %s" % (
                    parts[0], parts[1],
                    ", ".join(d.predict_next2(parts[0], parts[1], args.limit))
                    or "(none)"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
