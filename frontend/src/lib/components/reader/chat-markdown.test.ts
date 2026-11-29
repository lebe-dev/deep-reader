import { describe, it, expect } from 'vitest';
import { parseChatMarkdown, parseInlineSpans } from './chat-markdown';
import { extractSentenceQuote } from './reader-utils';
import type { Token } from '$lib/types';

function tokenizeSimple(text: string): Token[] {
	const encoder = new TextEncoder();
	const tokens: Token[] = [];
	let byteOffset = 0;
	let i = 0;
	while (i < text.length) {
		while (i < text.length && /[\s.,!?;:"'()—-]/.test(text[i])) {
			byteOffset += encoder.encode(text[i]).length;
			i++;
		}
		const startChar = i;
		const startByte = byteOffset;
		while (i < text.length && !/[\s.,!?;:"'()—-]/.test(text[i])) {
			byteOffset += encoder.encode(text[i]).length;
			i++;
		}
		if (i > startChar) {
			tokens.push({
				index: tokens.length,
				text: text.slice(startChar, i),
				start: startByte,
				end: byteOffset
			});
		}
	}
	return tokens;
}

describe('parseChatMarkdown', () => {
	it('parses headings, lists, blockquotes, code blocks, and inline spans', () => {
		const md = [
			'## Key Idea',
			'',
			'This uses **bold**, *italic*, and `WAL` mode.',
			'',
			'> Quoted explanation',
			'',
			'- First bullet',
			'- Second `code` bullet',
			'',
			'```sql',
			'PRAGMA journal_mode = WAL;',
			'```'
		].join('\n');

		const blocks = parseChatMarkdown(md);
		expect(blocks.map((b) => b.kind)).toEqual([
			'heading',
			'paragraph',
			'blockquote',
			'list',
			'code'
		]);
		expect(parseInlineSpans('Use `foo` and **bar**')).toEqual([
			{ kind: 'text', text: 'Use ' },
			{ kind: 'code', text: 'foo' },
			{ kind: 'text', text: ' and ' },
			{ kind: 'strong', text: 'bar' }
		]);
	});
});

describe('extractSentenceQuote', () => {
	it('prefers enrichment sentence span and falls back to surrounding sentence with UTF-8 offsets', () => {
		const text = 'Café culture thrives. Second sentence has nuance! Third line.';
		const tokens = tokenizeSimple(text);

		// Annotated sentence covers tokens 0..2
		const annotated = extractSentenceQuote(1, tokens, text, [
			{ start_index: 0, end_index: 2, translation: 'Культура кафе процветает.' }
		]);
		expect(annotated).toBe('Café culture thrives');

		// Unannotated second sentence (tokens 3..6)
		const fallback = extractSentenceQuote(4, tokens, text, []);
		expect(fallback).toBe('Second sentence has nuance!');
	});
});
