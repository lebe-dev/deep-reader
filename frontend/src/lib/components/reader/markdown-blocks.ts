// Markdown block parser for the reader — turns an article's raw Markdown
// (original_text) plus its deterministic word tokens into a structured block
// tree the reader renders, WITHOUT losing token interactivity.
//
// The backend only marks an article content_format = "markdown" when its
// original_text is genuine Markdown (see internal/markdown.DetectFormat). In
// that case original_text still contains the Markdown markers (`#`, `**`, `>`,
// `-`, `|`, …) at their original byte offsets, so the word tokens — whose
// offsets index into original_text — remain valid: markers are punctuation the
// tokenizer skips, living in the gaps between word tokens.
//
// This module reconstructs the document structure (headings, paragraphs, lists,
// blockquotes, fenced code, tables, thematic breaks) and inline emphasis
// (bold / italic / inline code / strikethrough) from those markers, emitting:
//   - block elements the reader wraps in <h1>/<p>/<ul>/<blockquote>/…, and
//   - inline word segments that keep their global token `index` (so tap-to-
//     translate, progress tracking, and sentence long-press all keep working),
//     each tagged with the emphasis marks active at its position.
//
// Markers themselves are dropped from the visible output. It is a pragmatic,
// line-based parser (not a full CommonMark implementation): the failure mode of
// an unhandled construct is a cosmetic stray marker, matching the backend's
// own text.go philosophy.

import type { Token } from '$lib/types';
import { buildByteToStrMap, findMarkdownSpans, type MarkdownSpan } from './reader-utils';

// ---------------------------------------------------------------------------
// Public types
// ---------------------------------------------------------------------------

/** Inline emphasis applied to a run of text. Rendered as CSS, not nested tags,
 *  so word segments stay individually interactive. */
export type InlineMark = 'strong' | 'em' | 'code' | 'strike';

/** A single inline render unit inside a block. Word segments carry the global
 *  token index and stay interactive; gaps/images/links mirror the plain reader. */
export type InlineSegment =
	| { kind: 'word'; text: string; index: number; marks: InlineMark[] }
	| { kind: 'gap'; text: string; marks: InlineMark[] }
	| { kind: 'image'; alt: string; url: string }
	| { kind: 'link'; text: string; url: string; marks: InlineMark[]; sourceStart: number };

/** A structural block parsed from the Markdown. */
export type BlockBody =
	| { kind: 'heading'; level: number; inline: InlineSegment[] }
	| { kind: 'paragraph'; inline: InlineSegment[] }
	| { kind: 'list'; ordered: boolean; items: InlineSegment[][] }
	| { kind: 'code'; text: string; lines: Line[] }
	| { kind: 'table'; header: InlineSegment[][]; rows: InlineSegment[][][] }
	| { kind: 'hr' };

/**
 * A block plus its blockquote nesting.
 *
 * `depth` is how many `>` markers the block sits behind — 0 for ordinary body
 * text, and for a comment thread (`internal/comments`) the reply depth of the
 * comment it belongs to. `breakDepth` is the shallowest blank line seen since
 * the previous block: a blank line ends every quote level deeper than itself,
 * which is what separates two quotes at the same depth from one quote that
 * simply continues. Both are consumed by `nestBlocks`.
 */
export type Block = BlockBody & { depth: number; breakDepth: number };

/** A quote level in the nested tree: the container `nestBlocks` wraps a run of
 *  deeper blocks in. For a comment thread this is one reply level — the reader
 *  draws it as an indented column with a rail. */
export interface QuoteNode {
	kind: 'quote';
	depth: number;
	children: BlockNode[];
}

/** A heading block — in a thread, the author line of a comment. */
export type HeadingBlock = Extract<Block, { kind: 'heading' }>;

/** A node of the nested block tree: either a block or a quote level. */
export type BlockNode = Block | QuoteNode;

