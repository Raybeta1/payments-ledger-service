import assert from 'node:assert/strict';
import { test } from 'node:test';
import { isPostedTransfer } from './transfer-contract.mjs';

const request = { fromAccountId: 'a', toAccountId: 'b', amount: 100, currency: 'USD' };
const posted = { ...request, id: 'transfer-1', kind: 'TRANSFER', status: 'POSTED' };
const response = (body, status = 201) => ({ status, json: () => body });

test('counts only a matching posted transfer', () => {
  assert.equal(isPostedTransfer(response(posted), request), true);
  const invalid = [
    null, { ...posted, id: ' ' }, { ...posted, kind: 'DEPOSIT' },
    { ...posted, status: 'SETTLED' }, { ...posted, amount: '100' },
    { ...posted, currency: 'EUR' }, { ...posted, fromAccountId: 'b' },
    { ...posted, toAccountId: 'a' },
  ];
  for (const body of invalid) assert.equal(isPostedTransfer(response(body), request), false);
});

test('rejects throttling, wrong success status and invalid JSON', () => {
  for (const status of [200, 429, 500]) {
    assert.equal(isPostedTransfer(response(posted, status), request), false);
  }
  assert.equal(isPostedTransfer({ status: 201, json() { throw new SyntaxError(); } }, request), false);
});
