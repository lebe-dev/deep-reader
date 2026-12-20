// Reader utility functions — all pure, no side effects.
// Named exports only (project convention).

import type { DifficultWord, Enrichment, GlossaryItem, Phrase, Sentence, Token } from '$lib/types';
import { emptyVocabIndex, matchPhraseAt, matchWord, type VocabIndex } from '$lib/vocab/overlay';

// ---------------------------------------------------------------------------
// Enrichment normalisation
// ---------------------------------------------------------------------------

/**
 * Coerce a server-provided enrichment into one with all four arrays guaranteed.
 *
 * The backend (Go) marshals empty slices as JSON `null`, and an article can be
 * `enriched` with, say, no difficult words at all — so `difficult_words`,
 * `phrases`, `sentences` or `glossary` may each arrive as `null` even though the
 * TypeScript `Enrichment` type declares them non-null. The whole object can also
 * be absent (`enrichment,omitempty`). Reader code maps/iterates these arrays, so
 * a single `null` crashes the render with "Cannot read properties of null
 * (reading 'map')". Normalising once at the boundary lets every downstream
 * consumer rely on the type contract. Stale payloads cached in IndexedDB before
 * this fix are normalised on read too (the reader normalises whatever it loads,
 * cache or network).
 */
export function normalizeEnrichment(enrichment: Enrichment | null | undefined): Enrichment {
	return {
		difficult_words: enrichment?.difficult_words ?? [],
		phrases: enrichment?.phrases ?? [],
		sentences: enrichment?.sentences ?? [],
		glossary: enrichment?.glossary ?? []
	};
}

// ---------------------------------------------------------------------------
// Lookup maps — built once per article load.
// ---------------------------------------------------------------------------

/** Pre-built index: token_index → DifficultWord for O(1) lookup. */
export type DifficultWordMap = Map<number, DifficultWord>;

/** Pre-built index: token_index → Phrase (any phrase that covers this index). */
export type PhraseMap = Map<number, Phrase>;

export function buildDifficultWordMap(enrichment: Enrichment): DifficultWordMap {
	const map: DifficultWordMap = new Map();
	for (const dw of enrichment.difficult_words) {
		map.set(dw.token_index, dw);
	}
	return map;
}

export function buildPhraseMap(enrichment: Enrichment): PhraseMap {
	const map: PhraseMap = new Map();
	for (const phrase of enrichment.phrases) {
		// Every token index in [start_index, end_index] maps to this phrase.
		for (let i = phrase.start_index; i <= phrase.end_index; i++) {
			// If multiple phrases overlap (edge case), keep the first one.
			if (!map.has(i)) map.set(i, phrase);
		}
	}
	return map;
}

// ---------------------------------------------------------------------------
// Token-range reconstruction
// ---------------------------------------------------------------------------

/**
 * Reconstruct the display text for a range of tokens [startIdx, endIdx],
 * preserving the exact whitespace/punctuation that sits between them in
 * originalText.
 *
 * Token `start`/`end` are *byte* offsets into the UTF-8 encoding of
 * originalText (Go semantics), which do NOT match JS string (UTF-16) indices
 * once the text contains any non-ASCII character (e.g. typographic ' or —).
 * A cached byte-to-UTF-16 map converts those offsets for string slicing.
 */
export function sliceText(
	tokens: Token[],
	startIdx: number,
	endIdx: number,
	originalText: string
): string {
	if (!tokens.length) return '';
	const first = tokens[startIdx];
	const last = tokens[endIdx];
	if (!first || !last) return '';
	const offsets = buildByteToStrMap(originalText);
	return originalText.slice(offsets[first.start], offsets[last.end]);
}

