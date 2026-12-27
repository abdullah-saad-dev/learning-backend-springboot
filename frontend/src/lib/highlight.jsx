import React from 'react';

const START_SENTINEL = '\uE000';
const END_SENTINEL = '\uE001';
const SENTINEL_RE = /\uE000([^\uE001]*)\uE001/g;
const WORD_SPLIT_RE = /([\p{L}\p{N}_-]+)/gu;

function escapeRegex(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function extractQueryWords(query) {
  const trimmed = (query || '').trim();
  if (!trimmed) return [];
  return [...new Set(
    trimmed
      .toLowerCase()
      .split(/\s+/)
      .map((w) => w.replace(/[^\p{L}\p{N}_-]+/gu, ''))
      .filter((w) => w.length >= 2)
  )].sort((a, b) => b.length - a.length);
}

function trigramSet(word) {
  const padded = `  ${word} `;
  const set = new Set();
  for (let i = 0; i <= padded.length - 3; i += 1) {
    set.add(padded.slice(i, i + 3));
  }
  return set;
}

function trigramSimilarity(a, b) {
  const setA = trigramSet(a);
  const setB = trigramSet(b);
  const maxSize = Math.max(setA.size, setB.size);
  if (maxSize === 0) return 0;
  let shared = 0;
  for (const tg of setA) {
    if (setB.has(tg)) shared += 1;
  }
  return shared / maxSize;
}

function commonPrefixLen(a, b) {
  const limit = Math.min(a.length, b.length);
  let i = 0;
  while (i < limit && a[i] === b[i]) i += 1;
  return i;
}

function stripSimpleSuffix(word) {
  if (word.endsWith('ing') && word.length > 5) return word.slice(0, -3);
  if (word.endsWith('ed') && word.length > 4) return word.slice(0, -2);
  if (word.endsWith('es') && word.length > 4) return word.slice(0, -2);
  if (word.endsWith('s') && word.length > 3) return word.slice(0, -1);
  return word;
}

function matchesQueryWordFuzzy(wordLower, queryWordLower) {
  if (!wordLower || !queryWordLower) return false;
  if (wordLower.includes(queryWordLower)) return true;
  if (wordLower.length >= 4 && queryWordLower.length >= 4 && commonPrefixLen(wordLower, queryWordLower) >= 4) {
    return true;
  }
  const stem = stripSimpleSuffix(queryWordLower);
  if (stem.length >= 3 && wordLower.startsWith(stem)) {
    return true;
  }
  if (
    wordLower.length >= 3
    && queryWordLower.length >= 3
    && Math.abs(wordLower.length - queryWordLower.length) <= 2
    && trigramSimilarity(wordLower, queryWordLower) >= 0.45
  ) {
    return true;
  }
  return false;
}

/**
 * Checks whether `text` contains a direct, stemmed, or trigram-fuzzy match for any word in `query`.
 */
export function hasMatchInText(text, query) {
  if (!text || typeof text !== 'string') return false;
  const trimmed = (query || '').trim();
  if (!trimmed) return false;
  const lower = text.toLowerCase();
  if (lower.includes(trimmed.toLowerCase())) return true;
  const words = extractQueryWords(trimmed);
  if (words.length === 0) return false;
  if (words.some((w) => lower.includes(w))) return true;
  const tokens = text.split(WORD_SPLIT_RE);
  for (let i = 1; i < tokens.length; i += 2) {
    const tokLower = tokens[i].toLowerCase();
    if (words.some((qw) => matchesQueryWordFuzzy(tokLower, qw))) {
      return true;
    }
  }
  return false;
}

/**
 * Returns a flattened, clean excerpt centered around the first direct or fuzzy match in `text`.
 */
export function excerptAroundMatch(text, query, maxLen = 140) {
  if (!text || typeof text !== 'string') return '';
  const flat = text.replace(/\s+/g, ' ').trim();
  if (!flat) return '';
  if (flat.length <= maxLen) return flat;

  const words = extractQueryWords(query);
  const lower = flat.toLowerCase();
  let matchIdx = -1;

  for (const w of words) {
    const idx = lower.indexOf(w);
    if (idx !== -1 && (matchIdx === -1 || idx < matchIdx)) {
      matchIdx = idx;
    }
  }

  if (matchIdx === -1 && words.length > 0) {
    let cursor = 0;
    const parts = flat.split(WORD_SPLIT_RE);
    for (let i = 0; i < parts.length; i += 1) {
      const part = parts[i];
      if (i % 2 === 1) {
        const tokLower = part.toLowerCase();
        if (words.some((qw) => matchesQueryWordFuzzy(tokLower, qw))) {
          matchIdx = cursor;
          break;
        }
      }
      cursor += part.length;
    }
  }

  if (matchIdx <= 32) {
    return `${flat.slice(0, maxLen).trimEnd()}…`;
  }
  const half = Math.floor(maxLen / 2);
  let start = Math.max(0, matchIdx - Math.min(36, half));
  let end = Math.min(flat.length, start + maxLen);
  if (end - start < maxLen) {
    start = Math.max(0, end - maxLen);
  }
  const prefix = start > 0 ? '…' : '';
  const suffix = end < flat.length ? '…' : '';
  return `${prefix}${flat.slice(start, end).trim()}${suffix}`;
}

/**
 * Safely renders search highlights as JSX `<mark className="search-hl">` elements
 * without ever using `dangerouslySetInnerHTML`.
 *
 * - Prefers server-supplied Unicode sentinel spans (`\uE000...\uE001`) from PostgreSQL `ts_headline`.
 * - Falls back to case-insensitive substring matching, and finally stemmed/trigram-fuzzy
 *   token highlighting so FTS and typo matches are highlighted clearly too.
 */
export function renderHighlightedText(text, fallbackQuery = '') {
  if (!text) return text;
  if (typeof text !== 'string') return text;

  if (text.includes(START_SENTINEL) && text.includes(END_SENTINEL)) {
    const nodes = [];
    let lastIndex = 0;
    SENTINEL_RE.lastIndex = 0;
    let match;
    let key = 0;
    while ((match = SENTINEL_RE.exec(text)) !== null) {
      if (match.index > lastIndex) {
        nodes.push(text.slice(lastIndex, match.index));
      }
      nodes.push(<mark key={`hl-${key++}`} className="search-hl">{match[1]}</mark>);
      lastIndex = SENTINEL_RE.lastIndex;
    }
    if (lastIndex < text.length) {
      nodes.push(text.slice(lastIndex));
    }
    return nodes;
  }

  const words = extractQueryWords(fallbackQuery);
  if (words.length === 0) return text;

  const wordRe = new RegExp(`(${words.map(escapeRegex).join('|')})`, 'gi');
  const exactParts = text.split(wordRe);
  if (exactParts.length > 1) {
    return exactParts.map((part, idx) =>
      idx % 2 === 1 ? <mark key={`qhl-${idx}`} className="search-hl">{part}</mark> : part
    );
  }

  const tokenParts = text.split(WORD_SPLIT_RE);
  let foundFuzzy = false;
  const rendered = tokenParts.map((part, idx) => {
    if (idx % 2 === 1) {
      const tokLower = part.toLowerCase();
      if (words.some((qw) => matchesQueryWordFuzzy(tokLower, qw))) {
        foundFuzzy = true;
        return <mark key={`fhl-${idx}`} className="search-hl">{part}</mark>;
      }
    }
    return part;
  });
  return foundFuzzy ? rendered : text;
}