/**
 * One comment of a discussion thread: its author line, everything it said, and
 * the replies nested under it — the unit the reader folds.
 *
 * `key` is the token index of the first word of the author line. It is the fold
 * identity persisted locally and on the server: a token index is stable across
 * devices (unlike a byte offset, which differs between Go's UTF-8 and the
 * browser's UTF-16) and is what the reader already uses to name a position
 * inside an article. A comment whose author line carries no word token gets
 * key -1 and simply cannot be folded.
 */
export interface CommentNode {
	kind: 'comment';
	key: number;
	/** Nesting level: 0 for a top-level comment, +1 per reply. */
	depth: number;
	/** The author line. */
	heading: HeadingBlock;
	/** The comment body and the replies to it. */
	children: RenderNode[];
	/** How many comments are nested inside, at any depth ("N replies" when folded). */
	replies: number;
}

/** A node of the tree the reader renders: a thread groups blocks into comments. */
export type RenderNode = BlockNode | CommentNode;

// ---------------------------------------------------------------------------
// Block-level patterns (mirroring internal/markdown/text.go)
// ---------------------------------------------------------------------------

const headingRe = /^(\s{0,3})(#{1,6})(\s+)(.*)$/;
const blockquoteRe = /^\s{0,3}>\s?/;
const listItemRe = /^(\s*)([-*+]|\d+[.)])(\s+)(.*)$/;
const tableDelimRe = /^\|?[\s:|-]+\|[\s:|-]*$/;

/** Returns "```" or "~~~" if trimmed opens/closes a code fence, else "". */
function fenceMarker(trimmed: string): string {
	if (trimmed.startsWith('```')) return '```';
	if (trimmed.startsWith('~~~')) return '~~~';
	return '';
}

/** Three or more of the same marker (-, *, _), spaces allowed, nothing else. */
function isHorizontalRule(trimmed: string): boolean {
	let marker = '';
	let count = 0;
	for (const ch of trimmed) {
		if (ch === ' ' || ch === '\t') continue;
		if (ch === '-' || ch === '*' || ch === '_') {
			if (count === 0) marker = ch;
			else if (ch !== marker) return false;
			count++;
		} else {
			return false;
		}
	}
	return count >= 3;
}

/** A Markdown table delimiter row, e.g. `| --- | :--: |`. */
function isTableDelimiter(trimmed: string): boolean {
	return trimmed.includes('|') && trimmed.includes('-') && tableDelimRe.test(trimmed);
}

// ---------------------------------------------------------------------------
// Line model — text plus its [start, end) string offsets (end excludes "\n").
// ---------------------------------------------------------------------------

interface Line {
	text: string;
	start: number;
	end: number;
}

/**
 * Strip the blockquote markers from a line, returning the remaining content
 * (with its offsets shifted past the markers) and how many markers there were.
 * Nesting depth is read here once, so every construct below — headings, lists,
 * code fences — parses the same inside a quote as outside it.
 */
function stripQuoteMarkers(line: Line): { line: Line; depth: number } {
	let { text, start } = line;
	let depth = 0;
	for (;;) {
		const m = blockquoteRe.exec(text);
		if (!m) break;
		depth++;
		start += m[0].length;
		text = text.slice(m[0].length);
	}
	return { line: { text, start, end: line.end }, depth };
}

function splitLines(text: string): Line[] {
	const lines: Line[] = [];
	let offset = 0;
	for (const raw of text.split('\n')) {
		lines.push({ text: raw, start: offset, end: offset + raw.length });
		offset += raw.length + 1; // +1 for the consumed "\n"
	}
	return lines;
}

// ---------------------------------------------------------------------------
// String-space tokens — token offsets are byte offsets; the reader works in JS
// string space, so map them once up front.
// ---------------------------------------------------------------------------

interface SToken {
	index: number;
	text: string;
	start: number; // string index (inclusive)
	end: number; // string index (exclusive)
}

interface Range {
	start: number;
	end: number;
}

// ---------------------------------------------------------------------------
// Inline emphasis scanning
// ---------------------------------------------------------------------------

