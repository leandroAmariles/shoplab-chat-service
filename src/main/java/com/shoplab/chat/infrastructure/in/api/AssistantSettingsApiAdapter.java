package com.shoplab.chat.infrastructure.in.api;

import com.shoplab.chat.api.AssistantSettings;
import com.shoplab.chat.api.AssistantSettingsApi;
import com.shoplab.chat.api.ServedPrompt;
import com.shoplab.chat.application.port.out.PromptCatalogPort;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.PromptReference;
import com.shoplab.chat.domain.model.enums.PromptName;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Serves the published settings from what the chat holds in memory: the retrieval parameters it was started with and
 * the version of each prompt its next turn would use. It changes nothing in the chat and never waits for Langfuse.
 */
@Component
public class AssistantSettingsApiAdapter implements AssistantSettingsApi {

    private final PromptCatalogPort prompts;
    private final RagProperties rag;
    private final RerankProperties rerank;

    public AssistantSettingsApiAdapter(PromptCatalogPort prompts, RagProperties rag) {
        this(prompts, rag, RerankProperties.disabled());
    }

    @Autowired
    public AssistantSettingsApiAdapter(PromptCatalogPort prompts, RagProperties rag, RerankProperties rerank) {
        this.prompts = prompts;
        this.rag = rag;
        this.rerank = rerank;
    }

    @Override
    public AssistantSettings current() {
        List<ServedPrompt> served = Arrays.stream(PromptName.values())
                .map(name -> prompts.current(name).reference())
                .map(AssistantSettingsApiAdapter::served)
                .toList();
        // The fragments the answer is given: with reranking, the best of a wider pool (specs/LAB-38).
        int topK = rerank.isEnabled() ? rerank.finalTopK() : rag.topK();
        return new AssistantSettings(topK, rag.similarityThreshold(), rag.maxContextCharacters(), served);
    }

    private static ServedPrompt served(PromptReference reference) {
        return new ServedPrompt(reference.name().langfuseName(), reference.version(), reference.source().name());
    }
}
