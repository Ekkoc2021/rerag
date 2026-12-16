package com.rerag.service.ingest;

class InMemoryDocumentVersionStoreTest extends DocumentVersionStoreContract {

    private final InMemoryDocumentVersionStore store = new InMemoryDocumentVersionStore();

    @Override
    protected DocumentVersionStore store() {
        return store;
    }
}