/** Per-character emphasis state for a substring: which marks apply and which
 *  characters are markers to hide. */
interface EmphasisScan {
	marks: InlineMark[][];
	hide: boolean[];
}

const MARK_ORDER: InlineMark[] = ['strong', 'em', 'code', 'strike'];

function isSpace(ch: string | undefined): boolean {
	return ch === undefined || ch === ' ' || ch === '\t' || ch === '\n';
}

function isWordChar(ch: string | undefined): boolean {
	return ch !== undefined && /[\p{L}\p{N}]/u.test(ch);
}

/**
 * Scan a clean substring (no image/link syntax) for emphasis delimiters,
 * producing, per character, the active marks and whether the character is a
 * delimiter to hide. Uses a toggle model with "flanking-lite" rules: an opening
 * delimiter must be followed by a non-space, a closing one preceded by a
 * non-space — so stray `*`/`_` in prose (e.g. "5 * 3") stay literal. Inline
 * code (`` ` ``) suppresses all other emphasis until it closes.
 */
function scanEmphasis(s: string): EmphasisScan {
	const marks: InlineMark[][] = new Array(s.length);
	const hide: boolean[] = new Array(s.length).fill(false);
	const active = { strong: false, em: false, code: false, strike: false };

	const current = (): InlineMark[] => MARK_ORDER.filter((m) => active[m]);

	// canToggle: flanking-lite. markerLen is the delimiter length.
	const canToggle = (on: boolean, i: number, markerLen: number): boolean => {
		if (!on) return !isSpace(s[i + markerLen]); // opening → next is content
		return !isSpace(s[i - 1]); // closing → previous is content
	};

	let i = 0;
	while (i < s.length) {
		const c = s[i];
		const n = s[i + 1];

		if (c === '`') {
			active.code = !active.code;
			hide[i] = true;
			marks[i] = [];
			i++;
			continue;
		}
		if (active.code) {
			// Raw code content keeps the code mark; nothing else toggles inside.
			marks[i] = current();
			i++;
			continue;
		}

		if ((c === '*' && n === '*') || (c === '_' && n === '_')) {
			if (canToggle(active.strong, i, 2)) {
				active.strong = !active.strong;
				hide[i] = hide[i + 1] = true;
				marks[i] = marks[i + 1] = current();
				i += 2;
				continue;
			}
		} else if (c === '~' && n === '~') {
			if (canToggle(active.strike, i, 2)) {
				active.strike = !active.strike;
				hide[i] = hide[i + 1] = true;
				marks[i] = marks[i + 1] = current();
				i += 2;
				continue;
			}
		} else if (c === '*' || c === '_') {
			// Underscore inside a word (snake_case) is never a delimiter.
			const intraword = c === '_' && isWordChar(s[i - 1]) && isWordChar(s[i + 1]);
			if (!intraword && canToggle(active.em, i, 1)) {
				active.em = !active.em;
				hide[i] = true;
				marks[i] = current();
				i++;
				continue;
			}
		}

		marks[i] = current();
		i++;
	}

	return { marks, hide };
}

// ---------------------------------------------------------------------------
// Inline segment construction
// ---------------------------------------------------------------------------

/** Build inline segments for an ordered list of content ranges. Ranges are
 *  joined with a single space so soft-wrapped lines / stripped markers don't
 *  fuse adjacent words. */
function buildInline(
	stokens: SToken[],
	text: string,
	ranges: Range[],
	spans: MarkdownSpan[],
	position: { token: number; span: number }
): InlineSegment[] {
	const out: InlineSegment[] = [];
	ranges.forEach((range, ri) => {
		if (ri > 0) out.push({ kind: 'gap', text: ' ', marks: [] });
		appendRange(out, stokens, text, range, spans, position);
	});
	return out;
}

/** Scan emphasis across a full range, masking link/image spans with opaque
 *  placeholder characters so emphasis opened before a link stays active across
 *  it and closes cleanly after it. */
