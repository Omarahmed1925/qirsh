import { formatAmount } from '../money';

export const signed = (kind: 'SENT' | 'RECEIVED' | 'TOP_UP', amount: number) =>
  `${kind === 'SENT' ? '−' : '+'}${formatAmount(amount)}`;
