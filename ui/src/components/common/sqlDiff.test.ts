import { describe, expect, it } from 'vitest';
import { collapseSql, diffLookalikeSql, isPossiblyTruncated } from './sqlDiff';

const columns = Array.from({ length: 40 }, (_, i) => `p1_0.column_${i}`).join(',');
const base = `SELECT ${columns} FROM products p1_0 WHERE p1_0.status = ?`;
const text = (segments: Array<{ text: string }>) => segments.map((s) => s.text).join('');
const marked = (segments: Array<{ text: string; differs: boolean }>) =>
  segments.filter((s) => s.differs).map((s) => s.text.trim());

describe('sqlDiff', () => {
  it('marks only the sort order that separates otherwise identical statements', () => {
    const byPrice = `${base} ORDER BY p1_0.price DESC LIMIT ?`;
    const byDate = `${base} ORDER BY p1_0.created_at DESC LIMIT ?`;
    const byRating = `${base} ORDER BY p1_0.rating DESC LIMIT ?`;
    const diff = diffLookalikeSql([byPrice, byDate, byRating]);

    expect(marked(diff.get(byPrice)!)).toEqual(['p1_0.price']);
    expect(marked(diff.get(byDate)!)).toEqual(['p1_0.created_at']);
    expect(text(diff.get(byRating)!)).toBe(byRating);

    const collapsed = collapseSql(byPrice, diff.get(byPrice));
    expect(marked(collapsed)).toEqual(['p1_0.price']);
    expect(text(collapsed)).toContain('ORDER BY p1_0.price');
    expect(text(collapsed).length).toBeLessThan(byPrice.length);
    expect(text(collapsed).endsWith(' … ')).toBe(true);

    const [ascending, descending] = [`${base} ORDER BY p1_0.id ASC`, `${base} ORDER BY p1_0.id DESC`];
    const direction = diffLookalikeSql([ascending, descending]);
    expect(text(collapseSql(descending, direction.get(descending))).endsWith('p1_0.id DESC')).toBe(true);
    expect(text(collapseSql(byDate, diff.get(byDate)))).not.toBe(text(collapsed));
  });

  it('separates a statement that lacks a clause from the one that has it', () => {
    const joined = `${base} AND p1_0.brand_id = ? ORDER BY p1_0.id`;
    const plain = `${base} ORDER BY p1_0.id`;
    const diff = diffLookalikeSql([joined, plain]);
    expect(marked(diff.get(joined)!)).toEqual(['AND p1_0.brand_id = ?']);
    expect(marked(diff.get(plain)!)).toEqual([]);
    expect(text(collapseSql(plain, diff.get(plain)))).toContain('ORDER BY p1_0.id');
  });

  it('leaves short, unique, duplicate and missing statements unmarked', () => {
    const short = 'SELECT * FROM orders WHERE id = ?';
    expect(diffLookalikeSql([short, `${short} AND x = ?`, base, base, null]).size).toBe(0);
    expect(collapseSql(short)).toEqual([{ text: short, differs: false }]);
    expect(text(collapseSql(base)).endsWith(' … ')).toBe(true);
  });

  it('finishes quickly for very long statements', () => {
    const long = (seed: string) =>
      base + Array.from({ length: 2_500 }, (_, i) => ` ${seed}${i}`).join('');
    const diff = diffLookalikeSql([long('a'), long('b')]);
    expect(text(diff.get(long('a'))!)).toBe(long('a'));
    expect(marked(diff.get(long('a'))!)).toHaveLength(1);
  });

  it('flags templates that were probably cut while recording', () => {
    expect(isPossiblyTruncated('x'.repeat(512))).toBe(true);
    expect(isPossiblyTruncated('x'.repeat(511))).toBe(false);
    expect(isPossiblyTruncated(null)).toBe(false);
  });
});
