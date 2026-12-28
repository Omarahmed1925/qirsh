import jsQR from 'jsqr';
import { encode } from 'uqr';
import { describe, expect, it } from 'vitest';
import { payLinkTo, readPayLink } from './payLink';

const HERE = 'https://qirsh.example/';
const hashOf = (link: string) => link.slice(link.indexOf('#'));

describe('a link to pay someone', () => {
  it('gives back what was put in', () => {
    for (const email of ['bob@example.com', 'a+b&c=d%#@example.com', `${'x'.repeat(60)}@example.com`]) {
      expect(readPayLink(hashOf(payLinkTo(email, 12_550, HERE)))).toEqual({ email, amount: 12_550 });
      expect(readPayLink(hashOf(payLinkTo(email, null, HERE)))).toEqual({ email, amount: null });
    }
  });

  it('leaves out an amount that nobody can send', () => {
    for (const amount of ['0', '-5', '1.5', '1e3', '100000001', 'x', '']) {
      expect(readPayLink(`#pay=bob@example.com&amount=${amount}`)).toEqual({ email: 'bob@example.com', amount: null });
    }
  });

  it('is nothing without a person', () => {
    for (const hash of ['', '#', '#jars', '#verify=abc', '#pay=', '#pay=bob', '#pay=a b@example.com', '#amount=5', `#pay=${'x'.repeat(250)}@example.com`]) {
      expect(readPayLink(hash), hash).toBeNull();
    }
  });

  it('can be read from the picture of its code', () => {
    for (const email of ['bob@example.com', `${'long.name+'.repeat(12)}@example.com`]) {
      const link = payLinkTo(email, 99_999_999, HERE);
      const { data, size } = encode(link, { border: 4 });
      const scale = 4;
      const pixels = new Uint8ClampedArray((size * scale) ** 2 * 4);
      for (let y = 0; y < size * scale; y++) {
        for (let x = 0; x < size * scale; x++) {
          pixels.fill(data[Math.floor(y / scale)]![Math.floor(x / scale)] ? 0 : 255, (y * size * scale + x) * 4, (y * size * scale + x) * 4 + 4);
        }
      }
      for (let i = 3; i < pixels.length; i += 4) pixels[i] = 255;
      expect(jsQR(pixels, size * scale, size * scale)?.data).toBe(link);
    }
  });
});
