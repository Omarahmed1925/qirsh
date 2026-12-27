package com.qirsh.repository;

import org.springframework.data.repository.Repository;

import com.qirsh.model.LedgerEntry;

/** Only save is exposed, so application code has no way to change or delete an entry. */
public interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

    LedgerEntry save(LedgerEntry entry);
}