// ---------------------------------------------------------------------------
// Render segments (word / gap / markdown image / markdown link)
// ---------------------------------------------------------------------------
//
// The backend tokenizer emits ONLY word tokens (byte offsets into the UTF-8
// encoding of originalText). The reader reconstructs the gaps (whitespace,
// punctuation) between consecutive tokens from originalText itself.
//
// On top of that, raw markdown image (`![alt](url)`) and link (`[text](url)`)
// syntax that survives ingestion is detected here and turned into dedicated
// segments so the reader can render an <img> / <a> instead of leaking the
// markdown source as prose. Tokens that fall inside a detected span are
// dropped from the output (they only existed as fragments of the URL/alt).

/** A single renderable unit produced by {@link buildRenderSegments}. */
export type RenderSegment =
	| { kind: 'word'; text: string; index: number }
	| { kind: 'gap'; text: string }
	| { kind: 'image'; alt: string; url: string }
	| { kind: 'link'; text: string; url: string; sourceStart: number };

/** A markdown image/link occurrence located in the source text (string indices). */
export interface MarkdownSpan {
	start: number;
	end: number;
	kind: 'image' | 'link';
	/** alt (image) or link text. */
	text: string;
	url: string;
}

// `(!?)[text](url "optional title")` — text has no `]`/newline, url no space/`)`.
const MARKDOWN_SPAN_RE = /(!?)\[([^\]\n]*)\]\(\s*([^)\s]+)(?:\s+[^)]*)?\)/g;

/** Only http(s) URLs are rendered, to avoid javascript:/data: injection. */
export function isHttpUrl(url: string): boolean {
	return /^https?:\/\//i.test(url);
}

/** UTF-8 byte length of a Unicode code point. */
function utf8Len(cp: number): number {
	if (cp < 0x80) return 1;
	if (cp < 0x800) return 2;
	if (cp < 0x10000) return 3;
	return 4;
}

/**
 * Map every UTF-8 byte offset to the JS (UTF-16) string index of the character
 * it belongs to. Token offsets are byte offsets (Go semantics); the reader
 * works in string space, so this bridges the two without re-encoding per slice.
 * The returned array has length byteCount + 1 (the final entry maps the
 * exclusive end offset to text.length).
 */
let cachedText: string | undefined;
let cachedMap: number[] = [];

export function buildByteToStrMap(text: string): number[] {
	if (text === cachedText) return cachedMap;
	const map: number[] = [];
	let byte = 0;
	for (let s = 0; s < text.length; ) {
		const cp = text.codePointAt(s) as number;
		const utf16 = cp > 0xffff ? 2 : 1;
		const bytes = utf8Len(cp);
		for (let k = 0; k < bytes; k++) map[byte + k] = s;
		byte += bytes;
		s += utf16;
	}
	map[byte] = text.length;
	cachedText = text;
	cachedMap = map;
	return map;
}

/** Locate markdown image/link spans (with safe http(s) URLs) in source order. */
export function findMarkdownSpans(text: string): MarkdownSpan[] {
	const spans: MarkdownSpan[] = [];
	for (const m of text.matchAll(MARKDOWN_SPAN_RE)) {
		const url = m[3];
		if (!isHttpUrl(url)) continue; // leave unsafe/relative refs as raw prose
		spans.push({
			start: m.index,
			end: m.index + m[0].length,
			kind: m[1] === '!' ? 'image' : 'link',
			text: m[2],
			url
		});
	}
	return spans;
}

/**
 * Build the ordered render segments for an article: word tokens, the
 * reconstructed gaps between them, and any markdown image/link spans.
 *
 * Tokens whose start falls inside a markdown span are omitted (they are URL/alt
 * fragments). Span boundaries always sit on punctuation (`!`, `[`, `)`), which
 * are token split points, so no word token ever straddles a boundary.
 */
