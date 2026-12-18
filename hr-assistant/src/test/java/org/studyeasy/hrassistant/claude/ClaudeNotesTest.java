package org.studyeasy.hrassistant.claude;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.studyeasy.hrassistant.memory.NotesRules.Proposal;
import tools.jackson.databind.json.JsonMapper;

/** The save_notes tool as Claude sees it: the same four fields as the Python tool, and the call ends the loop. */
class ClaudeNotesTest {

    @Test
    void theToolHasTheFourFieldsOfThePythonTool() {
        ToolCallback tool = ClaudeNotes.saveNotes(new AtomicReference<>());
        assertThat(tool.getToolDefinition().name()).isEqualTo("save_notes");
        var schema = JsonMapper.builder().build().readTree(tool.getToolDefinition().inputSchema());
        assertThat(schema.path("properties").propertyNames())
                .containsExactlyInAnyOrder("topic", "options", "new_facts", "corrected_facts");
        assertThat(tool.getToolMetadata().returnDirect()).isTrue();
    }

    @Test
    void theArgumentsBecomeTheProposal() {
        AtomicReference<Proposal> saved = new AtomicReference<>();
        ClaudeNotes.saveNotes(saved).call("{\"topic\":\"leave\",\"options\":[\"2 days\",\"5 days\"],"
                + "\"new_facts\":[\"not Friday\"],\"corrected_facts\":[]}");
        assertThat(saved.get().topic()).isEqualTo("leave");
        assertThat(saved.get().options()).containsExactly("2 days", "5 days");
        assertThat(saved.get().newFacts()).containsExactly("not Friday");
    }
}