function scanRangeEmphasis(text: string, range: Range, within: MarkdownSpan[]): EmphasisScan {
	if (within.length === 0) return scanEmphasis(text.slice(range.start, range.end));
	let masked = '';
	let pos = range.start;
	for (const sp of within) {
		masked += text.slice(pos, sp.start) + 'a'.repeat(sp.end - sp.start);
		pos = sp.end;
	}
	masked += text.slice(pos, range.end);
	return scanEmphasis(masked);
}

/** Append the inline segments for a single content range, splitting around any
 *  markdown image/link spans and applying emphasis marks to the rest. */
function appendRange(
	out: InlineSegment[],
	stokens: SToken[],
	text: string,
	range: Range,
	spans: MarkdownSpan[],
	position: { token: number; span: number }
): void {
	const within: MarkdownSpan[] = [];
	while (position.span < spans.length && spans[position.span].start < range.start) position.span++;
	while (position.span < spans.length && spans[position.span].end <= range.end) {
		const sp = spans[position.span++];
		if (within.length > 0 && sp.start < within[within.length - 1].end) continue; // overlap guard
		within.push(sp);
	}

	const scan = scanRangeEmphasis(text, range, within);
	let cursor = range.start;
	for (const sp of within) {
		appendEmphasized(
			out,
			stokens,
			text,
			{ start: cursor, end: sp.start },
			range.start,
			scan,
			position
		);
		const linkMarks = scan.marks[sp.start - range.start] ?? [];
		out.push(
			sp.kind === 'image'
				? { kind: 'image', alt: sp.text, url: sp.url }
				: { kind: 'link', text: sp.text, url: sp.url, marks: linkMarks, sourceStart: sp.start + 1 }
		);
		cursor = sp.end;
	}
	appendEmphasized(
		out,
		stokens,
		text,
		{ start: cursor, end: range.end },
		range.start,
		scan,
		position
	);
}

/** Append word + gap segments for a clean range (no image/link syntax),
 *  applying emphasis marks and dropping hidden marker characters. */
function appendEmphasized(
	out: InlineSegment[],
	stokens: SToken[],
	text: string,
	range: Range,
	scanStart: number,
	scan: EmphasisScan,
	position: { token: number; span: number }
): void {
	if (range.end <= range.start) return;

	const { marks, hide } = scan;

	// Reveal the visible text of [a, b) with hidden markers removed, using
	// absolute source indices.
	const visible = (a: number, b: number): string => {
		let s = '';
		for (let i = a; i < b; i++) if (!hide[i - scanStart]) s += text[i];
		return s;
	};
	const marksAt = (i: number): InlineMark[] => marks[i - scanStart] ?? [];

	let cursor = range.start; // absolute string index
	while (position.token < stokens.length && stokens[position.token].end <= cursor) position.token++;
	while (position.token < stokens.length) {
		const t = stokens[position.token];
		if (t.start >= range.end) break;
		position.token++;
		if (t.end <= cursor || t.start < cursor) continue;

		if (t.start > cursor) {
			const g = visible(cursor, t.start);
			if (g) out.push({ kind: 'gap', text: g, marks: [] });
		}
		out.push({ kind: 'word', text: t.text, index: t.index, marks: marksAt(t.start) });
		cursor = t.end;
	}
	if (cursor < range.end) {
		const g = visible(cursor, range.end);
		if (g) out.push({ kind: 'gap', text: g, marks: [] });
	}
}

// ---------------------------------------------------------------------------
// Table parsing
// ---------------------------------------------------------------------------

/** Split a table row line into per-cell ranges (absolute string offsets),
 *  dropping the empty cells produced by leading/trailing pipes. */
function splitCells(line: Line): Range[] {
	const cells: Range[] = [];
	let segStart = line.start;
	for (let i = 0; i < line.text.length; i++) {
		if (line.text[i] === '|') {
			cells.push({ start: segStart, end: line.start + i });
			segStart = line.start + i + 1;
		}
	}
	cells.push({ start: segStart, end: line.end });

	// Drop edge cells that are empty (artifacts of `| a | b |` border pipes).
	const nonEmpty = (r: Range) => cellText(line, r) !== '';
	if (cells.length && !nonEmpty(cells[0])) cells.shift();
	if (cells.length && !nonEmpty(cells[cells.length - 1])) cells.pop();
	return cells;
}

