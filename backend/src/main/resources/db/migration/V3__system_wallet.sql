-- Top-ups are transfers out of this wallet, so the sum of all balances is always zero.
INSERT INTO wallets (user_id, type, currency) VALUES (NULL, 'SYSTEM', 'EGP');
