package com.qirsh.transfer;

import org.springframework.data.repository.Repository;

/** Only save is exposed, so application code has no way to change or delete an entry. */
interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

    LedgerEntry save(LedgerEntry entry);
}
