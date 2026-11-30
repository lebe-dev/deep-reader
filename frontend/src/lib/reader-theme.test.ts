import { describe, it, expect, vi, beforeEach } from 'vitest';

const setMode = vi.fn();
const setTheme = vi.fn();
vi.mock('mode-watcher', () => ({
	setMode: (m: string) => setMode(m),
	setTheme: (t: string) => setTheme(t)
}));

import {
	resolveReaderTheme,
	applyReaderTheme,
	isDarkReaderTheme,
	READER_THEME_OPTIONS
} from './reader-theme';

beforeEach(() => {
	setMode.mockClear();
	setTheme.mockClear();
});

describe('resolveReaderTheme', () => {
	it('reports sepia whenever the custom theme is sepia, regardless of mode', () => {
		expect(resolveReaderTheme('light', 'sepia')).toBe('sepia');
		expect(resolveReaderTheme('dark', 'sepia')).toBe('sepia');
	});

	it('reports sky castle whenever the custom theme is sky-castle', () => {
		expect(resolveReaderTheme('light', 'sky-castle')).toBe('sky-castle');
		expect(resolveReaderTheme('dark', 'sky-castle')).toBe('sky-castle');
	});

	it('maps mode to light / dark when no custom theme is set', () => {
		expect(resolveReaderTheme('dark', '')).toBe('dark');
		expect(resolveReaderTheme('light', '')).toBe('light');
		expect(resolveReaderTheme(undefined, undefined)).toBe('light');
	});
});

describe('applyReaderTheme', () => {
	it('forces light mode and layers the sepia data-theme', () => {
		applyReaderTheme('sepia');
		expect(setMode).toHaveBeenCalledWith('light');
		expect(setTheme).toHaveBeenCalledWith('sepia');
	});

	it('forces dark mode and layers the sky castle data-theme', () => {
		applyReaderTheme('sky-castle');
		expect(setMode).toHaveBeenCalledWith('dark');
		expect(setTheme).toHaveBeenCalledWith('sky-castle');
	});

	it('clears the custom theme and sets the mode for light / dark', () => {
		applyReaderTheme('dark');
		expect(setTheme).toHaveBeenCalledWith('');
		expect(setMode).toHaveBeenCalledWith('dark');

		setMode.mockClear();
		setTheme.mockClear();
		applyReaderTheme('light');
		expect(setTheme).toHaveBeenCalledWith('');
		expect(setMode).toHaveBeenCalledWith('light');
	});
});

describe('isDarkReaderTheme', () => {
	it('treats dark and sky castle as dark palettes', () => {
		expect(isDarkReaderTheme('dark')).toBe(true);
		expect(isDarkReaderTheme('sky-castle')).toBe(true);
		expect(isDarkReaderTheme('light')).toBe(false);
		expect(isDarkReaderTheme('sepia')).toBe(false);
	});
});

describe('READER_THEME_OPTIONS', () => {
	it('offers every palette once in display order', () => {
		expect(READER_THEME_OPTIONS.map((option) => option.value)).toEqual([
			'light',
			'sepia',
			'dark',
			'sky-castle'
		]);
	});
});
