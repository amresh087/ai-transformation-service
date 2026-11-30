package com.retail.ai.kafka;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import com.retail.ai.dto.EdiDataEvent;
import com.retail.ai.edi.EdiToOutputRagAssembler;
import com.retail.ai.edi.MappingChunkProvider;
import com.retail.ai.service.CompletionService;
import com.retail.ai.service.IdocXmlStorageService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class EdiDataEventListener {

    private static final Logger log = LoggerFactory.getLogger(EdiDataEventListener.class);

    private final MappingChunkProvider mappingChunkProvider;
    private final CompletionService completionService;
    private final IdocXmlStorageService idocXmlStorageService;
    private final ExecutorService executorService;
    private final RestTemplate restTemplate;

    @Value("${app.document-service.base-url:http://localhost:5054}")
    private String documentServiceBaseUrl;

    /**
     * Handles incoming EDI data events from the Kafka topic. It acknowledges the message and processes it asynchronously.
     * @param event
     * @param acknowledgment
     */
    @KafkaListener(topics = "${app.kafka.topic.edi-data-event}", groupId = "${spring.kafka.consumer.group-id:ai-transformation-service-group}", containerFactory = "kafkaListenerContainerFactory")
    public void handleEdiDataEvent(EdiDataEvent event, Acknowledgment acknowledgment) {
        if (event == null || event.getPayload() == null) {
            log.warn("Empty EDI event or payload, skipping");
            if (acknowledgment != null) {
                acknowledgment.acknowledge();
            }
            return;
        }

        log.info("Received EDI data event on topic 'edi-data-event': {}", event);

        if (acknowledgment != null) {
            try {
                acknowledgment.acknowledge();
            } catch (Exception e) {
                log.warn("Failed to acknowledge Kafka record for document {}", event.getDocumentId(), e);
            }
        }

        executorService.submit(() -> processEventAsync(event));
    }

    /**
     * Processes the EDI data event asynchronously. It updates the transformation job status, assembles the EDI payload into IDOC XML, and stores the generated XML.
     * @param event
     */
    private void processEventAsync(EdiDataEvent event) {
        if (event == null) {
            return;
        }

        try {
            String outputFormat = event.getOutputFormat() == null ? "" : event.getOutputFormat().trim();
            boolean retekTextOutput = "RETEK_TEXT".equalsIgnoreCase(outputFormat);
            boolean sapIdocXmlOutput = "SAP_IDOC_XML".equalsIgnoreCase(outputFormat);
            
            
            if (!retekTextOutput && !sapIdocXmlOutput) {
                log.warn("Unsupported output format '{}' for document {}", outputFormat, event.getDocumentId());
                updateTransformationJobStatus(event.getJobId(), "FAILED");
                return;
            }

            updateTransformationJobStatus(event.getJobId(), retekTextOutput ? "EDI_TEXT_TO_RETEK_TEXT" : "EDI_TEXT_TO_EDI_XML");
            log.info("Processing EDI payload for document {}", event.getDocumentId());
            EdiToOutputRagAssembler assembler = new EdiToOutputRagAssembler(mappingChunkProvider, completionService);

            if (retekTextOutput) {
                EdiToOutputRagAssembler.TextAssemblyResult assemblyResult = assembler.assembleRetek(event);
                if (assemblyResult != null) {

                    System.out.println("--===========================-->Final Retek text for document " + event.getDocumentId() + " ---> " + assemblyResult.getFinalText());
                    idocXmlStorageService.storeGeneratedText(assemblyResult.getFinalText(), event);
                    updateTransformationJobStatus(event.getJobId(), "COMPLETED");
                }
            } else {
                EdiToOutputRagAssembler.AssemblyResult assemblyResult = assembler.assembleIdoc(event);
                if (assemblyResult != null) {
                    updateTransformationJobStatus(event.getJobId(), "EDI_XML_TO_IDOC_XML");
                    idocXmlStorageService.storeGeneratedXml(assemblyResult.getFinalXml(), event);
                    updateTransformationJobStatus(event.getJobId(), "COMPLETED");
                }
            }
        } catch (Exception ex) {
            updateTransformationJobStatus(event.getJobId(), "FAILED");
            log.error("Failed to process EDI payload via RAG assembler for document {}", event.getDocumentId(), ex);
        }
    }

    /**
     * Updates the status of the transformation job in the document service. If the jobId is null or blank, it does nothing.
     * @param jobId
     * @param status
     */
    private void updateTransformationJobStatus(String jobId, String status) {
        if (jobId == null || jobId.isBlank()) {
            return;
        }

        try {
            String url = documentServiceBaseUrl + "/documents/jobs/" + jobId;
            restTemplate.put(url, Map.of(
                    "status", status,
                    "payload", status,
                    "jobName", "edi-transformation"
            ));
            log.info("Updated transformation job {} to {}", jobId, status);
        } catch (Exception ex) {
            log.warn("Failed to update transformation job {} to {}", jobId, status, ex);
        }
    }

    // Local file fallback is no longer required for production storage.
    // The generated IDOC XML is stored in MinIO inbound by IdocXmlStorageService.
}
