import { describe, expect, it } from 'vitest';
import { plusDays, plusYear, todayInCairo } from './days';

describe('days', () => {
  it('starts a day when it starts in Cairo', () => {
    expect(todayInCairo(new Date('2026-12-30T21:59:00Z'))).toBe('2026-12-30');
    expect(todayInCairo(new Date('2026-12-30T22:00:00Z'))).toBe('2026-12-31');
    expect(todayInCairo(new Date('2026-07-01T21:00:00Z')), 'in summer').toBe('2026-07-02');
  });
  it('counts over the end of a month and a year', () => {
    expect(plusDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(plusDays('2028-02-28', 1)).toBe('2028-02-29');
    expect(plusYear('2026-12-31')).toBe('2027-12-31');
    expect(plusYear('2028-02-29')).toBe('2029-02-28');
  });
});
