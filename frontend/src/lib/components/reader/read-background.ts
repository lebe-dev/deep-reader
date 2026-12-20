type SourceText = { node: Text; start: number };
type TextGroup = { element: Element; columns: SourceText[][] };

function lowerBound(count: number, reached: (index: number) => boolean): number {
	let lo = 0;
	let hi = count;
	while (lo < hi) {
		const mid = (lo + hi) >>> 1;
		if (reached(mid)) hi = mid;
		else lo = mid + 1;
	}
	return lo;
}

function glyph(range: Range, text: SourceText, offset: number): DOMRect {
	const value = text.node.data;
	// Keep the range on a complete code point when probing a wrapped word.
	if (offset > 0 && (value.charCodeAt(offset) & 0xfc00) === 0xdc00) offset--;
	range.setStart(text.node, offset);
	range.setEnd(text.node, offset + ((value.codePointAt(offset) ?? 0) > 0xffff ? 2 : 1));
	return range.getBoundingClientRect();
}

function lineEdges(rect: DOMRect, node: Text) {
	const lineHeight = Number.parseFloat(getComputedStyle(node.parentElement!).lineHeight);
	const leading = Number.isFinite(lineHeight) ? Math.max(0, lineHeight - rect.height) / 2 : 0;
	return { top: rect.top - leading, bottom: rect.bottom + leading };
}

/** Index body text by source and group it by rendered block or table row. */
export function createReadGeometry(column: HTMLElement, byteToStr: number[]) {
	const groups = new Map<Element, Map<Element, SourceText[]>>();
	const source: SourceText[] = [];
	for (const element of column.querySelectorAll<HTMLElement>('[data-read-source]')) {
		const node = element.firstChild;
		if (!(node instanceof Text) || !node.length) continue;
		const text = { node, start: Number(element.dataset.readSource) };
		const block = element.closest('p, h1, h2, h3, h4, h5, h6, li, pre, tr') ?? column;
		const cell = element.closest('td, th') ?? block;
		let cells = groups.get(block);
		if (!cells) groups.set(block, (cells = new Map()));
		let columnText = cells.get(cell);
		if (!columnText) cells.set(cell, (columnText = []));
		columnText.push(text);
		source.push(text);
	}
	const blocks: TextGroup[] = Array.from(groups, ([element, cells]) => ({
		element,
		columns: Array.from(cells.values())
	}));
	const range = document.createRange();

	function firstLine(viewTop: number, viewBottom: number): number | undefined {
		const start = lowerBound(
			blocks.length,
			(i) => blocks[i].element.getBoundingClientRect().bottom > viewTop
		);
		for (let i = start; i < blocks.length; i++) {
			const block = blocks[i];
			if (block.element.getBoundingClientRect().top >= viewBottom) break;
			let first: { top: number; offset: number } | undefined;
			for (const texts of block.columns) {
				// Range rects find the line within long spans that wrap across the edge.
				const start = lowerBound(texts.length, (i) => {
					range.selectNodeContents(texts[i].node);
					return range.getBoundingClientRect().bottom > viewTop;
				});
				for (let j = start; j < texts.length; j++) {
					const text = texts[j];
					const offset = lowerBound(text.node.length, (char) => {
						return lineEdges(glyph(range, text, char), text.node).top >= viewTop - 0.5;
					});
					if (offset === text.node.length) continue;
					const { top, bottom } = lineEdges(glyph(range, text, offset), text.node);
					if (bottom > viewBottom + 0.5) break;
					if (!first || top < first.top - 1) first = { top, offset: text.start + offset };
					break;
				}
			}
			if (first) return lowerBound(byteToStr.length, (i) => byteToStr[i] >= first.offset);
		}
	}

	function boundaryHeight(byte: number) {
		if (byte < 0 || !source.length) return 0;
		const char = byteToStr[byte];
		if (char === undefined) return 0;
		const index = lowerBound(source.length, (i) => source[i].start + source[i].node.length > char);
		const text = source[index];
		if (!text) return column.getBoundingClientRect().height;
		const rect = glyph(range, text, Math.max(0, char - text.start));
		return Math.max(0, lineEdges(rect, text.node).top - column.getBoundingClientRect().top);
	}

	return { firstLine, boundaryHeight };
}
