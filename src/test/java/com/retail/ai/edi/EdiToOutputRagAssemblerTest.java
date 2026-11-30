package com.retail.ai.edi;

import com.retail.ai.dto.EdiDataEvent;
import com.retail.ai.dto.CompletionResponse;
import com.retail.ai.service.CompletionService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EdiToOutputRagAssemblerTest {

    @Test
    void assembleRetekRequestsRetekMappingsAndReturnsPlainText() {
        MappingChunkProvider mappingChunkProvider = mock(MappingChunkProvider.class);
        CompletionService completionService = mock(CompletionService.class);
        EdiSegment segment = EdiSegment.builder()
                .name("NAD")
                .rawXml("<segment name=\"NAD\"><field>BY</field></segment>")
                .build();
        EdiDataEvent event = com.retail.ai.dto.EdiDataEvent.builder()
                .tenant("tenant-1")
                .transactionTypeCode("ORDERS")
                .payload("<EDI>" + segment.getRawXml() + "</EDI>")
                .build();
        when(mappingChunkProvider.fetchMappingChunk("tenant-1", "ORDERS", "RETEK_TEXT", "NAD",
                segment.getRawXml()))
                .thenReturn(List.of(MappingChunk.builder().chunkText("NAD mapping").build()));
        when(completionService.generateCompletion(any()))
                .thenReturn(new CompletionResponse("HDR|123\nDTL|456", "test"));

        EdiToOutputRagAssembler assembler = new EdiToOutputRagAssembler(mappingChunkProvider, completionService);
        EdiToOutputRagAssembler.TextAssemblyResult result = assembler.assembleRetek(event);

        assertEquals("HDR|123\nDTL|456", result.getFinalText());
        verify(mappingChunkProvider).fetchMappingChunk("tenant-1", "ORDERS", "RETEK_TEXT", "NAD",
                segment.getRawXml());
        org.mockito.ArgumentCaptor<com.retail.ai.dto.CompletionRequest> requestCaptor =
                org.mockito.ArgumentCaptor.forClass(com.retail.ai.dto.CompletionRequest.class);
        verify(completionService).generateCompletion(requestCaptor.capture());
        assertTrue(requestCaptor.getValue().getPrompt().contains("plain text records only"));
    }
}