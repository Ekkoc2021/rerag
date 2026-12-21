package com.rerag.service.conversation;

class InMemoryConversationStoreTest extends ConversationStoreContract {

    private final InMemoryConversationStore store = new InMemoryConversationStore();

    @Override
    protected ConversationStore store() {
        return store;
    }
}
