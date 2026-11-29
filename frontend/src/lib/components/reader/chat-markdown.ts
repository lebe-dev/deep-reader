// Safe, dependency-free Markdown block and inline parser for assistant chat
// messages. Renders natively through Svelte templates without raw HTML injection.

export type InlineSpan =
	| { kind: 'text'; text: string }
	| { kind: 'code'; text: string }
	| { kind: 'strong'; text: string }
	| { kind: 'em'; text: string };

export type ChatBlock =
	| { kind: 'paragraph'; spans: InlineSpan[] }
	| { kind: 'heading'; spans: InlineSpan[] }
	| { kind: 'blockquote'; spans: InlineSpan[] }
	| { kind: 'code'; code: string; language?: string }
	| { kind: 'list'; ordered: boolean; items: InlineSpan[][] };

const INLINE_TOKEN_RE = /(`[^`]+`|\*\*[^*]+\*\*|\*[^*\n]+\*)/g;

export function parseInlineSpans(text: string): InlineSpan[] {
	const spans: InlineSpan[] = [];
	let lastIndex = 0;
	for (const match of text.matchAll(INLINE_TOKEN_RE)) {
		const idx = match.index ?? 0;
		if (idx > lastIndex) {
			spans.push({ kind: 'text', text: text.slice(lastIndex, idx) });
		}
		const raw = match[0];
		if (raw.startsWith('`') && raw.endsWith('`')) {
			spans.push({ kind: 'code', text: raw.slice(1, -1) });
		} else if (raw.startsWith('**') && raw.endsWith('**')) {
			spans.push({ kind: 'strong', text: raw.slice(2, -2) });
		} else if (raw.startsWith('*') && raw.endsWith('*')) {
			spans.push({ kind: 'em', text: raw.slice(1, -1) });
		} else {
			spans.push({ kind: 'text', text: raw });
		}
		lastIndex = idx + raw.length;
	}
	if (lastIndex < text.length) {
		spans.push({ kind: 'text', text: text.slice(lastIndex) });
	}
	return spans.length > 0 ? spans : [{ kind: 'text', text }];
}

export function parseChatMarkdown(source: string): ChatBlock[] {
	const normalized = source.replace(/\r\n/g, '\n').trim();
	if (!normalized) return [];

	const lines = normalized.split('\n');
	const blocks: ChatBlock[] = [];
	let i = 0;

	while (i < lines.length) {
		const line = lines[i];

		if (line.trim() === '') {
			i++;
			continue;
		}

		// Fenced code block
		const fenceMatch = line.match(/^```(\S*)\s*$/);
		if (fenceMatch) {
			const language = fenceMatch[1] || undefined;
			const codeLines: string[] = [];
			i++;
			while (i < lines.length && !lines[i].startsWith('```')) {
				codeLines.push(lines[i]);
				i++;
			}
			if (i < lines.length) i++;
			blocks.push({ kind: 'code', code: codeLines.join('\n'), language });
			continue;
		}

		// Heading
		const headingMatch = line.match(/^#{1,4}\s+(.+)$/);
		if (headingMatch) {
			blocks.push({ kind: 'heading', spans: parseInlineSpans(headingMatch[1].trim()) });
			i++;
			continue;
		}

		// Blockquote
		if (line.trimStart().startsWith('>')) {
			const quoteLines: string[] = [];
			while (i < lines.length && lines[i].trimStart().startsWith('>')) {
				quoteLines.push(lines[i].trimStart().replace(/^>\s?/, ''));
				i++;
			}
			blocks.push({ kind: 'blockquote', spans: parseInlineSpans(quoteLines.join(' ').trim()) });
			continue;
		}

		// Unordered list
		if (/^\s*[-*]\s+/.test(line)) {
			const items: InlineSpan[][] = [];
			while (i < lines.length && /^\s*[-*]\s+/.test(lines[i])) {
				items.push(parseInlineSpans(lines[i].replace(/^\s*[-*]\s+/, '').trim()));
				i++;
			}
			blocks.push({ kind: 'list', ordered: false, items });
			continue;
		}

		// Ordered list
		if (/^\s*\d+\.\s+/.test(line)) {
			const items: InlineSpan[][] = [];
			while (i < lines.length && /^\s*\d+\.\s+/.test(lines[i])) {
				items.push(parseInlineSpans(lines[i].replace(/^\s*\d+\.\s+/, '').trim()));
				i++;
			}
			blocks.push({ kind: 'list', ordered: true, items });
			continue;
		}

		// Paragraph
		const paraLines: string[] = [];
		while (
			i < lines.length &&
			lines[i].trim() !== '' &&
			!lines[i].startsWith('```') &&
			!/^#{1,4}\s+/.test(lines[i]) &&
			!lines[i].trimStart().startsWith('>') &&
			!/^\s*[-*]\s+/.test(lines[i]) &&
			!/^\s*\d+\.\s+/.test(lines[i])
		) {
			paraLines.push(lines[i].trim());
			i++;
		}
		if (paraLines.length > 0) {
			blocks.push({ kind: 'paragraph', spans: parseInlineSpans(paraLines.join(' ')) });
		}
	}

	return blocks;
}
