import { Text } from '@codemirror/state';

export interface FilterErrorMark {
  beginLine: number;
  beginColumn: number;
  endLine: number;
  endColumn: number;
}

/**
 * Converts a server-reported error mark into document offsets, clamped to
 * the current document. The mark may not fit, for example when it relates
 * to an older version of the document, or when the server counts columns
 * differently (tabs, unterminated tokens at EOF).
 *
 * Returns null if there is no non-empty range to mark.
 */
export function toDocRange(
  doc: Text,
  mark: FilterErrorMark,
): { from: number; to: number } | null {
  const offset = (line: number, column: number) => {
    const docLine = doc.line(Math.min(Math.max(line, 1), doc.lines));
    return Math.min(Math.max(docLine.from + column, 0), doc.length);
  };
  const from = offset(mark.beginLine, mark.beginColumn - 1);
  const to = offset(mark.endLine, mark.endColumn);
  return from < to ? { from, to } : null;
}
