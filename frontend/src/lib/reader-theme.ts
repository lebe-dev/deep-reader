// Reader theme — a light / sepia / dark / sky castle selector layered on top of
// mode-watcher. Light and dark map to mode-watcher's mode (the `.dark` class);
// sepia and sky castle are custom palettes applied as `data-theme` on <html>
// and styled in app.css. Keeping the options mutually exclusive matches how
// readers think about a reading palette. Named exports only.

import { setMode, setTheme } from 'mode-watcher';

export type ReaderTheme = 'light' | 'sepia' | 'dark' | 'sky-castle';

export interface ReaderThemeOption {
	value: ReaderTheme;
	label: string;
}

export const READER_THEME_OPTIONS: ReaderThemeOption[] = [
	{ value: 'light', label: 'Light' },
	{ value: 'sepia', label: 'Sepia' },
	{ value: 'dark', label: 'Dark' },
	{ value: 'sky-castle', label: 'Sky Castle' }
];

/** Derive the active reader theme from mode-watcher's mode + custom theme. */
export function resolveReaderTheme(
	mode: 'light' | 'dark' | undefined,
	theme: string | undefined
): ReaderTheme {
	if (theme === 'sepia') return 'sepia';
	if (theme === 'sky-castle') return 'sky-castle';
	return mode === 'dark' ? 'dark' : 'light';
}

/** True for palettes that need light system bar icons and dark form defaults. */
export function isDarkReaderTheme(value: ReaderTheme): boolean {
	return value === 'dark' || value === 'sky-castle';
}

/** Apply a reader theme via mode-watcher (mode class + data-theme attribute). */
export function applyReaderTheme(value: ReaderTheme) {
	if (value === 'sepia') {
		// Sepia is a light-based palette; force light mode, then layer the theme.
		setMode('light');
		setTheme('sepia');
		return;
	}
	if (value === 'sky-castle') {
		// Sky Castle is dark-based, so form controls and scrollbars follow dark.
		setMode('dark');
		setTheme('sky-castle');
		return;
	}
	// Clear any custom theme so the plain light/dark variables apply.
	setTheme('');
	setMode(value);
}
