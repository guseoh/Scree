export interface SqlSegment {
  text: string;
  differs: boolean;
}

/** Characters shown for a long statement before it is expanded. */
export const COLLAPSED_SQL_LENGTH = 160;
/** Captures recorded before full-template support kept only this many characters. */
const LEGACY_TEMPLATE_LIMIT = 512;
const TEMPLATE_LIMIT = 16_384;
const MAX_LCS_CELLS = 1_000_000;
const MAX_DIFF_PARTS = 3;
const DIFF_PART_LENGTH = 90;
const DIFF_CONTEXT_LENGTH = 28;

const tokenize = (sql: string): string[] => sql.match(/\s*(?:[\w$`.]+|[^\s\w$`.])|\s+$/g) ?? [];

/** Indices of `a` that belong to a longest common subsequence with `b`. */
function commonIndices(a: string[], b: string[]): number[] {
  let start = 0;
  while (start < a.length && start < b.length && a[start] === b[start]) start++;
  let endA = a.length;
  let endB = b.length;
  while (endA > start && endB > start && a[endA - 1] === b[endB - 1]) {
    endA--;
    endB--;
  }
  const result: number[] = [];
  for (let i = 0; i < start; i++) result.push(i);

  const rows = endA - start;
  const cols = endB - start;
  // Very large middles are reported as entirely different instead of blocking the UI thread.
  if (rows > 0 && cols > 0 && rows * cols <= MAX_LCS_CELLS) {
    const width = cols + 1;
    const lengths = new Uint16Array((rows + 1) * width);
    for (let i = rows - 1; i >= 0; i--) {
      for (let j = cols - 1; j >= 0; j--) {
        lengths[i * width + j] =
          a[start + i] === b[start + j]
            ? lengths[(i + 1) * width + j + 1] + 1
            : Math.max(lengths[(i + 1) * width + j], lengths[i * width + j + 1]);
      }
    }
    let i = 0;
    let j = 0;
    while (i < rows && j < cols) {
      if (a[start + i] === b[start + j]) {
        result.push(start + i);
        i++;
        j++;
      } else if (lengths[(i + 1) * width + j] >= lengths[i * width + j + 1]) {
        i++;
      } else {
        j++;
      }
    }
  }
  for (let i = endA; i < a.length; i++) result.push(i);
  return result;
}

function toSegments(tokens: string[], common: Set<number>): SqlSegment[] {
  const segments: SqlSegment[] = [];
  tokens.forEach((token, index) => {
    const differs = !common.has(index);
    const last = segments[segments.length - 1];
    if (last && last.differs === differs) last.text += token;
    else segments.push({ text: token, differs });
  });
  return segments;
}

/**
 * Statements that look identical while collapsed are compared with each other, and the tokens
 * that are not shared by the whole group are marked. Other statements are absent from the result.
 */
export function diffLookalikeSql(templates: Array<string | null>): Map<string, SqlSegment[]> {
  const groups = new Map<string, Set<string>>();
  for (const sql of templates) {
    if (!sql || sql.length <= COLLAPSED_SQL_LENGTH) continue;
    const key = sql.slice(0, COLLAPSED_SQL_LENGTH);
    const group = groups.get(key);
    if (group) group.add(sql);
    else groups.set(key, new Set([sql]));
  }

  const result = new Map<string, SqlSegment[]>();
  for (const group of groups.values()) {
    if (group.size < 2) continue;
    const members = Array.from(group, (sql) => ({ sql, tokens: tokenize(sql) }));
    let common = members[0].tokens;
    for (const member of members.slice(1)) {
      common = commonIndices(common, member.tokens).map((index) => common[index]);
    }
    for (const { sql, tokens } of members) {
      result.set(sql, toSegments(tokens, new Set(commonIndices(tokens, common))));
    }
  }
  return result;
}

/** Shortens a statement to its head plus the parts that tell it apart from its lookalikes. */
export function collapseSql(sql: string, segments?: SqlSegment[]): SqlSegment[] {
  if (sql.length <= COLLAPSED_SQL_LENGTH) return segments ?? [{ text: sql, differs: false }];
  const head: SqlSegment = { text: `${sql.slice(0, COLLAPSED_SQL_LENGTH)} … `, differs: false };
  if (!segments) return [head];

  const parts: SqlSegment[] = [head];
  let shown = 0;
  segments.forEach((segment, index) => {
    if (!segment.differs) return;
    shown++;
    if (shown > MAX_DIFF_PARTS) return;
    const before = segments[index - 1]?.text ?? '';
    parts.push({ text: before.slice(-DIFF_CONTEXT_LENGTH), differs: false });
    parts.push({
      text:
        segment.text.length > DIFF_PART_LENGTH
          ? `${segment.text.slice(0, DIFF_PART_LENGTH)}…`
          : segment.text,
      differs: true,
    });
    if (index < segments.length - 1) parts.push({ text: ' … ', differs: false });
  });
  // A statement that only lacks clauses its lookalikes have is identified by how it ends.
  if (shown === 0) parts.push({ text: sql.slice(-DIFF_PART_LENGTH), differs: false });
  return parts;
}

export function isPossiblyTruncated(sql: string | null): boolean {
  return sql !== null && (sql.length === LEGACY_TEMPLATE_LIMIT || sql.length === TEMPLATE_LIMIT);
}
