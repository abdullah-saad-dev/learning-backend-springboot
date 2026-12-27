import React from 'react';

const START_SENTINEL = '\uE000';
const END_SENTINEL = '\uE001';
const SENTINEL_RE = /\uE000([^\uE001]*)\uE001/g;

function escapeRegex(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/**
 * Safely renders search highlights as JSX `<mark className="search-hl">` elements
 * without ever using `dangerouslySetInnerHTML`.
 *
 * - Prefers server-supplied Unicode sentinel spans (`\uE000...\uE001`) from PostgreSQL `ts_headline`.
 * - Falls back to case-insensitive word matching against `fallbackQuery` when no sentinels exist.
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

  const trimmed = (fallbackQuery || '').trim();
  if (!trimmed) return text;

  const words = [...new Set(
    trimmed
      .split(/\s+/)
      .map((w) => w.replace(/[^\p{L}\p{N}_-]+/gu, ''))
      .filter((w) => w.length >= 2)
  )].sort((a, b) => b.length - a.length);

  if (words.length === 0) return text;

  const wordRe = new RegExp(`(${words.map(escapeRegex).join('|')})`, 'gi');
  const parts = text.split(wordRe);
  if (parts.length <= 1) return text;

  return parts.map((part, idx) =>
    idx % 2 === 1 ? <mark key={`qhl-${idx}`} className="search-hl">{part}</mark> : part
  );
}