/** Trimmed text of a range that lies within a single line. */
function cellText(line: Line, r: Range): string {
	return line.text.slice(r.start - line.start, r.end - line.start).trim();
}

// ---------------------------------------------------------------------------
// Top-level parse
// ---------------------------------------------------------------------------

/**
 * Parse Markdown into a block tree, preserving the interactive word tokens.
 *
 * tokens are the article's deterministic word tokens (byte offsets into the
 * UTF-8 encoding of `text`); `text` is the raw Markdown (original_text). Use
 * only when the article's content_format is "markdown"; plain articles should
 * continue to use buildRenderSegments.
 */
export function buildMarkdownBlocks(tokens: Token[], text: string): Block[] {
	const byteToStr = buildByteToStrMap(text);
	const strIdx = (byte: number): number => byteToStr[byte] ?? text.length;
	const stokens: SToken[] = tokens.map((t) => ({
		index: t.index,
		text: t.text,
		start: strIdx(t.start),
		end: strIdx(t.end)
	}));
	const spans = findMarkdownSpans(text);
	const stripped = splitLines(text).map(stripQuoteMarkers);
	const lines = stripped.map((s) => s.line);
	const depths = stripped.map((s) => s.depth);

	const position = { token: 0, span: 0 };
	const inline = (ranges: Range[]): InlineSegment[] =>
		buildInline(stokens, text, ranges, spans, position);

	const blocks: Block[] = [];
	let i = 0;

	// The shallowest blank line seen since the last block was pushed. A blank
	// line closes every quote level deeper than itself, so this is what tells
	// two sibling quotes apart from one quote that continues (see Block).
	let breakDepth = Number.POSITIVE_INFINITY;

	/** Push a block, stamping the nesting it was parsed at. */
	const push = (body: BlockBody, depth: number): void => {
		blocks.push({ ...body, depth, breakDepth });
		breakDepth = Number.POSITIVE_INFINITY;
	};

	const isBlockStart = (idx: number): boolean => {
		const ln = lines[idx];
		const trimmed = ln.text.trim();
		if (trimmed === '') return true;
		if (headingRe.test(ln.text) || listItemRe.test(ln.text)) return true;
		if (isHorizontalRule(trimmed) || fenceMarker(trimmed)) return true;
		if (
			ln.text.includes('|') &&
			idx + 1 < lines.length &&
			isTableDelimiter(lines[idx + 1].text.trim())
		)
			return true;
		return false;
	};

	while (i < lines.length) {
		const line = lines[i];
		const trimmed = line.text.trim();
		const depth = depths[i];

		if (trimmed === '') {
			breakDepth = Math.min(breakDepth, depth);
			i++;
			continue;
		}

		// Fenced code block — collect verbatim, drop the fences.
		const fence = fenceMarker(trimmed);
		if (fence) {
			const codeLines: Line[] = [];
			i++;
			while (i < lines.length && !lines[i].text.trim().startsWith(fence)) {
				codeLines.push(lines[i]);
				i++;
			}
			if (i < lines.length) i++; // consume closing fence
			push(
				{ kind: 'code', text: codeLines.map((line) => line.text).join('\n'), lines: codeLines },
				depth
			);
			continue;
		}

		// Heading.
		const h = headingRe.exec(line.text);
		if (h) {
			const level = h[2].length;
			const contentStart = line.start + h[1].length + h[2].length + h[3].length;
			push(
				{ kind: 'heading', level, inline: inline([{ start: contentStart, end: line.end }]) },
				depth
			);
			i++;
			continue;
		}

		// Thematic break.
		if (isHorizontalRule(trimmed)) {
			push({ kind: 'hr' }, depth);
			i++;
			continue;
		}

		// Table: a row followed by a delimiter row.
		if (
			line.text.includes('|') &&
			i + 1 < lines.length &&
			isTableDelimiter(lines[i + 1].text.trim())
		) {
			const header = splitCells(line).map((c) => inline([c]));
			i += 2; // header + delimiter
			const rows: InlineSegment[][][] = [];
			while (
				i < lines.length &&
				depths[i] === depth &&
				lines[i].text.includes('|') &&
				lines[i].text.trim() !== ''
			) {
				rows.push(splitCells(lines[i]).map((c) => inline([c])));
				i++;
			}
			push({ kind: 'table', header, rows }, depth);
			continue;
		}

		// List — consecutive items; non-marker non-blank lines extend the last item.
		const li = listItemRe.exec(line.text);
		if (li) {
			const ordered = /\d/.test(li[2]);
			const items: InlineSegment[][] = [];
			while (i < lines.length && depths[i] === depth) {
				const cur = lines[i];
				if (cur.text.trim() === '') break;
				const m = listItemRe.exec(cur.text);
				if (m) {
					const contentStart = cur.start + m[1].length + m[2].length + m[3].length;
					items.push(inline([{ start: contentStart, end: cur.end }]));
					i++;
				} else if (items.length > 0) {
					const extra = inline([{ start: cur.start, end: cur.end }]);
					items[items.length - 1] = [
						...items[items.length - 1],
						{ kind: 'gap', text: ' ', marks: [] },
						...extra
					];
					i++;
				} else {
					break;
				}
			}
			push({ kind: 'list', ordered, items }, depth);
			continue;
		}

		// Paragraph — accumulate soft-wrapped lines up to the next block boundary.
		const ranges: Range[] = [];
		while (
			i < lines.length &&
			depths[i] === depth &&
			lines[i].text.trim() !== '' &&
			!isBlockStart(i)
		) {
			ranges.push({ start: lines[i].start, end: lines[i].end });
			i++;
		}
		if (ranges.length > 0) {
			push({ kind: 'paragraph', inline: inline(ranges) }, depth);
		} else {
			i++; // safety: never stall
		}
	}

	return blocks;
}