export function buildRenderSegments(tokens: Token[], originalText: string): RenderSegment[] {
	if (tokens.length === 0) return [];

	const text = originalText;
	const byteToStr = buildByteToStrMap(text);
	const strIdx = (byte: number): number => byteToStr[byte] ?? text.length;
	const spans = findMarkdownSpans(text);

	const segs: RenderSegment[] = [];
	let ti = 0; // token pointer
	let cursor = 0; // string index of the next unconsumed character

	// Emit word + gap segments for tokens up to (but not including) `hi`.
	const emitWordsUntil = (hi: number) => {
		while (ti < tokens.length) {
			const t = tokens[ti];
			const ts = strIdx(t.start);
			if (ts >= hi) break;
			if (ts > cursor) segs.push({ kind: 'gap', text: text.slice(cursor, ts) });
			segs.push({ kind: 'word', text: t.text, index: t.index });
			cursor = strIdx(t.end);
			ti++;
		}
		if (cursor < hi) {
			segs.push({ kind: 'gap', text: text.slice(cursor, hi) });
			cursor = hi;
		}
	};

	for (const span of spans) {
		if (span.start < cursor) continue; // defensive: skip overlapping match
		emitWordsUntil(span.start);
		segs.push(
			span.kind === 'image'
				? { kind: 'image', alt: span.text, url: span.url }
				: { kind: 'link', text: span.text, url: span.url, sourceStart: span.start + 1 }
		);
		while (ti < tokens.length && strIdx(tokens[ti].start) < span.end) ti++;
		cursor = span.end;
	}
	emitWordsUntil(text.length);

	return segs;
}

// ---------------------------------------------------------------------------
// Sentence lookup
// ---------------------------------------------------------------------------

/**
 * Find the sentence that best covers a token index.
 * Returns the tightest covering sentence (smallest range that still contains idx).
 */
export function findCoveringSentence(
	tokenIndex: number,
	sentences: Sentence[]
): Sentence | undefined {
	let best: Sentence | undefined;
	for (const s of sentences) {
		if (tokenIndex >= s.start_index && tokenIndex <= s.end_index) {
			if (!best || s.end_index - s.start_index < best.end_index - best.start_index) {
				best = s;
			}
		}
	}
	return best;
}

/**
 * Find the sentence that best covers a token range [selStart, selEnd].
 * Returns the tightest sentence spanning the entire selection.
 */
export function findCoveringSentenceForRange(
	selStart: number,
	selEnd: number,
	sentences: Sentence[]
): Sentence | undefined {
	let best: Sentence | undefined;
	for (const s of sentences) {
		if (s.start_index <= selStart && s.end_index >= selEnd) {
			if (!best || s.end_index - s.start_index < best.end_index - best.start_index) {
				best = s;
			}
		}
	}
	return best;
}

const MAX_FALLBACK_QUOTE_TOKENS = 50;

/** Token range of the covering sentence. */
export interface SentenceRange {
	start: number;
	end: number;
}

/** Sentence highlight range including adjacent trailing punctuation. */
export interface SentenceHighlightRange {
	start: number;
	end: number;
	/** Number of punctuation characters after the last token to include. */
	trailingPunctuation: number;
}

