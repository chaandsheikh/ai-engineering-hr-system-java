package org.studyeasy.hrassistant.web;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.studyeasy.hrassistant.history.ConversationStore;
import org.studyeasy.hrassistant.support.ApiTest;

class ConversationsDownTest extends ApiTest {

    @MockitoBean
    ConversationStore store;

    @Test
    void historyWithoutADatabaseGives503() throws Exception {
        when(store.recentMessages(anyInt())).thenThrow(new DataAccessResourceFailureException("down"));
        mvc.perform(asMaya(get("/v1/conversations/current"))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("History is not available right now."));
    }
}