/**
 * Group a flat block list into the quote tree the reader renders: each level of
 * blockquote nesting becomes a QuoteNode wrapping the blocks inside it.
 *
 * A block opens as many levels as its `depth` requires and closes every level
 * deeper than the blank line that preceded it (`breakDepth`), so two comments
 * replying to the same parent share one level — the indentation rail they share
 * in the thread — while a comment that returns to a shallower level starts a
 * new one.
 */
export function nestBlocks(blocks: Block[]): BlockNode[] {
	const root: BlockNode[] = [];
	const stack: QuoteNode[] = [];

	const container = (): BlockNode[] => (stack.length ? stack[stack.length - 1].children : root);

	for (const block of blocks) {
		const keep = Math.min(block.depth, block.breakDepth);
		while (stack.length > keep) stack.pop();
		while (stack.length < block.depth) {
			const node: QuoteNode = { kind: 'quote', depth: stack.length + 1, children: [] };
			container().push(node);
			stack.push(node);
		}
		container().push(block);
	}

	return root;
}

/**
 * Regroup a nested block tree into comments: each author line takes the blocks
 * that follow it, and the quote level after it holds its replies, which become
 * its children.
 *
 * This is what makes a branch foldable — the blocks of one comment and its whole
 * sub-thread become a single node — and it is why the reader nests comments
 * directly instead of rendering the raw quote levels: a quote level holds every
 * reply to the same parent, so folding one of them would fold its siblings too.
 *
 * A quote level with no author line in it is someone quoting rather than
 * replying, so it stays a QuoteNode inside the body it belongs to.
 */