const TRAILING_PUNCTUATION_RE = /^[*_~`]*([.!?"')\]”’]+)/;

/**
 * Resolve a sentence token range to the range to highlight, extending the end
 * with adjacent sentence punctuation that lives in the text gap after the last
 * token. Returns null when the range has no tokens.
 */
export function resolveSentenceHighlightRange(
	range: SentenceRange | null | undefined,
	tokens: Token[],
	originalText: string
): SentenceHighlightRange | null {
	if (!range || tokens.length === 0) return null;
	const start = Math.max(0, range.start);
	const end = Math.min(tokens.length - 1, range.end);
	if (start > end) return null;
	const last = tokens[end];
	if (!last) return null;
	const offsets = buildByteToStrMap(originalText);
	const tail = originalText.slice(offsets[last.end]);
	const match = tail.match(TRAILING_PUNCTUATION_RE);
	return {
		start,
		end,
		trailingPunctuation: match?.[1].length ?? 0
	};
}

/**
 * Extracts a sentence quote covering `tokenIndex`. Prefers an exact sentence
 * span from `sentences`, falling back to surrounding tokens bounded by line
 * breaks or sentence-ending punctuation when the sentence was not annotated.
 */
export function extractSentenceQuote(
	tokenIndex: number,
	tokens: Token[],
	originalText: string,
	sentences: Sentence[]
): string {
	const covering = findCoveringSentence(tokenIndex, sentences);
	if (covering) {
		return sliceText(tokens, covering.start_index, covering.end_index, originalText).trim();
	}
	const target = tokens[tokenIndex];
	if (!target) return '';

	const offsets = buildByteToStrMap(originalText);
	const gapText = (start: number, end: number) => originalText.slice(offsets[start], offsets[end]);

	let startIdx = tokenIndex;
	while (startIdx > 0 && tokenIndex - startIdx < MAX_FALLBACK_QUOTE_TOKENS) {
		const prev = tokens[startIdx - 1];
		const cur = tokens[startIdx];
		const gap = gapText(prev.end, cur.start);
		if (gap.includes('\n') || /[.!?]/.test(gap)) break;
		startIdx--;
	}

	let endIdx = tokenIndex;
	while (endIdx < tokens.length - 1 && endIdx - tokenIndex < MAX_FALLBACK_QUOTE_TOKENS) {
		const cur = tokens[endIdx];
		const next = tokens[endIdx + 1];
		const gap = gapText(cur.end, next.start);
		if (gap.includes('\n') || /[.!?]/.test(gap)) break;
		endIdx++;
	}

	const endByte = tokens[endIdx].end;
	const tail = originalText.slice(
		offsets[endByte],
		offsets[Math.min(offsets.length - 1, endByte + 6)]
	);
	const punctMatch = tail.match(/^[.!?"')\]”’]+/);
	const endStr = offsets[endByte] + (punctMatch?.[0].length ?? 0);

	return originalText.slice(offsets[tokens[startIdx].start], endStr).replace(/\s+/g, ' ').trim();
}

// ---------------------------------------------------------------------------
// Glossary lookup
// ---------------------------------------------------------------------------

/**
 * Find a glossary item whose term appears in the given phrase text.
 * Case-insensitive substring match.
 */
export function findGlossaryItem(
	phraseText: string,
	glossary: GlossaryItem[]
): GlossaryItem | undefined {
	const lower = phraseText.toLowerCase();
	return glossary.find((g) => lower.includes(g.term.toLowerCase()));
}

// ---------------------------------------------------------------------------
// Popover content builders
// ---------------------------------------------------------------------------

/**
 * DOM id of the word/phrase panel. The token that opened it points at the panel
 * with aria-describedby, which is what makes the translation part of the word
 * for a screen reader rather than a floating announcement.
 */
export const WORD_POPOVER_ID = 'reader-word-popover';

export interface WordPopoverContent {
	kind: 'word';
	/**
	 * Token index of the tapped word — the occurrence identity capture needs
	 * (WORD-CACHE-ARCH.md §5.1). Without it the caller cannot say WHERE the
	 * lookup happened, and the one-occurrence-per-position rule collapses.
	 */
	tokenIndex: number;
	original: string;
	translation: string;
	lemma: string;
	cefrLevel: string;
	/** True when the translation was recovered from the glossary. */
	fromGlossary: boolean;
	/** True when this content came from the vocabulary overlay (§10). */
	fromVocab?: boolean;
	/** Times the user has looked this entry up before (overlay only). */
	seenCount?: number;
}

export interface PhrasePopoverContent {
	kind: 'phrase';
	original: string;
	phraseType: string;
	translationOrDefinition: string;
	/** token range for highlighting */
	startIndex: number;
	endIndex: number;
	/** True when this content came from the vocabulary overlay (§10). */
	fromVocab?: boolean;
	/** Times the user has looked this entry up before (overlay only). */
	seenCount?: number;
}

export interface SentenceSheetContent {
	kind: 'sentence';
	original: string;
	translation: string;
}

/**
 * In-place action menu shown on a long-press (or right-click) over a word.
 *
 * It started as a sentence menu and still carries that name on the wire, but it
 * is now the entry point for saving a word or a phrase to the vocabulary
 * (WORD-CACHE-ARCH.md §18) — which is why it opens even for a token no sentence
 * covers, where every sentence action is unavailable.
 */
export interface SentenceMenuContent {
	kind: 'sentence-menu';
	/** The pressed token — the identity every save action works from. */
	tokenIndex: number;
	/** The pressed word, verbatim, for the "Save …" item's label. */
	word: string;
	/**
	 * True when this word is already in the vocabulary. The save item is hidden
	 * rather than disabled: an action that cannot do anything is noise in a menu
	 * this small.
	 */
	alreadySaved: boolean;
	/** The covering sentence, or an empty string when none covers the token. */
	original: string;
	/** Empty string when the enrichment has no translation for this sentence. */
	translation: string;
	/** Covering sentence token range, or null when no sentence covers the token. */
	sentenceRange: SentenceRange | null;
	/** Sentence passage for Q&A quoting, populated even on unannotated sentences. */
	quote?: string;
	/**
	 * True when the menu was opened from the keyboard (Shift+F10 / the Menu key).
	 * The menu then takes focus and gives it back on close; doing that after a
	 * long-press would instead scroll a touch reader around for no reason.
	 */
	viaKeyboard?: boolean;
}

export type PopoverContent = WordPopoverContent | PhrasePopoverContent;

export function popoverSelection(
	content: PopoverContent | null,
	clickedIndex: number | null
): { start: number; end: number; describedIndex: number | null } | null {
	if (!content) return null;
	return content.kind === 'phrase'
		? { start: content.startIndex, end: content.endIndex, describedIndex: clickedIndex }
		: { start: content.tokenIndex, end: content.tokenIndex, describedIndex: clickedIndex };
}

export function changedPopoverContent(
	open: PopoverContent | null,
	resolved: PopoverContent | null
): PopoverContent | null {
	if (!open || !resolved || JSON.stringify(open) === JSON.stringify(resolved)) return null;
	return resolved;
}

/**
 * Determine what to show when the user clicks/taps a word token at `tokenIndex`.
 * Phrase takes priority over single word.
 */
export function resolveClickContent(
	tokenIndex: number,
	tokens: Token[],
	originalText: string,
	difficultWordMap: DifficultWordMap,
	phraseMap: PhraseMap,
	vocabIndex: VocabIndex = emptyVocabIndex()
): PopoverContent | null {
	// Resolution order (WORD-CACHE-ARCH.md §10.1):
	//   phrase (enrichment) > difficult word (enrichment) > vocab phrase > vocab word
	// Enrichment always wins because its translation is contextual to THIS
	// article, whereas a vocabulary translation was captured somewhere else.

	// Phrase takes priority.
	const phrase = phraseMap.get(tokenIndex);
	if (phrase) {
		return {
			kind: 'phrase',
			original: sliceText(tokens, phrase.start_index, phrase.end_index, originalText),
			phraseType: phrase.type,
			translationOrDefinition: phrase.translation,
			startIndex: phrase.start_index,
			endIndex: phrase.end_index
		};
	}

	// Single difficult word.
	const dw = difficultWordMap.get(tokenIndex);
	if (dw) {
		const token = tokens[tokenIndex];
		return {
			kind: 'word',
			tokenIndex,
			original: token?.text ?? '',
			translation: dw.translation,
			lemma: dw.lemma,
			cefrLevel: dw.cefr_level,
			fromGlossary: dw.source === 'glossary'
		};
	}

	// The vocabulary overlay: words and phrases the LLM no longer annotates
	// because the user has already looked them up.
	const vocabPhrase = matchPhraseAt(vocabIndex, tokens, tokenIndex);
	if (vocabPhrase) {
		return {
			kind: 'phrase',
			original: sliceText(tokens, vocabPhrase.startIndex, vocabPhrase.endIndex, originalText),
			phraseType: vocabPhrase.entry.latest_phrase_type ?? '',
			translationOrDefinition: vocabPhrase.entry.latest_translation,
			startIndex: vocabPhrase.startIndex,
			endIndex: vocabPhrase.endIndex,
			fromVocab: true,
			seenCount: vocabPhrase.entry.count
		};
	}

	const token = tokens[tokenIndex];
	const vocabWord = token ? matchWord(vocabIndex, token) : undefined;
	if (vocabWord) {
		return {
			kind: 'word',
			tokenIndex,
			original: token?.text ?? '',
			translation: vocabWord.latest_translation,
			// Show the stored lemma so a matched inflection is explained; the
			// reader already mutes it when it differs from the surface form.
			lemma: vocabWord.lemma,
			cefrLevel: vocabWord.latest_cefr_level ?? '',
			fromGlossary: false,
			fromVocab: true,
			seenCount: vocabWord.count
		};
	}

	return null;
}

// ---------------------------------------------------------------------------
// Keyboard navigation over the interactive tokens
// ---------------------------------------------------------------------------
//
// Pointer users reach a translation by tapping the underlined word. Keyboard
// users need the same reach, and making every one of an article's thousands of
// tokens a tab stop is not it. The reader therefore treats its interactive
// words as ONE composite widget with a roving tabindex: Tab enters the text
// once, arrows move between the words that actually answer to activation.
// These two helpers are the pure half of that behaviour.

/**
 * The ordered token indices a keyboard user steps through — every token that
 * responds to activation: an enrichment difficult word, an enrichment phrase,
 * or a vocabulary-overlay match. Mirrors {@link resolveClickContent}, which is
 * what decides whether a click does anything at all.
 *
 * A multi-token phrase contributes only the FIRST of its tokens: stopping on
 * each word of "spill the beans" would make one translation cost three key
 * presses, while a click anywhere in the range already opens the same panel.
 */
export function buildInteractiveIndices(
	tokens: Token[],
	difficultSet: ReadonlySet<number>,
	phraseMap: PhraseMap,
	vocabSet: ReadonlySet<number>
): number[] {
	const indices: number[] = [];
	const seenPhrases = new Set<Phrase>();

	for (const token of tokens) {
		const phrase = phraseMap.get(token.index);
		if (phrase) {
			// Emit at the first token that maps to this phrase rather than at
			// phrase.start_index, so a phrase whose start token is missing from the
			// stream (markdown span removal) stays reachable.
			if (seenPhrases.has(phrase)) continue;
			seenPhrases.add(phrase);
			indices.push(token.index);
			continue;
		}
		if (difficultSet.has(token.index) || vocabSet.has(token.index)) indices.push(token.index);
	}

	return indices;
}

/**
 * The next interactive token index in `direction`, for arrow-key navigation.
 *
 * `current` need not itself be interactive (the caller may pass the reading
 * position), in which case the nearest index on that side wins. Movement clamps
 * at both ends instead of wrapping — silently jumping from the last word of an
 * article back to the first reads as a bug, not as a feature.
 */
export function stepInteractiveIndex(
	indices: number[],
	current: number | null,
	direction: 1 | -1
): number | null {
	if (indices.length === 0) return null;
	if (current === null) return direction === 1 ? indices[0] : indices[indices.length - 1];

	if (direction === 1) {
		const next = indices.find((i) => i > current);
		return next ?? indices[indices.length - 1];
	}
	for (let i = indices.length - 1; i >= 0; i--) {
		if (indices[i] < current) return indices[i];
	}
	return indices[0];
}

// ---------------------------------------------------------------------------
// Debounce helper (used for progress tracking)
// ---------------------------------------------------------------------------

export function debounce<T extends (...args: Parameters<T>) => void>(
	fn: T,
	delayMs: number
): (...args: Parameters<T>) => void {
	let timer: ReturnType<typeof setTimeout> | undefined;
	return (...args: Parameters<T>) => {
		clearTimeout(timer);
		timer = setTimeout(() => fn(...args), delayMs);
	};
}
