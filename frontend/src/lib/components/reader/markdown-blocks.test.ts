import { describe, it, expect } from 'vitest';
import {
	buildMarkdownBlocks,
	commentText,
	groupComments,
	nestBlocks,
	type Block,
	type BlockNode,
	type CommentNode,
	type RenderNode,
	type InlineSegment
} from './markdown-blocks';
import type { Token } from '$lib/types';

// Minimal word tokenizer mirroring the backend contract: word tokens only
// (letters/digits/'/-), with byte offsets into the UTF-8 encoding of text.
function tokenize(text: string): Token[] {
	const tokens: Token[] = [];
	const enc = new TextEncoder();
	const re = /[\p{L}\p{N}][\p{L}\p{N}'-]*/gu;
	let index = 0;
	for (const m of text.matchAll(re)) {
		const start = enc.encode(text.slice(0, m.index)).length;
		const end = start + enc.encode(m[0]).length;
		tokens.push({ index: index++, text: m[0], start, end });
	}
	return tokens;
}

function build(text: string): Block[] {
	return buildMarkdownBlocks(tokenize(text), text);
}

/** Concatenate the visible text of an inline segment list (markers excluded). */
function inlineText(inline: InlineSegment[]): string {
	return inline
		.map((s) => {
			if (s.kind === 'image') return '';
			return s.text;
		})
		.join('');
}

/** Collect the word segments (interactive tokens) of an inline list. */
function words(inline: InlineSegment[]): { text: string; index: number; marks: string[] }[] {
	return inline
		.filter((s): s is Extract<InlineSegment, { kind: 'word' }> => s.kind === 'word')
		.map((s) => ({ text: s.text, index: s.index, marks: s.marks }));
}

describe('buildMarkdownBlocks', () => {
	it('keeps thousands of tokens in order across hundreds of blocks', () => {
		const lines = Array.from({ length: 400 }, (_, i) => `word${i} alpha beta gamma delta`);
		const text = lines.join('\n\n');
		const tokens: Token[] = [];
		for (const match of text.matchAll(/[a-z]+\d*/g)) {
			tokens.push({
				index: tokens.length,
				text: match[0],
				start: match.index,
				end: match.index + match[0].length
			});
		}
		const started = performance.now();
		const blocks = buildMarkdownBlocks(tokens, text);
		const indices = blocks.flatMap((block) =>
			block.kind === 'paragraph' ? words(block.inline).map((word) => word.index) : []
		);
		expect(indices).toEqual(tokens.map((token) => token.index));
		expect(performance.now() - started).toBeLessThan(1000);
	});

	it('parses an ATX heading and keeps words as interactive tokens', () => {
		const blocks = build('# Hello World\n\nA paragraph.');
		expect(blocks[0]).toMatchObject({ kind: 'heading', level: 1 });
		const heading = blocks[0] as Extract<Block, { kind: 'heading' }>;
		expect(words(heading.inline).map((w) => w.text)).toEqual(['Hello', 'World']);
		// Token indices are preserved from the global token stream.
		expect(words(heading.inline).map((w) => w.index)).toEqual([0, 1]);
		expect(blocks[1]).toMatchObject({ kind: 'paragraph' });
	});

	it('derives heading level from the number of hashes', () => {
		const blocks = build('### Deep');
		expect(blocks[0]).toMatchObject({ kind: 'heading', level: 3 });
	});

	it('renders bold and italic as marks while hiding the markers', () => {
		const blocks = build('This is **bold** and *italic* text.');
		const p = blocks[0] as Extract<Block, { kind: 'paragraph' }>;
		const bold = words(p.inline).find((w) => w.text === 'bold');
		const italic = words(p.inline).find((w) => w.text === 'italic');
		expect(bold?.marks).toEqual(['strong']);
		expect(italic?.marks).toEqual(['em']);
		// Marker asterisks are not part of the visible text.
		expect(inlineText(p.inline)).not.toContain('*');
	});

	it('renders inline code as a code mark', () => {
		const blocks = build('Call `fetch` now.');
		const p = blocks[0] as Extract<Block, { kind: 'paragraph' }>;
		const code = words(p.inline).find((w) => w.text === 'fetch');
		expect(code?.marks).toEqual(['code']);
		expect(inlineText(p.inline)).not.toContain('`');
	});

	it('keeps intraword underscores (snake_case) literal', () => {
		const blocks = build('The value is read_only here.');
		const p = blocks[0] as Extract<Block, { kind: 'paragraph' }>;
		// The underscore is not an emphasis delimiter: it survives verbatim and no
		// word carries an `em` mark.
		expect(inlineText(p.inline)).toContain('read_only');
		expect(words(p.inline).every((w) => !w.marks.includes('em'))).toBe(true);
	});

	it('parses a bullet list into items', () => {
		const blocks = build('- milk\n- eggs\n- bread');
		const list = blocks[0] as Extract<Block, { kind: 'list' }>;
		expect(list.kind).toBe('list');
		expect(list.ordered).toBe(false);
		expect(list.items.map((it) => inlineText(it).trim())).toEqual(['milk', 'eggs', 'bread']);
	});

	it('parses an ordered list', () => {
		const blocks = build('1. first\n2. second');
		const list = blocks[0] as Extract<Block, { kind: 'list' }>;
		expect(list.ordered).toBe(true);
		expect(list.items).toHaveLength(2);
	});

	it('strips the blockquote marker and records the nesting depth', () => {
		const blocks = build('> quoted wisdom');
		const quoted = blocks[0] as Extract<Block, { kind: 'paragraph' }>;
		expect(quoted.kind).toBe('paragraph');
		expect(quoted.depth).toBe(1);
		expect(inlineText(quoted.inline).trim()).toBe('quoted wisdom');
		expect(words(quoted.inline).map((w) => w.text)).toEqual(['quoted', 'wisdom']);
	});

	it('parses constructs inside a quote the same as outside it', () => {
		// The shape a comment thread has: an author heading and a body, one quote
		// level per reply (see internal/comments).
		const blocks = build('#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply.');
		expect(blocks.map((b) => [b.kind, b.depth])).toEqual([
			['heading', 0],
			['paragraph', 0],
			['heading', 1],
			['paragraph', 1]
		]);
		const author = blocks[2] as Extract<Block, { kind: 'heading' }>;
		expect(author.level).toBe(4);
		expect(inlineText(author.inline).trim()).toBe('bob');
	});

	it('counts every marker of a nested quote', () => {
		const blocks = build('> > > deep reply');
		expect(blocks[0].depth).toBe(3);
	});

	it('parses a fenced code block as non-interactive raw text', () => {
		const blocks = build('```\nconst x = 1;\n```');
		const code = blocks[0] as Extract<Block, { kind: 'code' }>;
		expect(code.kind).toBe('code');
		expect(code.text).toBe('const x = 1;');
	});

	it('parses a thematic break', () => {
		const blocks = build('a\n\n---\n\nb');
		expect(blocks.some((b) => b.kind === 'hr')).toBe(true);
	});

	it('parses a table with header and body cells', () => {
		const blocks = build('| Name | Age |\n| --- | --- |\n| Ann | 30 |');
		const table = blocks[0] as Extract<Block, { kind: 'table' }>;
		expect(table.kind).toBe('table');
		expect(table.header.map((c) => inlineText(c).trim())).toEqual(['Name', 'Age']);
		expect(table.rows).toHaveLength(1);
		expect(table.rows[0].map((c) => inlineText(c).trim())).toEqual(['Ann', '30']);
	});

	it('renders markdown links as link segments', () => {
		const blocks = build('See [the docs](https://example.com/docs) now.');
		const p = blocks[0] as Extract<Block, { kind: 'paragraph' }>;
		const link = p.inline.find((s) => s.kind === 'link');
		expect(link).toMatchObject({ kind: 'link', url: 'https://example.com/docs' });
	});

	it('keeps emphasis open across links and strips the closing marker', () => {
		const blocks = build(
			'*Newsletter of **Kyle Chayka**. Read [The New Yorker](https://example.com/ny) and [Instagram](https://example.com/ig).*'
		);
		const p = blocks[0] as Extract<Block, { kind: 'paragraph' }>;
		expect(inlineText(p.inline)).not.toContain('*');
		const links = p.inline.filter((s) => s.kind === 'link');
		expect(links).toHaveLength(2);
		for (const link of links) {
			expect(link.marks).toEqual(['em']);
		}
		const kyle = words(p.inline).find((w) => w.text === 'Kyle');
		expect(kyle?.marks).toEqual(['strong', 'em']);
	});

	it('merges soft-wrapped lines into one paragraph', () => {
		const blocks = build('line one\nline two\n\nnext para');
		expect(blocks).toHaveLength(2);
		expect(blocks[0].kind).toBe('paragraph');
		expect(blocks[1].kind).toBe('paragraph');
	});

	it('preserves global token indices across blocks', () => {
		const blocks = build('# Title\n\nbody word');
		const heading = blocks[0] as Extract<Block, { kind: 'heading' }>;
		const para = blocks[1] as Extract<Block, { kind: 'paragraph' }>;
		const headingIdx = words(heading.inline).map((w) => w.index);
		const paraIdx = words(para.inline).map((w) => w.index);
		// Indices are strictly increasing and unique across the document.
		expect(headingIdx).toEqual([0]);
		expect(paraIdx).toEqual([1, 2]);
	});
});

describe('nestBlocks', () => {
	function tree(text: string): BlockNode[] {
		return nestBlocks(build(text));
	}

	/** Compact shape of a tree: a block is its kind, a quote its children. */
	function shape(nodes: BlockNode[]): unknown[] {
		return nodes.map((n) => (n.kind === 'quote' ? [`quote${n.depth}`, shape(n.children)] : n.kind));
	}

	it('wraps each quote level in a container', () => {
		expect(tree('#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply.')).toBeDefined();
		expect(shape(tree('#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply.'))).toEqual([
			'heading',
			'paragraph',
			['quote1', ['heading', 'paragraph']]
		]);
	});

	it('nests a reply to a reply inside its parent', () => {
		expect(shape(tree('> #### bob\n>\n> Reply.\n>\n> > #### carol\n> >\n> > Deeper.'))).toEqual([
			['quote1', ['heading', 'paragraph', ['quote2', ['heading', 'paragraph']]]]
		]);
	});

	it('keeps two replies to the same parent on one rail', () => {
		// The separator between siblings stays quoted at the depth they share, so
		// they belong to the same quote level rather than to two stacked ones.
		expect(shape(tree('> #### bob\n>\n> First.\n>\n> #### carol\n>\n> Second.'))).toEqual([
			['quote1', ['heading', 'paragraph', 'heading', 'paragraph']]
		]);
	});

	it('closes the quote at an unquoted blank line', () => {
		// A top-level comment following a reply must not end up inside it.
		expect(shape(tree('> #### bob\n>\n> Reply.\n\n#### dave\n\nRoot again.'))).toEqual([
			['quote1', ['heading', 'paragraph']],
			'heading',
			'paragraph'
		]);
	});

	it('returns to the shallower level after a deep chain', () => {
		const text = '> #### bob\n>\n> > #### carol\n> >\n> > Deep.\n>\n> #### bob again\n>\n> Back.';
		expect(shape(tree(text))).toEqual([
			['quote1', ['heading', ['quote2', ['heading', 'paragraph']], 'heading', 'paragraph']]
		]);
	});

	it('leaves unquoted blocks at the root', () => {
		expect(shape(tree('Plain paragraph.\n\n---\n\nAnother one.'))).toEqual([
			'paragraph',
			'hr',
			'paragraph'
		]);
	});
});

describe('groupComments', () => {
	function comments(text: string): RenderNode[] {
		return groupComments(nestBlocks(build(text)));
	}

	/** Compact shape: a comment as "author(replies)" with its children nested. */
	function shape(nodes: RenderNode[]): unknown[] {
		return nodes.map((n) => {
			if (n.kind === 'comment') {
				const author = n.heading.kind === 'heading' ? inlineText(n.heading.inline).trim() : '?';
				return [`${author}(${n.replies})@${n.depth}`, shape(n.children)];
			}
			if (n.kind === 'quote') return ['quote', shape(n.children)];
			return n.kind;
		});
	}

	const thread =
		'#### alice\n\nRoot.\n\n' +
		'> #### bob\n>\n> Reply.\n>\n' +
		'> > #### carol\n> >\n> > Deeper.\n>\n' +
		'> #### dave\n>\n> Other reply.\n\n' +
		'#### erin\n\nSecond root.';

	it('nests each reply under the comment it answers', () => {
		expect(shape(comments(thread))).toEqual([
			[
				'alice(3)@0',
				[
					'paragraph',
					['bob(1)@1', ['paragraph', ['carol(0)@2', ['paragraph']]]],
					['dave(0)@1', ['paragraph']]
				]
			],
			['erin(0)@0', ['paragraph']]
		]);
	});

	it('separates siblings so folding one does not fold the other', () => {
		// bob and dave share a quote level in the block tree; as comments they are
		// two nodes, which is the whole point of the regrouping.
		const [alice] = comments(thread) as [Extract<RenderNode, { kind: 'comment' }>];
		const replies = alice.children.filter((n) => n.kind === 'comment');
		expect(replies).toHaveLength(2);
		expect(replies[0].key).not.toBe(replies[1].key);
	});

	it('keys a comment by the first word of its author line', () => {
		const [alice] = comments('#### alice\n\nRoot.') as [Extract<RenderNode, { kind: 'comment' }>];
		// "alice" is the first word token in the source, index 0.
		expect(alice.key).toBe(0);
	});

	it('counts every nested comment as a reply', () => {
		const [alice] = comments(thread) as [Extract<RenderNode, { kind: 'comment' }>];
		expect(alice.replies).toBe(3);
	});

	it('keeps a quotation inside the body instead of making it a comment', () => {
		const nodes = comments('#### bob\n\n> *what alice said*\n\nMy answer.');
		const [bob] = nodes as [Extract<RenderNode, { kind: 'comment' }>];
		expect(bob.replies).toBe(0);
		expect(bob.children.map((n) => n.kind)).toEqual(['quote', 'paragraph']);
	});

	it('leaves an article without author lines untouched', () => {
		expect(shape(comments('Just prose.\n\nMore prose.'))).toEqual(['paragraph', 'paragraph']);
	});
});

describe('commentText', () => {
	function first(text: string): CommentNode {
		const [node] = groupComments(nestBlocks(build(text))) as CommentNode[];
		return node;
	}

	it('returns the body without the author line', () => {
		expect(commentText(first('#### alice\n\nRoot comment.'))).toBe('Root comment.');
	});

	it('leaves out the replies so copying a comment copies only that comment', () => {
		const text =
			'#### alice\n\nRoot.\n\n> #### bob\n>\n> Reply.\n>\n> > #### carol\n> >\n> > Deeper.';
		expect(commentText(first(text))).toBe('Root.');
	});

	it('separates paragraphs with a blank line and keeps list items on their own lines', () => {
		expect(commentText(first('#### alice\n\nFirst para.\n\nSecond para.\n\n- milk\n- eggs'))).toBe(
			'First para.\n\nSecond para.\n\nmilk\neggs'
		);
	});

	it('keeps the text of a quotation inside the body', () => {
		expect(commentText(first('#### bob\n\n> what alice said\n\nMy answer.'))).toBe(
			'what alice said\n\nMy answer.'
		);
	});

	it('keeps the text of a fenced code block', () => {
		expect(commentText(first('#### bob\n\nTry this:\n\n```\nconst x = 1;\n```'))).toBe(
			'Try this:\n\nconst x = 1;'
		);
	});

	it('keeps the indentation of copied code', () => {
		expect(commentText(first('#### bob\n\n```\n  indented();\n```'))).toBe('  indented();');
	});

	it('writes out the URL of a link the commenter labelled', () => {
		expect(commentText(first('#### bob\n\nSee [the docs](https://example.com/docs) first.'))).toBe(
			'See the docs (https://example.com/docs) first.'
		);
	});

	it('prints a bare link once, as its URL', () => {
		// A bare link reaches the reader labelled with its host; copying the label
		// too would repeat what the URL already says.
		expect(commentText(first('#### bob\n\n[example.com](https://example.com/a?b=1)'))).toBe(
			'https://example.com/a?b=1'
		);
	});

	it('writes a table row per line', () => {
		const text = '#### bob\n\n| Name | Age |\n| --- | --- |\n| Ann | 30 |';
		expect(commentText(first(text))).toBe('Name | Age\nAnn | 30');
	});

	it('returns an empty string for a comment with no body', () => {
		expect(commentText(first('#### alice\n\n> #### bob\n>\n> Reply.'))).toBe('');
	});
});