export function groupComments(nodes: BlockNode[], depth = 0): RenderNode[] {
	const out: RenderNode[] = [];
	let current: CommentNode | null = null;

	const add = (node: RenderNode): void => {
		if (current) {
			current.children.push(node);
			return;
		}
		out.push(node);
	};

	for (const node of nodes) {
		if (node.kind === 'heading') {
			current = {
				kind: 'comment',
				key: headingKey(node),
				depth,
				heading: node,
				children: [],
				replies: 0
			};
			out.push(current);
			continue;
		}

		if (node.kind === 'quote') {
			// Replies live one level deeper than the comment they answer; a
			// quotation stays at the depth of the body that contains it.
			const inner = groupComments(node.children, current ? depth + 1 : depth);
			if (inner.some((n) => n.kind === 'comment')) {
				for (const child of inner) add(child);
			} else {
				add({ ...node, children: inner as BlockNode[] });
			}
			continue;
		}

		add(node);
	}

	for (const node of out) {
		if (node.kind === 'comment') node.replies = countComments(node.children);
	}
	return out;
}

/** Token index of the first word of an author line, or -1 when it has none. */
function headingKey(heading: HeadingBlock): number {
	for (const segment of heading.inline) {
		if (segment.kind === 'word') return segment.index;
	}
	return -1;
}

/**
 * The text of a comment as plain prose, ready for the clipboard: its body only,
 * replies excluded — sharing one comment should not drag the sub-thread along.
 *
 * The text mirrors what the reader shows, except that a link is spelled out with
 * its URL, since a copied comment without its links loses the very thing the
 * commenter meant to point at.
 */
export function commentText(node: CommentNode): string {
	return nodesText(node.children);
}

/** Plain text of a run of render nodes, one blank line between blocks. */
function nodesText(nodes: RenderNode[]): string {
	const parts: string[] = [];
	const add = (text: string): void => {
		const trimmed = text.trim();
		if (trimmed) parts.push(trimmed);
	};
	// Code keeps its leading whitespace: it is the only block whose indentation
	// carries meaning, so it is trimmed of blank lines only.
	const addRaw = (text: string): void => {
		if (text.trim()) parts.push(text.replace(/^\n+|\n+$/g, ''));
	};

	for (const node of nodes) {
		switch (node.kind) {
			case 'comment':
				// A reply, not part of this comment.
				break;
			case 'quote':
				add(nodesText(node.children));
				break;
			case 'heading':
			case 'paragraph':
				add(inlinePlainText(node.inline));
				break;
			case 'list':
				add(node.items.map((item) => inlinePlainText(item).trim()).join('\n'));
				break;
			case 'code':
				addRaw(node.text);
				break;
			case 'table':
				add(
					[node.header, ...node.rows]
						.map((row) => row.map((cell) => inlinePlainText(cell).trim()).join(' | '))
						.join('\n')
				);
				break;
			case 'hr':
				break;
		}
	}

	return parts.join('\n\n');
}

/** Plain text of one inline run, with links spelled out and images reduced to
 *  their alt text (a thread rarely has one, and a URL of an image says nothing). */
function inlinePlainText(segments: InlineSegment[]): string {
	return segments
		.map((segment) => {
			switch (segment.kind) {
				case 'link':
					return linkPlainText(segment.text, segment.url);
				case 'image':
					return segment.alt;
				default:
					return segment.text;
			}
		})
		.join('');
}

/** A link as clipboard text: the label, plus the URL unless the label already
 *  is the URL the reader derived from it (a bare link shows only its host). */
function linkPlainText(label: string, url: string): string {
	const text = label.trim();
	if (!text) return url;
	const bare = url.replace(/^https?:\/\//i, '').replace(/^www\./i, '');
	if (text === url || bare.toLowerCase().startsWith(text.toLowerCase())) return url;
	return `${text} (${url})`;
}

/** Number of comments nested in a subtree, at any depth. */
function countComments(nodes: RenderNode[]): number {
	let total = 0;
	for (const node of nodes) {
		if (node.kind === 'comment') {
			total += 1 + countComments(node.children);
			continue;
		}
		if (node.kind === 'quote') total += countComments(node.children);
	}
	return total;
}
